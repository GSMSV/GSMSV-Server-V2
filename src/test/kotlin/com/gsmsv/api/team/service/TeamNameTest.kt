package com.gsmsv.api.team.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.FieldErrorDetail
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TeamNameTest {
    @Test
    fun `앞뒤 공백을 지우고 가운데 공백은 남긴다`() {
        assertEquals("GSMSV 인프라", normalizeTeamName(" \t\u00A0GSMSV 인프라\u3000\u2028\n"))
    }

    @Test
    fun `길이는 코드포인트로 센다`() {
        val name = "😀".repeat(30)

        assertEquals(name, normalizeTeamName(name))
        assertRejected("😀".repeat(31))
    }

    @Test
    fun `공백만 있는 이름은 거절한다`() {
        listOf("", "   ", "\t\n", "\u00A0\u2007\u202F", "\u3000").forEach { assertRejected(it) }
    }

    @Test
    fun `제어 문자와 보이지 않는 서식 문자와 줄 구분자는 거절한다`() {
        listOf(
            '\t',
            '\n',
            '\r',
            '\u0000',
            '\u0085',
            '\u200B',
            '\u200D',
            '\u202E',
            '\u2066',
            '\u2028',
            '\u2029',
        ).forEach { assertRejected("팀${it}이름") }
        // 보충 평면의 태그 문자도 서식 문자다
        assertRejected("팀\uDB40\uDC41이름")
        assertRejected("\uFEFF팀")
    }

    @Test
    fun `한글 채움 문자는 거절하고 일반 한글은 받는다`() {
        listOf('\u115F', '\u1160', '\u3164', '\uFFA0').forEach {
            assertRejected("$it")
            assertRejected("팀${it}이름")
        }
        assertEquals("한글 팀ㅋㅋ", normalizeTeamName("한글 팀ㅋㅋ"))
    }

    private fun assertRejected(name: String) {
        val exception = assertFailsWith<BusinessException> { normalizeTeamName(name) }

        assertEquals(ErrorCode.VALIDATION_FAILED, exception.errorCode)
        val fields = exception.details?.get("fields") as List<*>
        assertEquals("name", (fields.single() as FieldErrorDetail).field)
    }
}
