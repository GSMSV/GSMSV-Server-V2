package com.gsmsv.api.infra.health

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty

/** Infra 헬스 체크 (Contracts-V2 `openapi/internal.yaml`의 `GET /healthz`) */
interface InfraHealthClient {
    /**
     * Infra 프로세스가 뜰 때마다 새로 정하는 값. 바뀌었으면 Infra가 다시 떠서 받은 원하는 상태를 잊었다는 뜻이다 (내부 API 공통 규약 7장).
     *
     * @throws com.gsmsv.api.global.exception.BusinessException Infra가 응답하지 않거나 응답을 읽을 수 없으면
     */
    fun bootId(): String
}

/** Infra `Health` */
@JsonIgnoreProperties(ignoreUnknown = true)
data class InfraHealth(
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("boot_id") val bootId: String,
)
