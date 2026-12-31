package com.gsmsv.api.team.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.response.FieldErrorDetail

private val TEAM_NAME_LENGTH = 1..30

// 팀 이름은 초대 메일에 들어가므로, 메일을 깨거나 다른 이름처럼 보이게 하는 글자를 막는다.
// ZWJ(U+200D)도 FORMAT이라 ZWJ로 이어진 이모지는 거절된다 (계약 TeamName)
private val FORBIDDEN_TYPES =
    setOf(
        Character.CONTROL,
        Character.FORMAT,
        Character.LINE_SEPARATOR,
        Character.PARAGRAPH_SEPARATOR,
    ).map { it.toInt() }.toSet()

// 한글 채움 문자는 유니코드 분류가 글자(Lo)라 위 분류 검사를 통과하지만, 화면에는 보이지 않는다
private val HANGUL_FILLERS = setOf(0x115F, 0x1160, 0x3164, 0xFFA0)

/** 팀 만들기와 다시 신청이 함께 쓰는 팀 이름 검사. 앞뒤 공백을 지운 이름을 돌려주고, 규칙에 어긋나면 400이다. */
fun normalizeTeamName(name: String): String {
    // isWhitespace만으로는 줄 바꿈 없는 공백(U+00A0 등)이 남아 공백뿐인 이름이 통과한다
    val normalized = name.trim { it.isWhitespace() || Character.isSpaceChar(it) }.toString()
    if (normalized.codePointCount(0, normalized.length) !in TEAM_NAME_LENGTH) {
        invalidTeamName("팀 이름은 공백 제거 후 1~30자여야 합니다.")
    }
    if (normalized.codePoints().anyMatch { Character.getType(it) in FORBIDDEN_TYPES || it in HANGUL_FILLERS }) {
        invalidTeamName("팀 이름에는 제어 문자나 보이지 않는 문자를 쓸 수 없습니다.")
    }
    return normalized
}

private fun invalidTeamName(reason: String): Nothing =
    throw BusinessException(
        ErrorCode.VALIDATION_FAILED,
        details = mapOf("fields" to listOf(FieldErrorDetail("name", reason))),
    )
