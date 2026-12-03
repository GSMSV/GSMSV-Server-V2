package com.gsmsv.api.app.domain

enum class AppServiceType(
    val value: String,
) {
    WEB("web"),
    WORKER("worker"),
    ;

    companion object {
        /** API 이름으로 찾는다. 없는 이름이면 null */
        fun fromValue(value: String): AppServiceType? = entries.find { it.value == value }
    }
}
