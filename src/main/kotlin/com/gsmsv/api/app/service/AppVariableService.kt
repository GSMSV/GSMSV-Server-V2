package com.gsmsv.api.app.service

import com.gsmsv.api.app.config.AppVariableProperties
import com.gsmsv.api.app.crypto.AppVariableCipher
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppCellId
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppVariable
import com.gsmsv.api.app.domain.AppVariableId
import com.gsmsv.api.app.dto.PutVariableRequest
import com.gsmsv.api.app.dto.PutVariableResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppVariableRepository
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.response.FieldErrorDetail
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

/**
 * 8.17·8.18 칸 변수 넣기·바꾸기·지우기 흐름 (Contracts-V2 `openapi/app-variable.yaml`).
 *
 * 비밀 값은 [AppVariableCipher]로 암호화해 두고, 평문을 응답·로그·감사 로그에 담지 않는다.
 * 저장·삭제하면 그 칸에 빌드 없는 재시작을 요청한다. 러너가 없는 1차는 요청 시각만 남긴다.
 */
@Service
class AppVariableService(
    private val cellQueryService: AppCellQueryService,
    private val cellRepository: AppCellRepository,
    private val variableRepository: AppVariableRepository,
    private val properties: AppVariableProperties,
    private val auditRecorder: AuditRecorder,
    private val cipher: AppVariableCipher? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Transactional
    fun put(
        actor: Actor,
        app: App,
        service: AppService,
        environmentId: String,
        name: String,
        request: PutVariableRequest,
    ): PutVariableResponse {
        validateName(name)
        val cell = lockCell(app, service, environmentId)
        val id = AppVariableId.of(cell.id, name)

        val used = variableRepository.sumSizeBytesExcept(id.serviceId, id.environmentId, name) + AppVariable.sizeOf(name, request.value)
        if (used > properties.maxCellBytes) {
            throw BusinessException(
                ErrorCode.PAYLOAD_TOO_LARGE,
                details = mapOf("limit" to properties.maxCellBytes, "used" to used),
                message = "칸 변수 전체 크기가 한도를 넘습니다.",
            )
        }

        val existing = variableRepository.findById(id).orElse(null)
        // 아래에서 기존 변수를 바꾸기 전에 읽는다. 비밀 → 일반 변경도 감사 로그 대상이다
        val wasSecret = existing?.secret == true
        val variable =
            if (request.secret) {
                val encrypted = (cipher ?: throw BusinessException(ErrorCode.APP_SECRET_VARIABLE_NOT_CONFIGURED)).encrypt(id, request.value)
                existing?.apply { changeToSecret(encrypted, request.value) } ?: AppVariable.secret(id, encrypted, request.value)
            } else {
                existing?.apply { changeToPlain(request.value) } ?: AppVariable.plain(id, request.value)
            }
        variableRepository.save(variable)

        if (request.secret || wasSecret) {
            recordSecretChange(actor, app, service, id, if (existing == null) "created" else "updated")
        }
        cell.requestRestart(clock.instant())
        return PutVariableResponse(name, request.secret, if (request.secret) null else request.value, restarting = true)
    }

    @Transactional
    fun delete(
        actor: Actor,
        app: App,
        service: AppService,
        environmentId: String,
        name: String,
    ) {
        validateName(name, checkReserved = false)
        val cell = lockCell(app, service, environmentId)
        val id = AppVariableId.of(cell.id, name)
        val variable = variableRepository.findById(id).orElse(null) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        variableRepository.delete(variable)
        if (variable.secret) recordSecretChange(actor, app, service, id, "deleted")
        cell.requestRestart(clock.instant())
    }

    /** 빌드에 넘길 변수. 비밀 변수는 빌드에 넘기지 않는다 (one-touch-deploy.md 4장). 빌드 러너가 이 값을 쓴다 */
    @Transactional(readOnly = true)
    fun buildVariables(cellId: AppCellId): Map<String, String> =
        variableRepository
            .findAllByCell(cellId.serviceId, cellId.environmentId)
            .filterNot { it.secret }
            .associate { it.name to requireNotNull(it.value) }

    private fun lockCell(
        app: App,
        service: AppService,
        environmentId: String,
    ): AppCell {
        val environment = cellQueryService.loadEnvironment(app, environmentId)
        // 칸 행을 잠가 같은 칸의 변수 쓰기를 한 줄로 세운다. 합계 크기 검사가 동시 요청에 뚫리지 않게 한다
        return cellRepository.findForUpdate(AppCellId(service.id, environment.id))
            ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
    }

    // 지울 때는 예약 이름도 형식만 본다. 예약 이름이 늘기 전에 저장한 변수도 지울 수 있어야 한다
    private fun validateName(
        name: String,
        checkReserved: Boolean = true,
    ) {
        if (!AppVariable.isValidName(name)) {
            throw BusinessException(
                ErrorCode.VALIDATION_FAILED,
                details = mapOf("fields" to listOf(FieldErrorDetail("name", "변수 이름은 대문자·숫자·밑줄만 쓰고 숫자로 시작할 수 없습니다."))),
            )
        }
        if (checkReserved && name in properties.reservedNames) throw BusinessException(ErrorCode.RESERVED_NAME)
    }

    private fun recordSecretChange(
        actor: Actor,
        app: App,
        service: AppService,
        id: AppVariableId,
        action: String,
    ) {
        val target = GrnParser.formatSubResource(app.owner.id, app.id, service.id)
        auditRecorder.record(
            actor,
            AuditEventType.APP_CELL_SECRET_VARIABLE_CHANGE,
            target,
            mapOf("environment_id" to id.environmentId, "name" to id.name, "action" to action),
        )
    }
}
