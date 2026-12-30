package com.gsmsv.api.team.dto

import jakarta.validation.constraints.NotBlank

data class AdminTeamSummaryResponse(
    val id: String,
    val name: String,
    val status: String,
    val leader: AdminTeamLeaderResponse?,
    val memberCount: Long,
    val createdAt: java.time.Instant,
)

data class AdminTeamLeaderResponse(
    val name: String,
    val email: String,
)

data class AdminTeamStatusResponse(
    val id: String,
    val status: String,
)

data class RejectedTeamResponse(
    val id: String,
    val status: String = "rejected",
    val rejectionReason: String,
)

data class RejectTeamRequest(
    @field:NotBlank
    val reason: String,
)
