package com.gsmsv.api.global.idempotency

/**
 * `Idempotency-Key` 헤더를 받는 엔드포인트에 붙인다. 계약 명세에 이 헤더가 있는 엔드포인트에만 붙인다.
 *
 * 같은 사용자가 같은 키로 다시 보내면 처리하지 않고 처음 2xx 응답을 24시간 동안 그대로 돌려준다.
 * 같은 키에 메서드·경로·본문이 다르면 422 `IDEMPOTENCY_KEY_REUSED`, 처음 요청이 아직 처리 중이면 409 `CONFLICT`다.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Idempotent
