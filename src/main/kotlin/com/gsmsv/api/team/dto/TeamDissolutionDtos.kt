package com.gsmsv.api.team.dto

data class TeamDissolutionRequestResponse(
    val status: String = "dissolution_requested",
)

data class TeamDissolutionPreviewResponse(
    val teamId: String,
    val resources: List<TeamDissolutionResourceResponse>,
)

data class TeamDissolutionResourceResponse(
    val grn: String,
    val type: String,
    val name: String,
)
