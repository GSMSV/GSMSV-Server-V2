package com.gsmsv.api.github.repository

import com.gsmsv.api.github.domain.GithubConnection
import com.gsmsv.api.global.authorization.Owner
import com.gsmsv.api.global.grn.IdGenerator
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Test
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GithubConnectionResourceReaderTest {
    private val repository = mockk<GithubConnectionRepository>()
    private val reader = GithubConnectionResourceReader(repository)

    @Test
    fun `있는 id는 연결을 돌려주고 없는 id는 null이다`() {
        val connection = GithubConnection.start(IdGenerator.githubConnectionId(), Owner.User("user-a1b2c3d4e5f6"), "user-a1b2c3d4e5f6")
        every { repository.findById(connection.id) } returns Optional.of(connection)
        every { repository.findById("ghc-7qz3m8k2x5ra") } returns Optional.empty()

        assertEquals(connection, reader.findById(connection.id))
        assertNull(reader.findById("ghc-7qz3m8k2x5ra"))
    }
}
