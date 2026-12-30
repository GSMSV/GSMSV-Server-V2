package com.gsmsv.api.global.lifecycle

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * 모든 자원이 함께 쓰는 수명 규칙 (Contracts-V2 기능별 정책 8번 "자원 수명 공통 처리").
 * 단계 시각은 모두 만료 시각에서 센다. 정지한 시각은 저장하지 않는다.
 */
object ResourceLifetime {
    /** 만료 이 기간 전부터 연장할 수 있다 */
    val EXTEND_WINDOW: Duration = Duration.ofDays(7)

    /** 한 번 연장할 때 늘어나는 기간 */
    val EXTEND_LENGTH: Duration = Duration.ofDays(14)

    /** 정지 뒤 삭제까지의 유예. 정지가 늦게 처리돼도 만료 시각에서 센다 */
    val GRACE: Duration = Duration.ofDays(3)

    /**
     * 연장한 뒤의 만료 시각. `max(지금, 지금 만료 시각) + 14일`이다.
     * DB 정밀도(마이크로초)에 맞춰 잘라, 응답과 이후 조회 값이 같다.
     *
     * 상태(사용 중·정지 유예)는 부르는 쪽이 먼저 본다.
     *
     * @throws BusinessException 만료 7일 전보다 이르면 409 `EXTENSION_NOT_YET_AVAILABLE` (`details.available_from`)
     */
    fun extendedExpiry(
        now: Instant,
        expiresAt: Instant,
    ): Instant {
        val availableFrom = expiresAt.minus(EXTEND_WINDOW)
        if (now.isBefore(availableFrom)) {
            throw BusinessException(ErrorCode.EXTENSION_NOT_YET_AVAILABLE, details = mapOf("available_from" to availableFrom))
        }
        val base = if (now.isAfter(expiresAt)) now else expiresAt
        return base.plus(EXTEND_LENGTH).truncatedTo(ChronoUnit.MICROS)
    }

    /** 삭제 작업을 시작하는 시각 */
    fun deleteAt(expiresAt: Instant): Instant = expiresAt.plus(GRACE)
}
