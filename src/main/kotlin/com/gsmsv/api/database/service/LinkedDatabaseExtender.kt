package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.DatabaseIsolation
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.exception.BusinessException
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

private val log = KotlinLogging.logger {}

/**
 * 앱·함수를 연장할 때 연결한 DB도 더 늦은 쪽 만료 시각에 맞춰 함께 연장한다 (Contracts-V2 기능별 정책 8번, 원터치 배포 9장).
 */
@Service
class LinkedDatabaseExtender(
    private val databaseRepository: DatabaseRepository,
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
) {
    /**
     * [grns]의 DB 중 만료 시각이 [until]보다 이른 DB를 [until]까지 늘린다. 정지 중이면 계정 잠금을 푼다.
     *
     * 연장한 요청자와 같은 [Action.EXTEND]로 로더를 지난다. 볼 수 없거나 이미 지워진 DB, 사용 중·정지가 아닌 DB,
     * 전용형 DB(연장 2차)는 건너뛴다. 잠금 해제가 실패하면 예외로 부르는 쪽 트랜잭션을 되돌린다.
     */
    @Transactional
    fun extendUntil(
        actor: Actor,
        grns: Collection<String>,
        until: Instant,
    ) {
        for (grn in grns) {
            val database =
                try {
                    loader.load(actor, grn, Action.EXTEND, reader)
                } catch (e: BusinessException) {
                    log.info { "함께 연장할 DB를 건너뛴다: grn=$grn, code=${e.errorCode}" }
                    continue
                }
            if (database.isolation == DatabaseIsolation.DEDICATED) continue
            if (database.status !in EXTENDABLE || !database.expiresAt.isBefore(until)) continue

            val wasSuspended = database.status == DatabaseStatus.SUSPENDED
            database.extend(until)
            databaseRepository.saveAndFlush(database)
            if (wasSuspended) {
                provisionerProvider.requireAvailable().unlock(database.id)
            }
        }
    }

    private companion object {
        val EXTENDABLE = setOf(DatabaseStatus.ACTIVE, DatabaseStatus.SUSPENDED)
    }
}
