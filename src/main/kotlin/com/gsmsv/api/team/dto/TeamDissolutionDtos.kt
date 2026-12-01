package com.gsmsv.api.team.dto

import com.gsmsv.api.operation.dto.OperationRefResponse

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

data class TeamDissolutionAcceptedResponse(
    val operation: OperationRefResponse,
    val resource: TeamDissolutionAcceptedResource,
)

data class TeamDissolutionAcceptedResource(
    val id: String,
    val status: String = "dissolving",
)
