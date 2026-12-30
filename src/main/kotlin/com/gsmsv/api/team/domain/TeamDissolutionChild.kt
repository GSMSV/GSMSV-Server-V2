package com.gsmsv.api.team.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table

@Entity
@Table(name = "team_dissolution_children")
class TeamDissolutionChild(
    @Id
    @Column(length = 40, nullable = false)
    val id: String,
    @Column(name = "parent_operation_id", length = 15, nullable = false)
    val parentOperationId: String,
    @Column(name = "resource_type", length = 16, nullable = false)
    val resourceType: String,
    @Column(name = "resource_id", length = 17, nullable = false)
    val resourceId: String,
    childOperationId: String? = null,
    initiationFailed: Boolean = false,
) {
    @Column(name = "child_operation_id", length = 15)
    var childOperationId: String? = childOperationId

    @Column(name = "initiation_failed", nullable = false)
    var initiationFailed: Boolean = initiationFailed

    fun started(operationId: String) {
        check(childOperationId == null && !initiationFailed)
        childOperationId = operationId
    }

    fun failedToStart() {
        check(childOperationId == null)
        initiationFailed = true
    }
}
