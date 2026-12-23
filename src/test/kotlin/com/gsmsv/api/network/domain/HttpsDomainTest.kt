package com.gsmsv.api.network.domain

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpsDomainTest {
    @Test
    fun `보낸 칸만 바꾸고 다시 반영해야 하므로 pending으로 돌린다`() {
        val domain = HttpsDomain(ID, VM_ID, "my-app", 8080).also { it.markSynced() }

        assertTrue(domain.change(null, 3000))

        assertEquals("my-app", domain.subdomain)
        assertEquals(3000, domain.internalPort)
        assertEquals(SyncStatus.PENDING, domain.syncStatus)
        assertEquals(ID, domain.id)
    }

    @Test
    fun `지금과 같은 값만 보내면 바뀐 게 없어 상태도 그대로 둔다`() {
        val domain = HttpsDomain(ID, VM_ID, "my-app", 8080).also { it.markSynced() }

        assertFalse(domain.change("my-app", 8080))
        assertFalse(domain.change(null, null))

        assertEquals(SyncStatus.SYNCED, domain.syncStatus)
    }

    private companion object {
        const val ID = "domain-4k8m2q9t"
        const val VM_ID = "vm-k3m9x2p7q4ta"
    }
}
