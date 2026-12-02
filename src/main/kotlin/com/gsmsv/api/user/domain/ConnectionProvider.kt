package com.gsmsv.api.user.domain

enum class ConnectionProvider(
    val key: String,
    val queryKey: String,
) {
    GITHUB("github", "github"),
    DISCORD("discord", "discord"),
}
