package com.gsmsv.api.infra.app

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonValue
import com.gsmsv.api.infra.build.InfraLogPage
import com.gsmsv.api.infra.job.InfraJobAccepted
import com.gsmsv.api.infra.vm.VmMetricSample
import com.gsmsv.api.infra.vm.VmMetricsPeriod
import java.time.Instant

/**
 * Go 원터치 배포 실행 내부 API 클라이언트 (Internal 13.11의 서비스 배포·교체·상태·재시작·로그·사용량·지우기와 환경·앱 지우기).
 *
 * 서비스는 앱×환경의 칸 하나다. 칸은 `app_id`·`env_id`·`service_id` 세 id로 가리킨다.
 * 칸 이름은 Contracts-V2 `openapi/internal.yaml`을 따른다.
 * 권한 판단은 하지 않는다. 호출은 로더를 통과한 service에서만 한다.
 * 실패는 [com.gsmsv.api.global.exception.BusinessException]으로 던진다
 * (`CONFLICT` 409, `GATEWAY_SYNC_FAILED` 502, `UPSTREAM_UNAVAILABLE` 503). 작업 자체의 실패는 작업 상태(13.10)의 `error`로 온다.
 *
 * 명령형 요청의 [idempotencyKey]에는 그 작업의 operation id(`op-…`)를 넣는다. 같은 키로 다시 부르면 Infra는 처음 작업을 다시 준다.
 */
interface AppRuntimeInfraClient {
    /**
     * 칸을 [request]대로 맞춘다. 처음이면 만들고, 있으면 교체한다. 재배포·되돌리기·변수 저장 뒤 재시작도 이 요청이다.
     * 이 칸에 끝나지 않은 작업이 있으면 409(`CONFLICT`)다.
     */
    fun deployService(
        service: InfraServiceRef,
        request: InfraServiceDeployRequest,
        idempotencyKey: String,
    ): InfraJobAccepted

    /** 칸의 실제 상태. 칸이 없으면 null이다. 작업 기록을 잃었을 때 [InfraServiceState.appliedKey]로 배포가 반영됐는지 본다 */
    fun getService(service: InfraServiceRef): InfraServiceState?

    /**
     * 이미지·설정은 그대로 두고 컨테이너만 다시 띄운다. 칸이 없으면 null이다 (만료 정지로 환경을 지웠거나 아직 배포하지 않은 칸).
     * Infra 연동 실패와 가릴 수 있게 null로 돌려준다
     */
    fun restartService(
        service: InfraServiceRef,
        idempotencyKey: String,
    ): InfraJobAccepted?

    /** 칸을 지운다. 이미 없어도 작업을 받는다 */
    fun deleteService(
        service: InfraServiceRef,
        idempotencyKey: String,
    ): InfraJobAccepted

    /** 실행 로그. [cursor]가 null이면 가장 최근 [limit]줄을 준다. 칸이 없으면 null이다 */
    fun getServiceLogs(
        service: InfraServiceRef,
        cursor: String? = null,
        limit: Int? = null,
    ): InfraLogPage?

    /** 칸의 사용량 시계열. 오래된 것부터 준다. 네트워크·디스크 칸은 지금 항상 null이다. 칸이 없으면 null이다 */
    fun getServiceMetrics(
        service: InfraServiceRef,
        period: VmMetricsPeriod,
    ): List<VmMetricSample>?

    /** 앱×환경 하나의 namespace를 통째로 지운다 (환경 지우기, PR 미리보기 닫기, 만료 정지). 이미 없어도 작업을 받는다 */
    fun deleteEnvironment(
        appId: String,
        envId: String,
        idempotencyKey: String,
    ): InfraJobAccepted

    /** 앱의 모든 환경과 이미지·빌드 캐시를 지운다. 이미 없어도 작업을 받는다 */
    fun deleteApp(
        appId: String,
        idempotencyKey: String,
    ): InfraJobAccepted
}

/** 칸 하나를 가리키는 세 id */
data class InfraServiceRef(
    val appId: String,
    val envId: String,
    val serviceId: String,
)

