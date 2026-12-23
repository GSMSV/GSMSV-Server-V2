package com.gsmsv.api.app.dto

import com.gsmsv.api.app.domain.Deployment

/** 8.11 압축 파일 배포 응답의 `resource`. 계약 `DeploymentRef` */
data class DeploymentOperationResource(
    val id: String,
    val status: String,
    val trigger: String,
) {
    companion object {
        fun from(deployment: Deployment) = DeploymentOperationResource(deployment.id, deployment.status.value, deployment.trigger.value)
    }
}
