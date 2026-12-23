package com.gsmsv.api.team.service

import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.service.AppCommandService
import com.gsmsv.api.database.service.DatabaseDeletionService
import com.gsmsv.api.database.service.DatabaseResourceReader
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.team.domain.TeamDissolutionChild
import com.gsmsv.api.vm.service.VmDeletionService
import com.gsmsv.api.vm.service.VmResourceReader
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

@Service
class TeamDissolutionChildStarter(
    private val resourceLoader: ServiceResourceLoader,
    private val vmReader: VmResourceReader,
    private val databaseReader: DatabaseResourceReader,
    private val appReader: AppResourceReader,
    private val vmDeletionService: VmDeletionService,
    private val databaseDeletionService: DatabaseDeletionService,
    private val appCommandService: AppCommandService,
) {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun start(
        teamId: String,
        createdBy: String,
        child: TeamDissolutionChild,
    ): String {
        val actor = AdminActor(createdBy)
        val grn = GrnParser.format(teamId, child.resourceId)
        return when (child.resourceType) {
            "vm" -> {
                val vm = resourceLoader.load(actor, grn, Action.DELETE, vmReader)
                // 해체 트랜잭션 안이라 시작만 한다. Infra에 맡기는 일은 VM 삭제 폴러가 한다
                vmDeletionService.scheduleDeletion(actor, vm).id
            }

            "db" -> {
                val database = resourceLoader.load(actor, grn, Action.DELETE, databaseReader)
                databaseDeletionService.beginDeletion(actor, database, database.name, createdBy).operation.id
            }

            "app" -> {
                val app = resourceLoader.load(actor, grn, Action.DELETE, appReader)
                appCommandService.beginDeletion(actor, grn, createdBy, app.name).operation.id
            }

            else -> {
                error("지원하지 않는 팀 해체 자원 종류입니다: ${child.resourceType}")
            }
        }
    }
}
