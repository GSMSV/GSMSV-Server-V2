package com.gsmsv.api.global.authorization

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuotaExemptionTest {
    @Test
    fun `관리자가 자기 개인 자원을 다룰 때만 한도를 면제한다`() {
        assertTrue(QuotaExemption.appliesTo(AdminActor(ADMIN_ID), Owner.User(ADMIN_ID)))
    }

    @Test
    fun `관리자라도 다른 사람의 개인 자원이나 팀 자원은 면제하지 않는다`() {
        assertFalse(QuotaExemption.appliesTo(AdminActor(ADMIN_ID), Owner.User(USER_ID)))
        assertFalse(QuotaExemption.appliesTo(AdminActor(ADMIN_ID), Owner.Team(TEAM_ID)))
    }

    @Test
    fun `일반 사용자는 자기 자원이어도 면제하지 않는다`() {
        assertFalse(QuotaExemption.appliesTo(UserActor(USER_ID), Owner.User(USER_ID)))
    }

    private companion object {
        const val ADMIN_ID = "user-adm1n2b3c4d5"
        const val USER_ID = "user-a1b2c3d4e5f6"
        const val TEAM_ID = "team-4p8w2k9m1xza"
    }
}
