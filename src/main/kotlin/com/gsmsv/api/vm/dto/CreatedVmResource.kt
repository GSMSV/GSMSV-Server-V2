package com.gsmsv.api.vm.dto

/** VM 만들기 `202` 응답의 `resource` 칸. 진행 상태는 operation으로 본다 */
data class CreatedVmResource(
    val grn: String,
    val status: String,
)
