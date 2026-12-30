package com.gsmsv.api.global.lifecycle

import com.gsmsv.api.global.authorization.Action
import java.time.Instant

/** `SYSTEM`이 맡긴 작업(operation)의 `created_by`. 사용자 id가 아니라 이 값을 남긴다 */
const val SYSTEM_OPERATION_CREATOR = "system"

/**
 * 자원 종류별 만료 처리. 각 도메인이 구현하고, 언제 무엇을 할지는 [ResourceLifecycleService]가 정한다.
 *
 * 정지·삭제는 `SYSTEM`이 같은 로더를 지나 한다 ([load]). 요청에서 받은 엔티티를 넘기지 않는다.
 */
interface ExpiringResourceHandler<T : ExpiringResource> {
    /** 알림 문구에 쓰는 자원 종류 이름 (예: `VM`) */
    val label: String

    /**
     * [dueBefore]까지 만료되는, 수명 처리를 볼 상태(사용 중·정지·실패·삭제 중)의 자원.
     * 처리할 GRN을 고르는 목록 조회일 뿐이고, 처리하기 전에 [load]로 다시 읽는다.
     */
    fun findDue(dueBefore: Instant): List<T>

    /**
     * `SYSTEM`으로 로더를 지나 자원을 다시 읽는다. 같은 자원을 바꾸는 사용자 요청과 겹치지 않게 잠글 수 있으면 잠근다.
     *
     * @param action [Action.VIEW](알림), [Action.EXPIRE_SUSPEND](정지·멈춤 재시도), [Action.EXPIRE_DELETE](삭제)
     */
    fun load(
        grn: String,
        action: Action,
    ): T

    /** 상태를 정지로 바꿔 사용자 동작(켜기 등)을 막는다. Infra에서 멈추는 일은 [stop]이 한다 */
    fun suspend(resource: T)

    /**
     * 정지한 자원을 Infra에서 멈춘다. 실패해도 예외를 던지지 않고 다음 회차에 다시 부르도록 결과로 알린다.
     *
     * @param attempt 이번 정지에서 앞서 멈춤을 맡긴 횟수
     */
    fun stop(
        resource: T,
        attempt: Int,
    ): StopResult

    /** 사용자 삭제와 같은 비동기 삭제 작업을 시작한다. 확인 헤더는 보지 않는다 */
    fun delete(resource: T)
}

enum class StopResult(
    val stopped: Boolean,
    val requested: Boolean,
) {
    /** 멈춘 것을 확인했다. 더 할 일이 없다 */
    STOPPED(stopped = true, requested = false),

    /** Infra에 멈춤을 맡겼다. 다음 회차에 멈췄는지 확인한다 */
    REQUESTED(stopped = false, requested = true),

    /** 맡기지 못했거나 아직 맡길 수 없다. 다음 회차에 다시 한다 */
    RETRY(stopped = false, requested = false),
}
