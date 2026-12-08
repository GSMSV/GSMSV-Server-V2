package com.gsmsv.api.vm.service

import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.grn.GrnParser
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.ResourceType
import com.gsmsv.api.global.lock.AdvisoryLock
import com.gsmsv.api.global.response.FieldErrorDetail
import com.gsmsv.api.global.security.AuthenticatedUser
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.infra.vm.InfraVmCloudInit
import com.gsmsv.api.infra.vm.InfraVmCreateRequest
import com.gsmsv.api.infra.vm.VmInfraClient
import com.gsmsv.api.operation.domain.OperationType
import com.gsmsv.api.operation.dto.OperationAcceptedResponse
import com.gsmsv.api.operation.service.OperationService
import com.gsmsv.api.team.domain.Team
import com.gsmsv.api.vm.crypto.Sha512Crypt
import com.gsmsv.api.vm.crypto.VmPasswordCipher
import com.gsmsv.api.vm.crypto.VmPasswordGenerator
import com.gsmsv.api.vm.domain.Vm
import com.gsmsv.api.vm.dto.CreateVmRequest
import com.gsmsv.api.vm.dto.CreatedVmResource
import com.gsmsv.api.vm.repository.VmRepository
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration

/**
 * VM 만들기 (4.3 개인, 4.4 팀). 접수만 하고 `202`로 답한다. 끝난 뒤 처리는 [VmCreateCompletionHandler]가 한다.
 *
 * 흐름: 형식·최소 사양 검사 → 잠금 → 한도 검사 → 노드·VM 번호·내부 IP 고르기 → VM을 `creating`으로 저장 →
 * operation 등록 → Infra에 VM 만들기를 맡긴다(멱등 키는 operation id). 어느 단계에서 실패해도 트랜잭션이 되돌아가
 * VM과 operation이 남지 않는다.
 *
 * **(미정)** 일반 몫·팀 몫(`POOL_EXHAUSTED`)은 검사하지 않는다. 몫의 크기가 운영·관리자 몫과 서비스 몫이 정해져야
 * 나오기 때문이다 (Contracts-V2 `policies/quota.md` 2·8장). 정해지면 이 흐름의 한도 검사 뒤에 넣는다.
 */
@Service
class VmCommandService(
    private val vmRepository: VmRepository,
    private val advisoryLock: AdvisoryLock,
    private val quotaGuard: VmQuotaGuard,
    private val imageService: VmImageService,
    private val placementService: VmPlacementService,
    private val cipherProvider: ObjectProvider<VmPasswordCipher>,
    private val operationService: OperationService,
    private val vmInfraClient: VmInfraClient,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** 개인 자원은 본인 앞으로만 만들므로 로더 없이 요청자를 소유자로 쓴다. 관리자에게는 1인 한도를 적용하지 않는다 (27번 3장) */
    @Transactional
    fun createPersonalVm(
        user: AuthenticatedUser,
        request: CreateVmRequest,
    ): OperationAcceptedResponse<CreatedVmResource> {
        val isAdmin = user.role == Role.ADMIN
        val lifetime = if (isAdmin) TEAM_LIFETIME else PERSONAL_LIFETIME
        return create(user, Owner.User(user.userId), request, checkQuota = !isAdmin, lifetime)
    }

    /** [team]은 `TeamLoader`가 [com.gsmsv.api.global.authorization.Action.CREATE]로 통과시킨 팀이다. 관리자도 팀 할당량을 적용한다 */
    @Transactional
    fun createTeamVm(
        user: AuthenticatedUser,
        team: Team,
        request: CreateVmRequest,
    ): OperationAcceptedResponse<CreatedVmResource> = create(user, Owner.Team(team.id), request, checkQuota = true, TEAM_LIFETIME)

    private fun create(
        user: AuthenticatedUser,
        owner: Owner,
        request: CreateVmRequest,
        checkQuota: Boolean,
        lifetime: Duration,
    ): OperationAcceptedResponse<CreatedVmResource> {
        val name = request.name.trim()
        val purpose = request.purpose.trim()
        VmRules.requireText(name, purpose)
        val image = imageService.find(request.image) ?: throw fieldError("image", "고를 수 없는 운영체제입니다.")
        val spec = VmSpecRequest(request.vcpu, request.ramGb, request.ssdGb)
        VmRules.requireMinSpec(image, spec)

        advisoryLock.lock("vm:create")
        if (checkQuota) quotaGuard.check(owner, spec)
        val placement = placementService.place(spec)

        val password = VmPasswordGenerator.generate()
        val vm =
            vmRepository.save(
                Vm.create(
                    id = IdGenerator.resourceId(ResourceType.VM),
                    name = name,
                    purpose = purpose,
                    owner = owner,
                    image = image.id,
                    vcpu = spec.vcpu,
                    ramGb = spec.ramGib,
                    ssdGb = spec.ssdGib,
                    initialUsername = image.initialUser,
                    initialPasswordEncrypted = cipher().encrypt(password),
                    createdBy = user.userId,
                    expiresAt = clock.instant().plus(lifetime),
                    placement = placement,
                ),
            )
        // 새로 만든 자원이라 로더를 거치지 않는다. 소유자는 위에서 요청자 본인이거나 로더를 통과한 팀이다
        val operation = operationService.register(OperationType.VM_CREATE, vm, user.userId)
        val accepted =
            vmInfraClient.createVm(
                InfraVmCreateRequest(
                    id = vm.id,
                    node = placement.node,
                    vmid = placement.vmid,
                    image = image.id,
                    vcpu = spec.vcpu,
                    memoryMb = spec.ramGib * MIB_PER_GIB,
                    ssdGb = spec.ssdGib,
                    internalIp = placement.internalIp,
                    // VM id는 RFC 1123 이름 한 칸 모양이라 그대로 호스트 이름으로 쓴다. 표시 이름은 바뀔 수 있어 쓰지 않는다
                    cloudInit = InfraVmCloudInit(user = image.initialUser, passwordHash = Sha512Crypt.hash(password), hostname = vm.id),
                ),
                idempotencyKey = operation.id,
            )
        operationService.attachJob(operation.id, accepted.jobId)
        return OperationAcceptedResponse.of(
            operation,
            CreatedVmResource(grn = GrnParser.format(owner.id, vm.id), status = vm.status.name.lowercase()),
        )
    }

    // 키가 없는 환경에서도 앱은 뜨게 하고, VM을 만들 때만 실패시킨다 (VmCredentialService와 같다)
    private fun cipher(): VmPasswordCipher =
        checkNotNull(cipherProvider.ifAvailable) { "VM 비밀번호 암호화 키(gsmsv.vm.encryption-key)가 설정되지 않았습니다." }

    private fun fieldError(
        field: String,
        reason: String,
    ) = BusinessException(ErrorCode.VALIDATION_FAILED, details = mapOf("fields" to listOf(FieldErrorDetail(field, reason))))

    private companion object {
        const val MIB_PER_GIB = 1024

        // Contracts-V2 policies/feature-policies.md: 개인 VM 14일, 팀 VM과 관리자 개인 VM은 31일
        val PERSONAL_LIFETIME: Duration = Duration.ofDays(14)
        val TEAM_LIFETIME: Duration = Duration.ofDays(31)
    }
}
