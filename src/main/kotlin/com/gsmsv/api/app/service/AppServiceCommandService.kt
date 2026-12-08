package com.gsmsv.api.app.service

import com.gsmsv.api.app.crypto.AppRegistryAuthCipher
import com.gsmsv.api.app.domain.App
import com.gsmsv.api.app.domain.AppCell
import com.gsmsv.api.app.domain.AppOwnerType
import com.gsmsv.api.app.domain.AppService
import com.gsmsv.api.app.domain.AppServiceSource
import com.gsmsv.api.app.domain.AppServiceStatus
import com.gsmsv.api.app.domain.AppServiceType
import com.gsmsv.api.app.domain.EncryptedRegistryAuth
import com.gsmsv.api.app.dto.CreateServiceRequest
import com.gsmsv.api.app.dto.CreateServiceSourceRequest
import com.gsmsv.api.app.dto.ServiceCreatedResponse
import com.gsmsv.api.app.dto.ServiceOperationResource
import com.gsmsv.api.app.dto.UpdateServiceRequest
import com.gsmsv.api.app.dto.UpdateServiceResponse
import com.gsmsv.api.app.repository.AppCellRepository
import com.gsmsv.api.app.repository.AppResourceReader
import com.gsmsv.api.app.repository.AppServiceRepository
import com.gsmsv.api.app.repository.AppServiceResourceReader
import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.github.service.GithubConnectionQueryService
import com.gsmsv.api.global.authorization.Action
import com.gsmsv.api.global.authorization.Actor
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.authorization.ServiceResourceLoader
import com.gsmsv.api.global.authorization.SubResourceLoader
import com.gsmsv.api.global.authorization.SubResourceReader
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.global.response.ConfirmationHeaders
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.service.TeamService
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/** 8.8·8.9·8.10 서비스 만들기·수정·삭제 흐름 (Contracts-V2 `openapi/app-service.yaml`). */
@Service
class AppServiceCommandService(
    private val resourceLoader: ServiceResourceLoader,
    private val subResourceLoader: SubResourceLoader,
    private val appReader: AppResourceReader,
    private val serviceReader: AppServiceResourceReader,
    private val queryService: AppServiceQueryService,
    private val teamService: TeamService,
    private val advisoryLock: AdvisoryLock,
    private val quotaService: AppQuotaService,
    private val serviceRepository: AppServiceRepository,
    private val cellRepository: AppCellRepository,
    private val githubConnectionQueryService: GithubConnectionQueryService,
    private val subdomainAvailabilityService: SubdomainAvailabilityService,
    private val auditRecorder: AuditRecorder,
    private val operationService: OperationService,
    private val registryAuthCipher: AppRegistryAuthCipher? = null,
) {
    private val lockingServiceReader =
        object : SubResourceReader<AppService> by serviceReader {
            override fun findById(id: String): AppService? = serviceRepository.findForUpdate(id)
        }

    @Transactional
    fun create(
        actor: Actor,
        appGrn: String,
        request: CreateServiceRequest,
    ): ServiceCreatedResponse {
        val app = resourceLoader.load(actor, appGrn, Action.CREATE, appReader)
        requireApprovedTeamOwner(app)

        val type = AppServiceType.fromValue(request.type) ?: throw invalidField("type", "web 또는 worker여야 합니다.")
        val name = normalizeName(request.name)
        validateSettings(type, request.isPublic, request.subdomain)
        val source = resolveSource(app.owner, request.source)

        val ownerType = if (app.owner is Owner.User) AppOwnerType.USER else AppOwnerType.TEAM
        advisoryLock.lock("app:quota:${ownerType.name}:${app.owner.id}")

        val serviceCount = serviceRepository.countByAppId(app.id)
        if (serviceCount >= AppQuota.SERVICES_PER_APP) {
            throw BusinessException(ErrorCode.QUOTA_EXCEEDED, details = mapOf("limit" to AppQuota.SERVICES_PER_APP, "used" to serviceCount))
        }
        if (serviceRepository.existsByAppIdAndName(app.id, name)) throw BusinessException(ErrorCode.ALREADY_EXISTS)
        request.subdomain?.let { checkSubdomainAvailable(it) }
        checkCapacity(app, type, ownerType)

        val service =
            AppService(
                IdGenerator.subResourceId(SubResourceType.SERVICE),
                app,
                name,
                type,
                source,
                request.startCommand,
                request.isPublic,
                request.healthcheckPath,
                request.preDeployCommand,
                request.preDeployTimeoutSec,
            )
        val saved =
            try {
                serviceRepository.saveAndFlush(service)
            } catch (_: DataIntegrityViolationException) {
                // 잠금 밖의 경로가 같은 이름을 먼저 잡은 경우
                throw BusinessException(ErrorCode.ALREADY_EXISTS)
            }
        try {
            for (environment in app.environments) {
                val cellSubdomain = request.subdomain.takeIf { environment.name == "production" }
                cellRepository.saveAndFlush(AppCell.of(saved, environment, cellSubdomain))
            }
        } catch (_: DataIntegrityViolationException) {
            throw BusinessException(ErrorCode.ALREADY_EXISTS)
        }
        return ServiceCreatedResponse(saved.id, saved.name, saved.type.value)
    }

    /** 8.9 서비스 수정. 보낸 필드만 바꾸고, 소스를 바꾸면 생성과 같은 재확인·감사 로그를 거친다 */
    @Transactional
    fun update(
        actor: Actor,
        appGrn: String,
        serviceId: String,
        request: UpdateServiceRequest,
    ): UpdateServiceResponse {
        if (!request.hasAnyField) throw invalidField(null, "적어도 한 칸은 보내야 합니다.")
        val loaded = subResourceLoader.load(actor, appGrn, serviceId, Action.UPDATE, appReader, lockingServiceReader)
        val app = loaded.parent
        val service = loaded.child
        if (service.status == AppServiceStatus.DELETING) throw BusinessException(ErrorCode.CONFLICT)

        val cell = requireNotNull(cellRepository.findByServiceIdAndEnvironmentName(service.id, "production")) { "production 칸이 없습니다." }
        val mergedIsPublic = request.isPublic ?: service.isPublic
        val mergedSubdomain = if (request.subdomain.isPresent) request.subdomain.value else cell.productionSubdomain
        validateSettings(service.type, mergedIsPublic, mergedSubdomain)

        request.name?.let { service.rename(normalizeName(it)) }
        request.source?.let { service.changeSource(resolveSourceForUpdate(actor, app, service, it)) }
        if (request.isPublic != null) service.changePublic(request.isPublic)
        if (request.startCommand.isPresent) service.changeStartCommand(request.startCommand.value)
        if (request.healthcheckPath.isPresent) service.changeHealthcheckPath(request.healthcheckPath.value)
        if (request.preDeployCommand.isPresent) service.changePreDeployCommand(request.preDeployCommand.value)
        request.preDeployTimeoutSec?.let { service.changePreDeployTimeoutSec(it) }

        val saved =
            try {
                serviceRepository.saveAndFlush(service)
            } catch (_: DataIntegrityViolationException) {
                throw BusinessException(ErrorCode.ALREADY_EXISTS)
            }
        if (request.subdomain.isPresent && mergedSubdomain != cell.productionSubdomain) {
            mergedSubdomain?.let { checkSubdomainAvailable(it) }
            cell.changeProductionSubdomain(mergedSubdomain)
            try {
                cellRepository.saveAndFlush(cell)
            } catch (_: DataIntegrityViolationException) {
                throw BusinessException(ErrorCode.ALREADY_EXISTS)
            }
        }
        return UpdateServiceResponse(queryService.get(actor, app, saved))
    }

    /**
     * 8.10 서비스 삭제. `service.delete` 작업을 등록하고 상태를 `deleting`으로 바꾼 뒤 202로 답한다.
     * 실제 정리(칸 삭제)는 [AppServiceDeletionPoller]가 [finishDeletion]으로 한다
     */
    @Transactional
    fun beginDeletion(
        actor: Actor,
        appGrn: String,
        serviceId: String,
        confirmName: String?,
        createdBy: String,
    ): OperationAcceptedResponse<ServiceOperationResource> {
        val loaded = subResourceLoader.load(actor, appGrn, serviceId, Action.DELETE, appReader, lockingServiceReader)
        val app = loaded.parent
        val service = loaded.child
        ConfirmationHeaders.requireName(confirmName, service.name)
        if (service.status == AppServiceStatus.DELETING) throw BusinessException(ErrorCode.CONFLICT)
        service.beginDeletion()
        val saved = serviceRepository.saveAndFlush(service)
        val operation = operationService.register(OperationType.SERVICE_DELETE, app, saved, createdBy)
        return OperationAcceptedResponse.of(operation, ServiceOperationResource(saved.id, saved.status.value))
    }

    /** 칸은 DB 외래 키 `ON DELETE CASCADE`로 서비스와 함께 지워진다 (production 서브도메인도 함께 풀린다) */
    @Transactional
    fun finishDeletion(service: AppService) {
        serviceRepository.delete(service)
    }

    /** 승인 대기·거절 팀의 앱에는 서비스를 만들 수 없다. 개인 앱은 통과한다 */
    private fun requireApprovedTeamOwner(app: App) {
        val owner = app.owner
        if (owner !is Owner.Team) return
        val team = teamService.findById(owner.id) ?: throw BusinessException(ErrorCode.RESOURCE_NOT_FOUND)
        if (!team.approved) throw BusinessException(ErrorCode.TEAM_NOT_APPROVED)
    }

    private fun normalizeName(name: String): String {
        val normalized = name.trim()
        if (normalized.codePointCount(0, normalized.length) !in 1..30) {
            throw invalidField("name", "서비스 이름은 공백 제거 후 1~30자여야 합니다.")
        }
        return normalized
    }

    private fun validateSettings(
        type: AppServiceType,
        isPublic: Boolean,
        subdomain: String?,
    ) {
        when (type) {
            AppServiceType.WEB -> {
                if (isPublic != (subdomain != null)) {
                    throw invalidField("subdomain", "공개 web 서비스는 서브도메인이 필요하고, 비공개 web 서비스는 서브도메인을 가질 수 없습니다.")
                }
            }

            AppServiceType.WORKER -> {
                if (isPublic) throw invalidField("public", "worker는 공개 주소를 가질 수 없습니다.")
                if (subdomain != null) throw invalidField("subdomain", "worker는 서브도메인을 가질 수 없습니다.")
            }
        }
    }

    private fun resolveSource(
        owner: Owner,
        request: CreateServiceSourceRequest,
    ): AppServiceSource =
        when (request) {
            is CreateServiceSourceRequest.Github -> {
                githubConnectionQueryService.verifyForService(request.connectionId, owner, request.repo)
                AppServiceSource.Github(request.connectionId, request.repo, request.rootDir, request.watchPaths)
            }

            is CreateServiceSourceRequest.Image -> {
                val auth = if (request.registryAuth.isPresent) request.registryAuth.value else null
                val registryAuth = auth?.let { encryptRegistryAuth(request.image, it.username, it.password) }
                AppServiceSource.Image(request.image, registryAuth)
            }

            CreateServiceSourceRequest.Archive -> {
                AppServiceSource.Archive
            }
        }

    /** Patchable은 Bean Validation의 @Valid가 안쪽 값까지 전파되지 않으므로 여기서 직접 검사한다 */
    private fun encryptRegistryAuth(
        image: String,
        username: String,
        password: String,
    ): EncryptedRegistryAuth {
        if (username.isBlank() || password.isBlank()) {
            throw invalidField("source.registry_auth", "레지스트리 인증 정보는 비어 있을 수 없습니다.")
        }
        return (registryAuthCipher ?: throw BusinessException(ErrorCode.REGISTRY_AUTH_NOT_CONFIGURED))
            .encrypt(registryAddressOf(image), username, password)
    }

    /** 소스 변경은 생성과 같은 재확인을 거치고, 저장소 연결·레지스트리 인증 정보 변경은 감사 로그에 남긴다 */
    private fun resolveSourceForUpdate(
        actor: Actor,
        app: App,
        service: AppService,
        request: CreateServiceSourceRequest,
    ): AppServiceSource {
        val target = GrnParser.formatSubResource(app.owner.id, app.id, service.id)
        auditRecorder.record(actor, AuditEventType.APP_SERVICE_SOURCE_CHANGE, target)
        return when (request) {
            is CreateServiceSourceRequest.Github -> {
                githubConnectionQueryService.verifyForService(request.connectionId, app.owner, request.repo)
                recordRegistryAuthChangeIfCleared(service.source, actor, target)
                AppServiceSource.Github(request.connectionId, request.repo, request.rootDir, request.watchPaths)
            }

            is CreateServiceSourceRequest.Image -> {
                resolveImageSourceForUpdate(request, service.source, actor, target)
            }

            CreateServiceSourceRequest.Archive -> {
                recordRegistryAuthChangeIfCleared(service.source, actor, target)
                AppServiceSource.Archive
            }
        }
    }

    private fun resolveImageSourceForUpdate(
        request: CreateServiceSourceRequest.Image,
        current: AppServiceSource,
        actor: Actor,
        target: String,
    ): AppServiceSource.Image {
        val currentAuth = (current as? AppServiceSource.Image)?.registryAuth
        val registryAuth =
            when {
                request.registryAuth.isPresent && request.registryAuth.value != null -> {
                    val auth = requireNotNull(request.registryAuth.value)
                    auditRecorder.record(actor, AuditEventType.APP_SERVICE_REGISTRY_AUTH_CHANGE, target, mapOf("action" to "set"))
                    encryptRegistryAuth(request.image, auth.username, auth.password)
                }

                request.registryAuth.isPresent -> {
                    if (currentAuth != null) {
                        auditRecorder.record(actor, AuditEventType.APP_SERVICE_REGISTRY_AUTH_CHANGE, target, mapOf("action" to "cleared"))
                    }
                    null
                }

                else -> {
                    if (currentAuth != null && currentAuth.registryAddress != registryAddressOf(request.image)) {
                        throw invalidField(
                            "source.registry_auth",
                            "레지스트리 주소가 바뀌어 저장된 인증 정보를 쓸 수 없습니다. 새 인증 정보나 null을 보내 주세요.",
                        )
                    }
                    currentAuth
                }
            }
        return AppServiceSource.Image(request.image, registryAuth)
    }

    /** 이미지가 아닌 종류로 바꾸는데 지금 레지스트리 인증 정보가 있으면 지워진다는 사실을 감사 로그에 남긴다 */
    private fun recordRegistryAuthChangeIfCleared(
        current: AppServiceSource,
        actor: Actor,
        target: String,
    ) {
        if ((current as? AppServiceSource.Image)?.hasRegistryAuth == true) {
            auditRecorder.record(actor, AuditEventType.APP_SERVICE_REGISTRY_AUTH_CHANGE, target, mapOf("action" to "cleared"))
        }
    }

    /** 첫 구간이 호스트(점·콜론 포함 또는 localhost)로 보일 때만 레지스트리 주소로 본다. `nginx`, `user/app` 같은 Docker Hub 참조는 아니다 */
    private fun registryAddressOf(image: String): String {
        val host = image.substringBefore('/')
        val looksLikeHost = host != image && (host.contains('.') || host.contains(':') || host == "localhost")
        if (!looksLikeHost) throw invalidField("source.registry_auth", "비공개 레지스트리 주소가 있는 이미지 참조여야 합니다.")
        return host
    }

    private fun checkSubdomainAvailable(subdomain: String) {
        val availability = subdomainAvailabilityService.check(subdomain)
        if (availability.available) return
        when (availability.reason) {
            "taken" -> throw BusinessException(ErrorCode.ALREADY_EXISTS)
            "reserved" -> throw invalidField("subdomain", "예약어는 서브도메인으로 쓸 수 없습니다.")
            else -> throw invalidField("subdomain", "서브도메인 형식이 올바르지 않습니다.")
        }
    }

    /** 새 칸들의 메모리 합계와(워커라면) 상시 실행 칸 수가 소유자 한도를 넘지 않는지 확인한다 */
    private fun checkCapacity(
        app: App,
        type: AppServiceType,
        ownerType: AppOwnerType,
    ) {
        val usage = if (ownerType == AppOwnerType.USER) quotaService.personalUsage(app.owner.id) else quotaService.teamUsage(app.owner.id)
        val newMemoryMib = usage.memoryUsedMib + app.environments.size * AppCell.DEFAULT_MEMORY_MIB
        if (newMemoryMib > usage.memoryLimitMib) {
            throw BusinessException(ErrorCode.QUOTA_EXCEEDED, details = mapOf("limit" to usage.memoryLimitMib, "used" to newMemoryMib))
        }
        if (type == AppServiceType.WORKER) {
            val newAlwaysOn = usage.alwaysOnUsed + 1
            if (newAlwaysOn > usage.alwaysOnLimit) {
                throw BusinessException(ErrorCode.QUOTA_EXCEEDED, details = mapOf("limit" to usage.alwaysOnLimit, "used" to newAlwaysOn))
            }
        }
    }

    private fun invalidField(
        field: String?,
        reason: String,
    ): BusinessException =
        BusinessException(
            ErrorCode.VALIDATION_FAILED,
            details =
                mapOf("fields" to listOf(FieldErrorDetail(field, reason))),
        )
}
