package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseIsolation
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SystemActor
import com.gsmsv.api.global.lifecycle.ExpiringResourceHandler
import com.gsmsv.api.global.lifecycle.StopResult
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component
import java.time.Instant

private val log = KotlinLogging.logger {}

/**
 * DB 만료 처리 (Contracts-V2 기능별 정책 8번, 데이터베이스 10장). 정지하면 계정을 잠그고 붙어 있던 연결을 끊는다. 데이터는 남긴다.
 *
 * 전용형은 연장·삭제를 아직 하지 않으므로(2차) 만료 처리도 공유형만 한다.
 */
@Component
class DatabaseExpiryHandler(
    private val databaseRepository: DatabaseRepository,
    private val loader: ServiceResourceLoader,
    private val reader: DatabaseResourceReader,
    private val deletionService: DatabaseDeletionService,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
) : ExpiringResourceHandler<Database> {
    override val label: String = "DB"

    override fun findDue(dueBefore: Instant): List<Database> =
        databaseRepository.findAllByIsolationAndStatusInAndExpiresAtLessThanEqualAndDeletedAtIsNull(
            DatabaseIsolation.SHARED,
            TARGET_STATUSES,
            dueBefore,
        )

    override fun load(
        grn: String,
        action: Action,
    ): Database = loader.load(SystemActor, grn, action, reader)

    override fun suspend(resource: Database) {
        resource.suspend()
        // 동시 변경(연장 등)과 충돌하면 계정을 잠그기 전에 여기서 실패한다
        databaseRepository.saveAndFlush(resource)
    }

    override fun stop(
        resource: Database,
        attempt: Int,
    ): StopResult =
        try {
            provisionerProvider.requireAvailable().lock(resource.id)
            StopResult.STOPPED
        } catch (e: RuntimeException) {
            log.warn(e) { "만료 정지한 DB의 계정을 잠그지 못해 다음 회차에 다시 한다: databaseId=${resource.id}" }
            StopResult.RETRY
        }

    override fun delete(resource: Database) {
        deletionService.beginExpiryDeletion(resource)
    }

    private companion object {
        val TARGET_STATUSES =
            setOf(DatabaseStatus.ACTIVE, DatabaseStatus.SUSPENDED, DatabaseStatus.FAILED, DatabaseStatus.DELETING)
    }
}
