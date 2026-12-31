package com.gsmsv.api.database.service

import com.gsmsv.api.database.config.DatabaseProperties
import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseIsolation
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.domain.DatabaseStorageLevel
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.database.repository.DatabaseStorageUsageRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.notification.domain.NotificationCategory
import com.gsmsv.api.notification.service.NotificationMessage
import com.gsmsv.api.notification.service.NotificationSender
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock

private val log = KotlinLogging.logger {}

/**
 * 공유형 DB의 용량을 재고 80%·100% 알림과 쓰기 금지·해제를 맞춘다 (Contracts-V2 `services/database.md` 7장).
 *
 * 측정이 실패하면 예외로 끝나 앞서 잰 값이 남는다. 0으로 덮어쓰면 쓰기 금지가 잘못 풀린다.
 * 전용형은 1차에서 발급하지 않아 다루지 않는다.
 *
 * 쓰기 금지 해제 알림은 보내지 않는다. **(미정)** 계약의 알림 종류에 맞는 값이 없다.
 */
@Service
class DatabaseStorageMonitor(
    private val databaseRepository: DatabaseRepository,
    private val usageRepository: DatabaseStorageUsageRepository,
    private val usageReader: DatabaseUsageReader,
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
    private val notificationSender: NotificationSender,
    private val properties: DatabaseProperties,
    transactionManager: PlatformTransactionManager,
    private val clock: Clock = Clock.systemUTC(),
) {
    // 한 소유자가 실패해도 나머지 결과는 남도록 단계마다 따로 커밋한다
    private val stepTransaction =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        }

    fun runOnce() {
        // 공유 DB 서버를 설정하지 않은 환경에서는 잴 것이 없다
        val provisioner = provisionerProvider.ifAvailable ?: return
        val databases =
            databaseRepository.findAllByIsolationAndStatusInAndDeletedAtIsNull(DatabaseIsolation.SHARED, MEASURED_STATUSES)
        if (databases.isEmpty()) return

        val measured = provisioner.measureUsedBytes()
        // 테이블이 하나도 없는 database는 측정 결과에 나오지 않는다
        val usedBytesById = databases.associate { it.id to (measured[it.id] ?: 0L) }
        stepTransaction.executeWithoutResult { usageRepository.saveAll(usedBytesById, clock.instant()) }

        databases.groupBy { it.owner }.forEach { (owner, owned) ->
            try {
                apply(provisioner, owner, owned)
            } catch (e: RuntimeException) {
                log.warn { "DB 용량 단계를 반영하지 못해 다음 회차에 다시 한다: ownerId=${owner.id} 원인=${e::class.simpleName}" }
            }
        }
    }

    private fun apply(
        provisioner: SharedDatabaseProvisioner,
        owner: Owner,
        databases: List<Database>,
    ) {
        val limitGib = if (owner is Owner.User) properties.storageLimit.personalGib else properties.storageLimit.teamGib
        val level = DatabaseStorageLevel.of(usageReader.ownerUsedGib(owner), limitGib)
        val locked = level == DatabaseStorageLevel.FULL
        // 복원·재발급으로 새로 생긴 DB도 맞춰지도록, 단계가 바뀔 때가 아니라 회차마다 어긋난 DB를 찾는다
        databases.filter { it.writeLocked != locked }.forEach { changeWriteLock(provisioner, it, locked) }

        stepTransaction.executeWithoutResult {
            val previous = usageRepository.findLevel(owner)
            if (level == previous) return@executeWithoutResult
            usageRepository.saveLevel(owner, level)
            if (level > previous) notificationSender.send(owner, messageOf(level))
        }
    }

    /** 서버 권한을 먼저 바꾼다. 저장이 실패하면 다음 회차가 같은 변경을 다시 하고, 여러 번 해도 결과가 같다 */
    private fun changeWriteLock(
        provisioner: SharedDatabaseProvisioner,
        database: Database,
        locked: Boolean,
    ) {
        try {
            if (locked) provisioner.lockWrites(database.id) else provisioner.unlockWrites(database.id)
            stepTransaction.executeWithoutResult {
                // 요청 밖의 내부 작업이라 SYSTEM으로 같은 로더를 지나 행을 새로 읽는다
                val current = loader.load(SystemActor, GrnParser.format(database.owner.id, database.id), Action.VIEW, reader)
                if (locked) current.lockWrites() else current.unlockWrites()
                databaseRepository.saveAndFlush(current)
            }
        } catch (e: RuntimeException) {
            log.warn { "DB 쓰기 금지를 바꾸지 못해 다음 회차에 다시 한다: databaseId=${database.id} 원인=${e::class.simpleName}" }
        }
    }

    private fun messageOf(level: DatabaseStorageLevel): NotificationMessage =
        if (level == DatabaseStorageLevel.FULL) {
            NotificationMessage(
                NotificationCategory.DB_STORAGE_FULL,
                "DB 용량 한도를 넘어 쓰기가 금지되었습니다",
                "읽기와 삭제는 할 수 있습니다. 데이터를 지워 한도 아래로 줄이면 자동으로 다시 쓸 수 있습니다.",
            )
        } else {
            NotificationMessage(
                NotificationCategory.DB_STORAGE_80,
                "DB 용량을 한도의 80% 이상 사용했습니다",
                "한도를 넘으면 쓰기가 금지됩니다. 쓰지 않는 데이터를 정리해 주세요.",
            )
        }

    private companion object {
        // 복원 중에는 데이터가 일부만 있어 잰 값이 틀린다. 만드는 중·삭제 중인 DB도 재지 않고 앞서 잰 값을 쓴다
        val MEASURED_STATUSES = setOf(DatabaseStatus.ACTIVE, DatabaseStatus.SUSPENDED)
    }
}
