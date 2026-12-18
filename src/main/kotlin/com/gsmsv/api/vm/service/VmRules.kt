package com.gsmsv.api.vm.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.vm.domain.VmBlock

/** VM 생성·수정·사양 변경이 함께 쓰는 입력 규칙 (Contracts-V2 `openapi/vm.yaml`의 `VmName`·`VmPurpose`·`VmImageMin`) */
internal object VmRules {
    const val NAME_MAX = 40
    const val PURPOSE_MAX = 100

    /** 같은 VM에 하나씩만 돌리는 작업. 하나라도 끝나지 않았으면 409 `OPERATION_IN_PROGRESS`다 */
    val EXCLUSIVE_OPERATIONS = setOf(OperationType.VM_POWER, OperationType.VM_RESIZE, OperationType.VM_DELETE)

    /** VM 상태 때문에 못 하는 이유를 오류로 바꾼다 (Contracts-V2 `openapi/vm.yaml` 오류 표) */
    fun blocked(block: VmBlock): BusinessException =
        BusinessException(
            when (block) {
                VmBlock.NOT_READY -> ErrorCode.VM_NOT_READY
                VmBlock.EXPIRED -> ErrorCode.VM_EXPIRED
                VmBlock.INITIALIZING -> ErrorCode.VM_INITIALIZING
                VmBlock.WRONG_STATE -> ErrorCode.CONFLICT
            },
        )

    fun fieldError(
        field: String,
        reason: String,
    ) = BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail(field, reason))))

    /**
     * 공백을 뺀 [name]·[purpose]의 길이를 검사한다. null인 칸은 보지 않는다 (수정에서 보내지 않은 칸).
     *
     * @throws BusinessException 길이가 맞지 않으면 400 `VALIDATION_FAILED` (`details.fields`)
     */
    fun requireText(
        name: String?,
        purpose: String?,
    ) {
        val fields = mutableListOf<FieldErrorDetail>()
        if (name != null && name.codePointCount(0, name.length) !in 1..NAME_MAX) {
            fields += FieldErrorDetail("name", "VM 이름은 공백 제거 후 1~${NAME_MAX}자여야 합니다.")
        }
        if (purpose != null && purpose.codePointCount(0, purpose.length) !in 1..PURPOSE_MAX) {
            fields += FieldErrorDetail("purpose", "사용 목적은 공백 제거 후 1~${PURPOSE_MAX}자여야 합니다.")
        }
        if (fields.isNotEmpty()) {
            throw BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to fields))
        }
    }

    /** @throws BusinessException [spec]이 [image]의 최소 사양보다 작으면 422 `BELOW_MIN_SPEC` */
    fun requireMinSpec(
        image: VmImage,
        spec: VmSpecRequest,
    ) {
        if (spec.vcpu < image.minVcpu || spec.ramGib < image.minRamGib || spec.ssdGib < image.minSsdGib) {
            throw BusinessException(
                ErrorCode.BELOW_MIN_SPEC,
                details = mapOf("image" to image.id, "min" to specMap(image.minVcpu, image.minRamGib, image.minSsdGib)),
            )
        }
    }

    fun specMap(
        vcpu: Int,
        ramGib: Int,
        ssdGib: Int,
    ): Map<String, Int> = mapOf("vcpu" to vcpu, "ram_gb" to ramGib, "ssd_gb" to ssdGib)
}
