package com.gsmsv.api.network.service

import io.github.oshai.kotlinlogging.KotlinLogging

private val log = KotlinLogging.logger {}

/**
 * 저장한 뒤 [send]로 Infra에 반영한다. 반영에 실패하면 [revert]로 DB를 바꾸기 전으로 되돌리고 원래 오류를 그대로 던진다
 * (명세 502 `GATEWAY_SYNC_FAILED`: 서버가 저장한 기록을 되돌린다).
 *
 * 되돌리기까지 실패하면 기록이 남는다. 원래 오류를 가리지 않고 로그로 남긴다
 */
internal fun sendOrRevert(
    target: String,
    send: () -> Unit,
    revert: () -> Unit,
) {
    try {
        send()
    } catch (e: Exception) {
        // BusinessException 외의 오류로 반영이 실패해도 DB를 되돌려야 한다
        try {
            revert()
        } catch (revertFailure: Exception) {
            e.addSuppressed(revertFailure)
            log.error(revertFailure) { "반영에 실패한 네트워크 기록을 되돌리지 못했다: target=$target" }
        }
        throw e
    }
}

/**
 * 반영이 끝난 뒤 `sync_status`를 적는다. 이미 Infra에 반영됐으므로 적지 못해도 요청은 성공이다.
 * 실패로 답하면 사용자가 다시 추가해 같은 규칙이 둘이 된다
 */
internal fun recordSynced(
    target: String,
    record: () -> Unit,
) {
    try {
        record()
    } catch (e: Exception) {
        log.warn(e) { "반영은 끝났지만 반영 상태를 적지 못했다: target=$target" }
    }
}
