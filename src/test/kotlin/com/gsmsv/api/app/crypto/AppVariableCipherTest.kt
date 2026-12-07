package com.gsmsv.api.app.crypto

import com.gsmsv.api.app.domain.AppVariableId
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class AppVariableCipherTest {
    private val cipher = AppVariableCipher(Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() }))
    private val id = AppVariableId("service-6b1n5m9k", "env-6b1n5m9k", "API_KEY")

    @Test
    fun `암호화한 값을 같은 칸·이름으로 풀면 원래 값이다`() {
        val encrypted = cipher.encrypt(id, "평문-비밀\u0000/값")

        assertFalse(encrypted.contains("평문-비밀"))
        assertEquals("평문-비밀\u0000/값", cipher.decrypt(id, encrypted))
    }

    @Test
    fun `같은 값도 암호화할 때마다 암호문이 다르다`() {
        assertNotEquals(cipher.encrypt(id, "값"), cipher.encrypt(id, "값"))
    }

    @Test
    fun `다른 칸이나 다른 이름으로 옮긴 암호문은 풀지 않는다`() {
        val encrypted = cipher.encrypt(id, "값")

        assertThrows<IllegalArgumentException> { cipher.decrypt(id.copy(name = "OTHER"), encrypted) }
        assertThrows<IllegalArgumentException> { cipher.decrypt(id.copy(environmentId = "env-8qz3m8k2"), encrypted) }
    }
}
