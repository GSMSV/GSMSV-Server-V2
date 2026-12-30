package com.gsmsv.api.github.domain

/** 콜백에서 소모되는 연결 시도 state. 값 자체는 해시로만 저장한다 ([com.gsmsv.api.github.service.GithubConnectionStateService]). */
data class GithubConnectionState(
    val connectionId: String,
    val redirect: String,
)
