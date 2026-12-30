package com.gsmsv.api.app.domain

import com.gsmsv.api.global.authorization.Owner
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppCellModelTest {
    private val app = App("app-5r8t2y6w3kqm", "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
    private val production = app.environments.single()

    @Test
    fun `새 칸은 메모리 512 CPU 0 5로 시작하고 워커 production만 기본 상시 실행이다`() {
        val web = AppService("service-7qz3m8k2", app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
        val worker = AppService("service-8qz3m8k2", app, "워커", AppServiceType.WORKER, AppServiceSource.Archive)
        val staging = AppEnvironment("env-8qz3m8k2", app, "staging")

        val webCell = AppCell.of(web, production)
        val workerProdCell = AppCell.of(worker, production)
        val workerStagingCell = AppCell.of(worker, staging)

        assertEquals(512, webCell.memoryMb)
        assertEquals(0.5, webCell.cpu)
        assertFalse(webCell.alwaysOn)
        assertFalse(webCell.runInNonProduction)
        assertEquals(null, webCell.databaseId)
        assertTrue(workerProdCell.alwaysOn)
        assertFalse(workerStagingCell.alwaysOn)
    }

    @Test
    fun `메모리와 CPU는 범위 안에서만 바꿀 수 있다`() {
        val web = AppService("service-7qz3m8k2", app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
        val cell = AppCell.of(web, production)

        cell.changeMemoryMb(1024)
        cell.changeCpu(1.0)
        assertEquals(1024, cell.memoryMb)
        assertEquals(1.0, cell.cpu)

        assertThrows<IllegalArgumentException> { cell.changeMemoryMb(511) }
        assertThrows<IllegalArgumentException> { cell.changeMemoryMb(1025) }
        assertThrows<IllegalArgumentException> { cell.changeCpu(0.0) }
        assertThrows<IllegalArgumentException> { cell.changeCpu(1.1) }
    }

    @Test
    fun `web 칸만 상시 실행을 바꿀 수 있고 worker는 거절한다`() {
        val web = AppService("service-7qz3m8k2", app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
        val worker = AppService("service-8qz3m8k2", app, "워커", AppServiceType.WORKER, AppServiceSource.Archive)
        val webCell = AppCell.of(web, production)
        val workerCell = AppCell.of(worker, production)

        webCell.changeAlwaysOn(true)
        assertTrue(webCell.alwaysOn)
        assertThrows<IllegalArgumentException> { workerCell.changeAlwaysOn(false) }
    }

    @Test
    fun `run_in_non_production과 DB 연결은 자유롭게 바꿀 수 있다`() {
        val web = AppService("service-7qz3m8k2", app, "웹", AppServiceType.WEB, AppServiceSource.Archive)
        val cell = AppCell.of(web, production)

        cell.changeRunInNonProduction(true)
        cell.connectDatabase("db-k3m9x2p7q4ta")
        assertTrue(cell.runInNonProduction)
        assertEquals("db-k3m9x2p7q4ta", cell.databaseId)

        cell.connectDatabase(null)
        assertEquals(null, cell.databaseId)
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
