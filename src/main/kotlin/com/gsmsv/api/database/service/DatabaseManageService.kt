package com.gsmsv.api.database.service

import com.gsmsv.api.database.domain.Database
import com.gsmsv.api.database.domain.DatabaseIsolation
import com.gsmsv.api.database.domain.DatabaseStatus
import com.gsmsv.api.database.dto.DatabaseExtendResponse
import com.gsmsv.api.database.dto.RenameDatabaseResponse
import com.gsmsv.api.database.provisioner.SharedDatabaseProvisioner
import com.gsmsv.api.database.repository.DatabaseRepository
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.response.FieldErrorDetail
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * DB 이름 수정(7.7)과 사용 기간 연장(7.9). 로더가 돌려준 [Database]를 받으므로 권한 판단은 끝난 상태다.
 *
 * 이름은 사용자에게 보이는 값일 뿐이다. 서버 쪽 database·계정 이름은 db id라서 이름을 바꿔도 공유 DB 서버는 건드리지 않는다.
 */
@Service
class DatabaseManageService(
    private val databaseRepository: DatabaseRepository,
    private val provisionerProvider: ObjectProvider<SharedDatabaseProvisioner>,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Transactional
    fun rename(
        database: Database,
        rawName: String,
    ): RenameDatabaseResponse {
        val name = rawName.trim()
        if (!Database.isValidName(name)) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("name", Database.NAME_RULE_MESSAGE))),
            )
        }
        if (database.status !in MANAGEABLE) throw BusinessException(ErrorCode.CONFLICT)
        database.rename(name)
        // 저장해 두고 동시 변경 충돌이 있으면 여기서 알린다
        databaseRepository.saveAndFlush(database)
        return RenameDatabaseResponse(GrnParser.format(database.owner.id, database.id), database.name)
    }

    /**
     * 만료 7일 전부터 14일씩 늘린다. 기준점은 "지금"과 기존 만료일 중 늦은 쪽이라 유예 중 연장해도 만료일 뒤로만 늘어난다.
     *
     * 공유 DB 서버는 이 트랜잭션에 묶이지 않으므로 UPDATE를 먼저 내보내고(`saveAndFlush`) 계정 잠금 해제를 마지막에 한다.
     * 저장이 실패하거나 동시 변경과 충돌하면 계정은 풀리지 않고, 해제가 실패하면 예외로 트랜잭션이 되돌아간다.
     * 만료일은 DB 정밀도(마이크로초)에 맞춰 잘라, 응답과 이후 조회 값이 같다.
     *
     * **(미정)** 연장을 신청할 수 있는 시점(7일)과 연장 길이(14일)는 계약의 VM 기간 규칙을 따랐다.
     */
    @Transactional
    fun extend(database: Database): DatabaseExtendResponse {
        // 전용형의 연장·잠금 해제 방식은 아직 정하지 않았다. 1차는 공유형만 한다
        if (database.isolation == DatabaseIsolation.DEDICATED) throw BusinessException(ErrorCode.NOT_SUPPORTED_FOR_DEDICATED)
        if (database.status !in MANAGEABLE) throw BusinessException(ErrorCode.CONFLICT)

        val now = Instant.now(clock)
        if (now.isBefore(database.expiresAt.minus(EXTEND_WINDOW))) throw BusinessException(ErrorCode.EXTENSION_NOT_YET_AVAILABLE)

        val wasSuspended = database.status == DatabaseStatus.SUSPENDED
        val base = if (now.isAfter(database.expiresAt)) now else database.expiresAt
        database.extend(base.plus(EXTEND_LENGTH).truncatedTo(ChronoUnit.MICROS))
        databaseRepository.saveAndFlush(database)
        if (wasSuspended) {
            provisionerProvider.requireAvailable().unlock(database.id)
        }
        return DatabaseExtendResponse(database.expiresAt)
    }

    /**
     * 다른 도메인(칸 설정 수정 등)이 DB GRN으로 소유자를 다시 확인할 때 쓴다 (app-cell.yaml 8.16).
     * GRN의 소유자 칸 값은 쓰지 않고 id로 조회한 DB의 실제 소유자만 본다. 소유자가 다르거나 없으면 404(있는지 드러내지 않는다)
     */
    @Transactional(readOnly = true)
    fun findForOwner(
        grn: String,
        owner: Owner,
    ): Database {
        val resourceId = GrnParser.parse(grn, ResourceType.DATABASE).value
        val database = databaseRepository.findByIdAndDeletedAtIsNull(resourceId) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        if (database.owner != owner) throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        return database
    }

    private companion object {
        val EXTEND_WINDOW: Duration = Duration.ofDays(7)
        val EXTEND_LENGTH: Duration = Duration.ofDays(14)

        // 이름 수정·연장 모두 정지 유예 중에도 할 수 있다. 만드는 중·삭제 중·실패한 DB는 409 CONFLICT다 (계약 7.7·7.9)
        val MANAGEABLE = setOf(DatabaseStatus.ACTIVE, DatabaseStatus.SUSPENDED)
    }
}
