package com.gsmsv.api.operation.dto

import com.fasterxml.jackson.annotation.JsonInclude
import com.gsmsv.api.operation.domain.Operation
import java.time.Instant

/** `GET /api/v2/operations/{operation_id}`의 응답이자 SSE `operation` 이벤트의 `data`. 값이 없는 칸도 null로 내보낸다 */
data class OperationResponse(
    val id: String,
    val type: String,
    val resource: OperationTargetResponse,
    val status: String,
    val stage: String,
    val queuePosition: Int,
    val error: OperationErrorResponse?,
    val createdAt: Instant,
    val updatedAt: Instant,
    val finishedAt: Instant?,
) {
    companion object {
        fun from(operation: Operation) =
            OperationResponse(
                id = operation.id,
                type = operation.type.value,
                resource =
                    operation.targetId?.let { OperationTargetResponse(id = it) }
                        ?: OperationTargetResponse(grn = requireNotNull(operation.targetGrn)),
                status = operation.status.value,
                stage = operation.stage.value,
                queuePosition = operation.queuePosition,
                error = operation.error?.let { OperationErrorResponse(it.code, it.message, it.retryable) },
                createdAt = operation.createdAt,
                updatedAt = operation.updatedAt,
                finishedAt = operation.finishedAt,
            )
    }
}

/** 작업 대상. 서비스 자원은 GRN, 하위 자원은 하위 자원 표기다 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class OperationTargetResponse(
    val grn: String? = null,
    val id: String? = null,
)

data class OperationErrorResponse(
    val code: String,
    val message: String,
    val retryable: Boolean,
)
