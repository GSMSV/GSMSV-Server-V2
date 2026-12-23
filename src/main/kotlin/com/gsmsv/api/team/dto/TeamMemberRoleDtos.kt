package com.gsmsv.api.team.dto

import jakarta.validation.constraints.Pattern

data class ChangeMemberRoleRequest(
    @field:Pattern(regexp = "^(devops|member)$")
    val role: String,
)

data class ChangeMemberRoleResponse(
    val memberId: String,
    val role: String,
)

data class TransferLeaderRequest(
    @field:Pattern(regexp = "^mbr-[0-9a-hjkmnp-tv-z]{12}$")
    val memberId: String,
)

data class TransferLeaderResponse(
    val leaderMemberId: String,
    val myRole: String?,
)
