package com.gsmsv.api.global.response

/** 자원 응답의 `created_by` 객체. 표시 이름만 주고 사용자 id는 드러내지 않는다 */
data class CreatedByResponse(
    val name: String,
) {
    companion object {
        /** 만든 사람을 보일 수 없으면(탈퇴 등) 빈 이름을 담지 않고 null을 돌려준다 */
        fun of(name: String?): CreatedByResponse? = name?.takeIf { it.isNotBlank() }?.let(::CreatedByResponse)
    }
}
