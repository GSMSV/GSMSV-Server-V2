package com.gsmsv.api.infra.build

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.gsmsv.api.infra.job.InfraJobAccepted
import java.time.Instant

/**
 * Go 원터치 배포 빌드 내부 API 클라이언트 (Internal 13.11 `POST /builds`, `GET /builds/{deployment_id}`, 빌드 로그).
 *
 * 칸 이름은 Contracts-V2 `openapi/internal.yaml`을 따른다. 빌드의 id는 배포 기록 id(`deployment-…`)다.
 * 권한 판단은 하지 않는다. 호출은 로더를 통과한 service에서만 한다.
 * 실패는 [com.gsmsv.api.global.exception.BusinessException]으로 던진다
 * (`CONFLICT` 409, `GATEWAY_SYNC_FAILED` 502, `UPSTREAM_UNAVAILABLE` 503). 빌드 자체의 실패는 작업 상태(13.10)의 `error`로 온다.
 */
interface BuildInfraClient {
    /**
     * 빌드 작업을 맡긴다. [idempotencyKey]에는 그 작업의 operation id(`op-…`)를 넣는다.
     * 같은 배포 기록으로 끝나지 않은 작업이 있거나 키가 다르면 409(`CONFLICT`)다.
     */
    fun createBuild(
        request: InfraBuildRequest,
        idempotencyKey: String,
    ): InfraJobAccepted

    /**
     * 빌드 상태와 결과 이미지. Infra가 다시 떠 기록을 잃었으면 null이다.
     * 부르는 쪽은 그 배포를 실패로 보고 새 배포 기록으로 다시 빌드한다.
     */
    fun getBuild(deploymentId: String): InfraBuildState?

    /**
     * 빌드 로그를 [cursor] 뒤부터 [limit]줄까지 읽는다. [cursor]가 null이면 처음부터다. 빌드 기록이 없으면 null이다.
     */
    fun getBuildLogs(
        deploymentId: String,
        cursor: String? = null,
        limit: Int? = null,
    ): InfraLogPage?
}

/** Infra `BuildRequest`. [env]에는 비밀 변수를 싣지 않는다 (빌드에 쓴 값은 이미지에 남을 수 있다) */
data class InfraBuildRequest(
    @param:JsonProperty("deployment_id") val deploymentId: String,
    @param:JsonProperty("app_id") val appId: String,
    @param:JsonProperty("service_id") val serviceId: String,
    @param:JsonProperty("source") val source: InfraBuildSource,
    @param:JsonProperty("env") val env: List<InfraBuildEnvVar> = emptyList(),
)

/** Infra `BuildSource`. `type` 칸으로 종류를 가린다 */
sealed interface InfraBuildSource {
    @get:JsonProperty("type")
    val type: String
}

/** GitHub 저장소 [repo](`소유자/이름`)의 커밋 [ref]를 받는다. [accessToken]은 비밀값이라 [toString]에 넣지 않는다 */
data class InfraBuildSourceGit(
    @get:JsonProperty("repo") val repo: String,
    @get:JsonProperty("ref") val ref: String,
    @get:JsonProperty("subdir") val subdir: String? = null,
    @get:JsonProperty("access_token") val accessToken: String? = null,
) : InfraBuildSource {
    override val type: String get() = "git"

    override fun toString(): String =
        "InfraBuildSourceGit(repo=$repo, ref=$ref, subdir=$subdir, accessToken=${if (accessToken == null) "null" else MASKED})"
}

/** 올린 압축 파일을 [url]에서 받아 [sha256]을 확인한다. [url]은 짧게 사는 주소라 비밀값으로 다뤄 [toString]에 넣지 않는다 */
data class InfraBuildSourceArchive(
    @get:JsonProperty("url") val url: String,
    @get:JsonProperty("sha256") val sha256: String,
) : InfraBuildSource {
    override val type: String get() = "archive"

    override fun toString(): String = "InfraBuildSourceArchive(url=$MASKED, sha256=$sha256)"
}

/** Infra `BuildEnvVar`. 일반 변수만 싣지만 값은 로그에 남기지 않는다 */
data class InfraBuildEnvVar(
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("value") val value: String,
) {
    override fun toString(): String = "InfraBuildEnvVar(name=$name, value=$MASKED)"
}

/**
 * Infra `BuildState`. [status]·[stage]·[builder]는 Infra가 보낸 문자열 그대로다.
 * [image]는 `succeeded`일 때만 값이 있다. Infra가 다시 뜨면 사라지므로 성공을 보자마자 저장한다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class InfraBuildState(
    @param:JsonProperty("deployment_id") val deploymentId: String,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("stage") val stage: String,
    @param:JsonProperty("builder") val builder: String? = null,
    @param:JsonProperty("image") val image: String? = null,
    @param:JsonProperty("started_at") val startedAt: Instant? = null,
    @param:JsonProperty("finished_at") val finishedAt: Instant? = null,
)

/**
 * Infra `LogPage` (빌드 로그·실행 로그 공통). 다음에 이어 읽을 때 [nextCursor]를 그대로 싣는다.
 * [complete]는 빌드가 끝났고 끝까지 줬을 때만 true다. 실행 로그는 항상 false다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class InfraLogPage(
    @param:JsonProperty("lines") val lines: List<InfraLogLine>,
    @param:JsonProperty("next_cursor") val nextCursor: String,
    @param:JsonProperty("complete") val complete: Boolean,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class InfraLogLine(
    @param:JsonProperty("at") val at: Instant,
    @param:JsonProperty("text") val text: String,
)

/** 비밀값 대신 [toString]에 넣는 표시 */
private const val MASKED = "****"
