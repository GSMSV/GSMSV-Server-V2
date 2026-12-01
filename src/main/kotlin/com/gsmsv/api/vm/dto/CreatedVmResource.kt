package com.gsmsv.api.vm.dto

/** VM 작업 `202` 응답의 `resource` 칸 (만들기·전원·사양 변경·삭제). 진행 상태는 operation으로 본다 */
data class CreatedVmResource(
    val grn: String,
    val status: String,
)
