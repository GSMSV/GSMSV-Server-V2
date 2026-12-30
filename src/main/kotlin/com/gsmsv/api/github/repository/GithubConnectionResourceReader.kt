package com.gsmsv.api.github.repository

import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.global.authorization.GithubConnectionReader
import org.springframework.stereotype.Component

@Component
class GithubConnectionResourceReader(
    private val repository: GithubConnectionRepository,
) : GithubConnectionReader<GithubConnection> {
    override fun findById(id: String): GithubConnection? = repository.findById(id).orElse(null)
}
