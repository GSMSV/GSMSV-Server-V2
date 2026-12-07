package com.gsmsv.api.app.domain

import com.gsmsv.api.global.authorization.Owner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppEnvironmentModelTest {
    private val app = App("app-5r8t2y6w3kqm", "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))

    @Test
    fun `기본값은 standard 종류이고 브랜치가 없으며 자동 재배포를 켠 상태다`() {
        val environment = AppEnvironment("env-7qz3m8k2", app, "production")

        assertEquals(AppEnvironmentKind.STANDARD, environment.kind)
        assertEquals(null, environment.branch)
        assertTrue(environment.autoDeploy)
        assertFalse(environment.waitForCi)
        assertEquals(app.id, environment.parentId)
    }

    @Test
    fun `production은 지울 수 없고 다른 환경은 지울 수 있다`() {
        val production = AppEnvironment("env-7qz3m8k2", app, "production")
        val staging = AppEnvironment("env-8qz3m8k2", app, "staging")

        assertFalse(production.canDelete)
        assertTrue(staging.canDelete)
    }

    @Test
    fun `설정값을 생성 시점에 지정할 수 있다`() {
        val environment =
            AppEnvironment(
                "env-7qz3m8k2",
                app,
                "staging",
                kind = AppEnvironmentKind.STANDARD,
                initialBranch = "develop",
                initialAutoDeploy = false,
                initialWaitForCi = true,
            )

        assertEquals("develop", environment.branch)
        assertFalse(environment.autoDeploy)
        assertTrue(environment.waitForCi)
    }

    @Test
    fun `mutator로 브랜치·자동 재배포·CI 기다리기를 바꿀 수 있다`() {
        val environment = AppEnvironment("env-7qz3m8k2", app, "production")

        environment.changeBranch("develop")
        environment.changeAutoDeploy(false)
        environment.changeWaitForCi(true)

        assertEquals("develop", environment.branch)
        assertFalse(environment.autoDeploy)
        assertTrue(environment.waitForCi)
    }

    @Test
    fun `공백뿐인 브랜치는 거절한다`() {
        val environment = AppEnvironment("env-7qz3m8k2", app, "production")

        assertThrows<IllegalArgumentException> { environment.changeBranch("  ") }
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