/** Infra `ServiceDeployRequest`. [env]는 변수 **전체**다. 목록에 없는 변수는 Infra가 지운다 */
data class InfraServiceDeployRequest(
    @param:JsonProperty("image") val image: String,
    @param:JsonProperty("registry_auth") val registryAuth: InfraRegistryAuth? = null,
    @param:JsonProperty("kind") val kind: InfraServiceKind,
    @param:JsonProperty("port") val port: Int? = null,
    @param:JsonProperty("command") val command: List<String>? = null,
    @param:JsonProperty("health_check_path") val healthCheckPath: String? = null,
    @param:JsonProperty("vcpu") val vcpu: Double,
    @param:JsonProperty("memory_mb") val memoryMb: Int,
    @param:JsonProperty("env") val env: List<InfraServiceEnvVar> = emptyList(),
    @param:JsonProperty("pre_deploy") val preDeploy: InfraPreDeploy? = null,
)

/** Infra `ServiceDeployRequest.kind` */
enum class InfraServiceKind(
    @get:JsonValue val wire: String,
) {
    WEB("web"),
    WORKER("worker"),
}

/** 비공개 이미지를 받을 로그인 정보. 통째로 비밀값이라 [toString]에 넣지 않는다 */
data class InfraRegistryAuth(
    @param:JsonProperty("username") val username: String,
    @param:JsonProperty("password") val password: String,
) {
    override fun toString(): String = "InfraRegistryAuth($MASKED)"
}

/** Infra `ServiceEnvVar`. [secret]과 상관없이 값은 로그에 남기지 않는다 */
data class InfraServiceEnvVar(
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("value") val value: String,
    @param:JsonProperty("secret") val secret: Boolean,
) {
    override fun toString(): String = "InfraServiceEnvVar(name=$name, value=$MASKED, secret=$secret)"
}

/** 교체 전에 새 이미지로 한 번 돌릴 명령. [timeoutSec]은 1~1800초다 */
data class InfraPreDeploy(
    @param:JsonProperty("command") val command: List<String>,
    @param:JsonProperty("timeout_sec") val timeoutSec: Int,
)

/**
 * Infra `ServiceState`. [phase]는 Infra가 보낸 문자열 그대로다 (`rolling_out`, `running`, `pending`, `crash_loop`).
 * [appliedKey]는 지금 올라간 설정을 보낸 배포 요청의 멱등 키다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class InfraServiceState(
    @param:JsonProperty("service_id") val serviceId: String,
    @param:JsonProperty("env_id") val envId: String,
    @param:JsonProperty("applied_key") val appliedKey: String,
    @param:JsonProperty("image") val image: String,
    @param:JsonProperty("phase") val phase: String,
    @param:JsonProperty("ready") val ready: Boolean,
    @param:JsonProperty("restarts") val restarts: Int,
    @param:JsonProperty("started_at") val startedAt: Instant? = null,
    @param:JsonProperty("observed_at") val observedAt: Instant,
)

/** Infra `VmMetrics` (VM 13.9와 서비스 13.11이 같은 모양). 받은 뒤 [VmMetricSample]로 옮긴다 */
@JsonIgnoreProperties(ignoreUnknown = true)
internal data class InfraMetrics(
    @param:JsonProperty("period") val period: String,
    @param:JsonProperty("points") val points: List<InfraMetricPoint>,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class InfraMetricPoint(
    @param:JsonProperty("at") val at: Instant,
    @param:JsonProperty("cpu_percent") val cpuPercent: Double? = null,
    @param:JsonProperty("memory_mb") val memoryMb: Double? = null,
    @param:JsonProperty("net_in_bps") val netInBps: Double? = null,
    @param:JsonProperty("net_out_bps") val netOutBps: Double? = null,
    @param:JsonProperty("disk_read_bps") val diskReadBps: Double? = null,
    @param:JsonProperty("disk_write_bps") val diskWriteBps: Double? = null,
) {
    fun toSample() =
        VmMetricSample(
            at = at,
            cpuPercent = cpuPercent,
            memoryMb = memoryMb,
            netInBps = netInBps,
            netOutBps = netOutBps,
            diskReadBps = diskReadBps,
            diskWriteBps = diskWriteBps,
        )
}

/** 비밀값 대신 [toString]에 넣는 표시 */
private const val MASKED = "****"
