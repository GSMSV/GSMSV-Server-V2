package com.gsmsv.api.app.domain

import com.fasterxml.jackson.annotation.JsonIgnore
import com.gsmsv.api.app.crypto.AppRegistryAuthCipher
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.grn.SubResourceType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppServiceModelTest {
    private val app = App("app-5r8t2y6w3kqm", "앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))

    @Test
    fun `서비스는 앱 하위 id와 web worker 종류 및 수명 상태를 가진다`() {
        val id = IdGenerator.subResourceId(SubResourceType.SERVICE)
        val service = AppService(id, app, "  웹  ", AppServiceType.WEB, AppServiceSource.Archive)

        assertTrue(id.matches(Regex("^service-[0-9a-hjkmnp-tv-z]{8}$")))
        assertEquals(app.id, service.parentId)
        assertEquals("웹", service.name)
        assertEquals(AppServiceStatus.ACTIVE, service.status)
        service.beginDeletion()
        assertEquals(AppServiceStatus.DELETING, service.status)
        assertThrows<IllegalStateException> { service.beginDeletion() }
        assertEquals(setOf("web", "worker"), AppServiceType.entries.map { it.value }.toSet())
        assertEquals(setOf("active", "deleting"), AppServiceStatus.entries.map { it.value }.toSet())
    }

    @Test
    fun `GitHub 소스는 설치 id 대신 연결 id를 보관한다`() {
        val source = AppServiceSource.Github("ghc-5r8t2y6w3kqm", "example/repo", "backend", listOf("backend/**"))
        val service = AppService("service-7qz3m8k2", app, "웹", AppServiceType.WEB, source)

        assertEquals(source, service.source)
    }

    @Test
    fun `이미지 인증 정보는 별도 키로 암호화하고 레지스트리 주소에 묶는다`() {
        val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
        val cipher = AppRegistryAuthCipher(key)
        val auth = cipher.encrypt("registry.example.test", "synthetic-user", "synthetic-password")
        val source = AppServiceSource.Image("registry.example.test/team/image:1", auth)
        val service = AppService("service-7qz3m8k2", app, "웹", AppServiceType.WEB, source)

        assertFalse(auth.ciphertext.contains("synthetic-password"))
        assertEquals("registry.example.test", (service.source as AppServiceSource.Image).registryAuth?.registryAddress)
        assertTrue((service.source as AppServiceSource.Image).hasRegistryAuth)
        assertTrue(AppServiceSource.Image::class.java.getMethod("getRegistryAuth").isAnnotationPresent(JsonIgnore::class.java))
        assertEquals("synthetic-user", cipher.decrypt(auth).username)
        assertEquals("synthetic-password", cipher.decrypt(auth).password)
        assertThrows<IllegalArgumentException> { AppServiceSource.Image("other.example.test/team/image:1", auth) }
        assertThrows<IllegalArgumentException> {
            cipher.decrypt(EncryptedRegistryAuth("other.example.test", auth.ciphertext))
        }
    }

    @Test
    fun `칸은 같은 앱의 서비스와 환경을 묶고 production 서브도메인만 저장한다`() {
        val web = AppService("service-7qz3m8k2", app, "웹", AppServiceType.WEB, AppServiceSource.Archive, initialIsPublic = true)
        val production = app.environments.single()
        val cell = AppCell.of(web, production, "hello-app")

        assertEquals(AppCellId(web.id, production.id), cell.id)
        assertEquals("hello-app", cell.productionSubdomain)
        assertEquals(app.id, cell.appId)
        assertThrows<IllegalArgumentException> { AppCell.of(web, production) }
        assertThrows<IllegalArgumentException> { cell.changeProductionSubdomain(null) }

        val staging = AppEnvironment("env-7qz3m8k2", app, "staging")
        assertThrows<IllegalArgumentException> { AppCell.of(web, staging, "hello-app") }
        val otherApp = App("app-7qz3m8k2x5ra", "다른 앱", Owner.User(USER_ID), USER_ID, Instant.parse("2027-01-01T00:00:00Z"))
        assertThrows<IllegalArgumentException> { AppCell.of(web, otherApp.environments.single()) }
        val worker = AppService("service-8qz3m8k2", app, "작업자", AppServiceType.WORKER, AppServiceSource.Archive)
        assertThrows<IllegalArgumentException> { AppCell.of(worker, production, "hello-app") }
    }

    private companion object {
        const val USER_ID = "user-a1b2c3d4e5f6"
    }
}
