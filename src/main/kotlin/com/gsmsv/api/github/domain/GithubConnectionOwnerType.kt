package com.gsmsv.api.github.domain

import com.gsmsv.api.global.authorization.Owner

enum class GithubConnectionOwnerType {
    USER,
    TEAM,
}

/** [GithubConnectionRepository] 조회용 소유자 종류·id 쌍 (리포지토리는 [Owner]를 모른다) */
fun Owner.toConnectionOwnerType(): GithubConnectionOwnerType =
    when (this) {
        is Owner.User -> GithubConnectionOwnerType.USER
        is Owner.Team -> GithubConnectionOwnerType.TEAM
    }
