package com.gsmsv.api.infra.vm

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue
import com.gsmsv.api.infra.job.InfraJobAccepted
import java.time.Instant

/**
 * Go VM 내부 API 클라이언트 (Internal 13.1 VM 만들기, 13.2 VM 지우기, 13.3 전원, 13.4 사양 바꾸기, VM 실제 상태).
 *
 * 칸 이름은 Contracts-V2 `openapi/internal.yaml`을 따른다. 스냅샷(13.5)은 그 기능을 만들 때 더한다.
 *
 * 노드 선택과 VM 번호(`vmid`) 후보는 Server가 정해 넘긴다 (경계 4장 레드라인). 클론 대기 줄은 Infra가 맡는다.
 * 권한 판단은 하지 않는다. 호출은 로더를 통과한 service에서만 한다.
 * 실패는 [com.gsmsv.api.global.exception.BusinessException]으로 던진다
 * (`CONFLICT` 409, `GATEWAY_SYNC_FAILED` 502, `UPSTREAM_UNAVAILABLE` 503). 작업 자체의 실패는 작업 상태(13.10)의 `error`로 온다.
 */
interface VmInfraClient {
    /**
     * VM 만들기 작업을 맡긴다. [idempotencyKey]에는 그 작업의 operation id(`op-…`)를 넣는다.
     * 같은 키로 다시 부르면 Infra는 처음 작업을 다시 준다.
     */
    fun createVm(
        request: InfraVmCreateRequest,
        idempotencyKey: String,
    ): InfraJobAccepted

    /**
     * VM 지우기 작업을 맡긴다. Infra에 그 VM이 없으면 null이다. 부르는 쪽은 이미 지워진 것으로 보고 끝낸다.
     * 만드는 중인 VM은 409(`CONFLICT`)다. 먼저 만들기 작업을 취소해야 한다.
     */
    fun deleteVm(
        vmId: String,
        idempotencyKey: String,
    ): InfraJobAccepted?

    /**
     * 전원 작업을 맡긴다. 이미 그 상태면 Infra가 바로 성공으로 끝낸다. 만료·초기 설정 같은 사용 규칙은 부르는 쪽이 먼저 판단한다.
     * 끝나지 않은 작업이나 Proxmox 잠금이 있으면 409(`CONFLICT`)다.
     */
    fun powerVm(
        vmId: String,
        action: InfraVmPowerAction,
        idempotencyKey: String,
    ): InfraJobAccepted

    /**
     * 사양 바꾸기 작업을 맡긴다. [request]에는 바꿀 칸만 넣고, 값은 바꾼 뒤의 크기다.
     * 켜진 VM의 vCPU·메모리는 다시 켤 때 적용된다 ([InfraVmState.restartRequired]).
     * 디스크를 줄이면 422(`DISK_SHRINK_NOT_ALLOWED`), 끝나지 않은 작업이 있으면 409(`CONFLICT`)다.
     */
    fun resizeVm(
        vmId: String,
        request: InfraVmResizeRequest,
        idempotencyKey: String,
    ): InfraJobAccepted

    /** Proxmox에 있는 VM의 지금 상태. 작업 기록을 잃었거나 사양 변경이 끝났을 때 실제 값을 맞추는 데 쓴다. 없으면 null이다 */
    fun getVm(vmId: String): InfraVmState?
}

/** Infra `VmPowerRequest.action` */
enum class InfraVmPowerAction(
    @get:JsonValue val wire: String,
) {
    START("start"),
    STOP("stop"),
    SHUTDOWN("shutdown"),
    REBOOT("reboot"),
}

data class InfraVmPowerRequest(
    @param:JsonProperty("action") val action: InfraVmPowerAction,
)

/** Infra `VmSpecRequest`. 바꾸지 않는 칸은 null로 두고 보내지 않는다 */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InfraVmResizeRequest(
    @param:JsonProperty("vcpu") val vcpu: Int? = null,
    @param:JsonProperty("memory_mb") val memoryMb: Int? = null,
    @param:JsonProperty("ssd_gb") val ssdGb: Int? = null,
)

data class InfraVmCreateRequest(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("node") val node: String,
    @param:JsonProperty("vmid") val vmid: Int,
    @param:JsonProperty("image") val image: String,
    @param:JsonProperty("vcpu") val vcpu: Int,
    @param:JsonProperty("memory_mb") val memoryMb: Int,
    @param:JsonProperty("ssd_gb") val ssdGb: Int,
    @param:JsonProperty("internal_ip") val internalIp: String,
    @param:JsonProperty("cloud_init") val cloudInit: InfraVmCloudInit,
)

/**
 * 첫 부팅 때 cloud-init이 넣을 값. [passwordHash]는 초기 비밀번호의 SHA-512 crypt(`$6$`) 해시다.
 * 평문은 Server 밖으로 내보내지 않는다. 해시도 비밀값으로 다뤄 로그에 남기지 않는다
 */
data class InfraVmCloudInit(
    @param:JsonProperty("user") val user: String,
    @param:JsonProperty("password_hash") val passwordHash: String,
    @param:JsonProperty("hostname") val hostname: String,
) {
    override fun toString(): String = "InfraVmCloudInit(user=$user, hostname=$hostname)"
}

/** Infra `VmState`. [node]·[vmid]는 운영 정보라 사용자 응답에 옮기지 않는다 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class InfraVmState(
    @param:JsonProperty("id") val id: String,
    @param:JsonProperty("node") val node: String,
    @param:JsonProperty("vmid") val vmid: Int,
    @param:JsonProperty("power") val power: VmPower,
    @param:JsonProperty("vcpu") val vcpu: Int,
    @param:JsonProperty("memory_mb") val memoryMb: Int,
    @param:JsonProperty("ssd_gb") val ssdGb: Int,
    /** Proxmox가 그 VM에 건 잠금(예 `clone`). 없으면 null이다. 있으면 Proxmox가 아직 다루는 중이라 잠시 뒤 다시 묻는다 */
    @param:JsonProperty("lock") val lock: String?,
    /** Infra가 만들기를 끝까지 마쳤다는 표시를 남겼는지. 잠금 없이 false면 만들다 만 VM이다 */
    @param:JsonProperty("provisioned") val provisioned: Boolean,
    @param:JsonProperty("observed_at") val observedAt: Instant,
    /** 켜진 채로 바꾼 vCPU·메모리가 다시 켜기를 기다린다 (13.4). 전원 `reboot`나 끈 뒤 `start`로 풀린다 */
    @param:JsonProperty("restart_required") val restartRequired: Boolean = false,
)
