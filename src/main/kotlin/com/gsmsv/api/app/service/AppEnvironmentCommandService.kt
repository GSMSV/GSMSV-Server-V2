package com.gsmsv.api.app.service

import com.gsmsv.api.app.domain.AppEnvironment
import com.gsmsv.api.app.dto.EnvironmentDetailResponse
import com.gsmsv.api.app.dto.UpdateEnvironmentRequest
import com.gsmsv.api.app.repository.AppEnvironmentRepository
import com.gsmsv.api.app.repository.AppEnvironmentResourceReader
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.SubResourceReader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.FieldErrorDetail
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 8.13 환경 수정 흐름 (Contracts-V2 `openapi/app-environment.yaml`). */
@Service
class AppEnvironmentCommandService(
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val environmentReader: AppEnvironmentResourceReader,
    private val environmentRepository: AppEnvironmentRepository,
    private val queryService: AppEnvironmentQueryService,
) {
    private val lockingReader =
        object : SubResourceReader<AppEnvironment> by environmentReader {
            override fun findById(id: String): AppEnvironment? = environmentRepository.findForUpdate(id)
        }

    @Transactional
    fun update(
        actor: Actor,
        appGrn: String,
        environmentId: String,
        request: UpdateEnvironmentRequest,
    ): EnvironmentDetailResponse {
        if (!request.hasAnyField) throw invalidField(null, "적어도 한 칸은 보내야 합니다.")
        val loaded = subResourceLoader.load(actor, appGrn, environmentId, Action.UPDATE, appReader, lockingReader)
        val app = loaded.parent
        val environment = loaded.child

        request.branch?.let {
            if (it.isBlank()) throw invalidField("branch", "브랜치 이름이 비어 있습니다.")
            environment.changeBranch(it)
        }
        request.autoDeploy?.let { environment.changeAutoDeploy(it) }
        request.waitForCi?.let { environment.changeWaitForCi(it) }

        val saved = environmentRepository.saveAndFlush(environment)
        return queryService.get(actor, app, saved)
    }

    private fun invalidField(
        field: String?,
        reason: String,
    ): BusinessException =
        BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail(field, reason))))
}
