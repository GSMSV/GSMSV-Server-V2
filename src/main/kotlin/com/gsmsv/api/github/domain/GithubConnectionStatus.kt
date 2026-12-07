package com.gsmsv.api.github.domain

enum class GithubConnectionStatus(
    val value: String,
) {
    CONNECTING("connecting"),
    CONNECTED("connected"),
    FAILED("failed"),
    SUSPENDED("suspended"),
    DISCONNECTED("disconnected"),
}
