package com.gsmsv.api.global.authorization

/**
 * 자원 한도를 면제하는지 판단한다. 관리자의 개인 자원에는 1인 한도를 적용하지 않는다 (27번 3장).
 *
 * 소유자·역할 비교를 service에 두지 않으려고 권한 패키지에 둔다 (22번 규칙).
 * 소유자의 역할은 자원에 없으므로 관리자가 **자기** 개인 자원을 다룰 때만 면제한다. 팀 자원은 관리자가 다뤄도 팀 할당량을 적용한다.
 */
object QuotaExemption {
    fun appliesTo(
        actor: RequestActor,
        owner: Owner,
    ): Boolean = actor is AdminActor && owner == Owner.User(actor.userId)
}
