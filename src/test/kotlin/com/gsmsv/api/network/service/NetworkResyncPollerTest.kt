package com.gsmsv.api.network.service

import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.global.lock.SessionAdvisoryLock
import com.gsmsv.api.infra.health.FakeInfraHealthClient
import com.gsmsv.api.network.config.NetworkResyncProperties
import com.gsmsv.api.network.repository.NetworkResyncState
import com.gsmsv.api.network.repository.NetworkResyncStateRepository
import com.gsmsv.api.vm.service.VmService
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkResyncPollerTest {
    private val sent = mutableListOf<String>()
    private val failing = mutableMapOf<String, Exception>()
    private var onSend: (String) -> Unit = {}
    private var state = NetworkResyncState()
    private var now = NOW

    private val vmService = mockk<VmService> { every { networkVmIds() } returns listOf(VM_A, VM_B) }
    private val domainService = mockk<DomainService> { every { resyncRoutes() } answers { send("routes") } }
    private val portForwardService =
        mockk<PortForwardService> { every { resync(any()) } answers { send("ports:${firstArg<String>()}") } }
    private val firewallRuleService =
        mockk<FirewallRuleService> { every { resync(any()) } answers { send("firewall:${firstArg<String>()}") } }
    private val health = FakeInfraHealthClient()
    private val stateRepository =
        mockk<NetworkResyncStateRepository> {
            every { find() } answers { state }
            every { recordBootHandled(any()) } answers { state = state.copy(handledBootId = firstArg()) }
            every { recordFullSent(any()) } answers { state = state.copy(lastFullSentAt = firstArg()) }
        }
    private val sessionLock = mockk<SessionAdvisoryLock>()

    // 부른 스레드에서 바로 돌린다
    private val sameThread = mockk<ExecutorService> { every { execute(any()) } answers { firstArg<Runnable>().run() } }

    private fun poller(executor: ExecutorService = sameThread) =
        NetworkResyncPoller(
            NetworkResyncService(vmService, domainService, portForwardService, firewallRuleService),
            health,
            stateRepository,
            sessionLock,
            NetworkResyncProperties(interval = INTERVAL),
            executor,
            mockk<Clock> { every { instant() } answers { now } },
        )

    private var poller = poller()

    @BeforeEach
    fun setUp() {
        health.restart("boot-1")
        every { sessionLock.tryWithLock(any(), any()) } answers {
            secondArg<() -> Unit>().invoke()
            true
        }
    }

    @Test
    fun `처음에는 라우트, VM마다 포트와 방화벽 순서로 전체를 보내고 처리한 것으로 적는다`() {
        poller.poll()

        assertEquals(ALL, sent)
        assertEquals(NetworkResyncState("boot-1", NOW), state)
    }

    @Test
    fun `boot_id가 같고 간격이 지나지 않았으면 보내지 않고, 간격이 지나면 다시 보낸다`() {
        state = NetworkResyncState("boot-1", NOW)

        now = NOW.plus(INTERVAL).minusMillis(1)
        poller.poll()
        assertEquals(emptyList(), sent)

        now = NOW.plus(INTERVAL)
        poller.poll()
        assertEquals(ALL, sent)
        assertEquals(now, state.lastFullSentAt)
    }

    @Test
    fun `boot_id가 바뀌면 간격과 관계없이 전체를 다시 보낸다`() {
        state = NetworkResyncState("boot-1", NOW)
        health.restart("boot-2")

        poller.poll()

        assertEquals(ALL, sent)
        assertEquals("boot-2", state.handledBootId)
    }

    @Test
    fun `하나가 실패해도 나머지를 보내고, 실패한 것만 다시 보내 성공해야 boot_id를 처리한 것으로 적는다`() {
        failing["ports:$VM_A"] = BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)
        failing["firewall:$VM_B"] = IllegalStateException("DB 오류")

        poller.poll()
        assertEquals(ALL, sent)
        assertNull(state.handledBootId)

        sent.clear()
        failing.remove("firewall:$VM_B")
        poller.poll()
        assertEquals(listOf("ports:$VM_A", "firewall:$VM_B"), sent)
        assertNull(state.handledBootId)

        sent.clear()
        failing.clear()
        poller.poll()
        assertEquals(listOf("ports:$VM_A"), sent)
        assertEquals("boot-1", state.handledBootId)

        sent.clear()
        poller.poll()
        assertEquals(emptyList(), sent)
    }

    @Test
    fun `차례 잠금을 오래 기다리다 503이 난 대상은 남기고, Infra가 살아 있으면 나머지를 계속 보낸다`() {
        // 차례가 오지 않은 503은 Infra가 내려간 503과 코드가 같다
        failing["routes"] = BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        failing["firewall:$VM_A"] = BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)

        poller.poll()
        assertEquals(ALL, sent)
        assertEquals(NetworkResyncState(null, NOW), state)

        sent.clear()
        failing.clear()
        poller.poll()
        assertEquals(listOf("routes", "firewall:$VM_A"), sent)
        assertEquals("boot-1", state.handledBootId)
    }

    @Test
    fun `느린 대상이 있어도 스케줄러 스레드는 바로 돌아오고, 보내는 동안의 확인은 넘어간다`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        onSend = {
            started.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        val executor = Executors.newSingleThreadExecutor()
        val poller = poller(executor)

        // 부른 스레드에서 보내면 전체를 다 보낸 뒤에야 돌아와 아래의 sent 개수가 1이 아니다
        poller.poll()
        assertTrue(started.await(10, TimeUnit.SECONDS))
        poller.poll()
        assertEquals(1, sent.size)

        release.countDown()
        executor.shutdown()
        assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(ALL, sent)
    }

    @Test
    fun `실패한 대상이 남은 채 서버가 다시 뜨면 전체를 처음부터 보낸다`() {
        failing["ports:$VM_A"] = BusinessException(ErrorCode.GATEWAY_SYNC_FAILED)
        poller.poll()
        sent.clear()

        poller = poller()
        poller.poll()

        assertEquals(ALL, sent)
    }

    @Test
    fun `보내는 도중에 Infra가 내려가면 멈추고, 돌아오면 못 보낸 것부터 잇는다`() {
        failing["ports:$VM_A"] = BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)
        onSend = { if (it == "ports:$VM_A") health.failWith(BusinessException(ErrorCode.UPSTREAM_UNAVAILABLE)) }
        state = NetworkResyncState("boot-0", NOW)

        poller.poll()
        assertEquals(listOf("routes", "ports:$VM_A"), sent)
        assertEquals(NetworkResyncState("boot-0", NOW), state)

        // 아직 내려가 있으면 아무것도 보내지 않는다
        sent.clear()
        poller.poll()
        assertEquals(emptyList(), sent)

        onSend = {}
        failing.clear()
        health.failWith(null)
        poller.poll()
        assertEquals(ALL.drop(1), sent)
        assertEquals("boot-1", state.handledBootId)
    }

    @Test
    fun `보내는 도중에 Infra가 다시 뜨면 다음 확인 때 전체를 처음부터 보낸다`() {
        onSend = { if (it == "firewall:$VM_A") health.restart("boot-2") }

        poller.poll()
        assertEquals("boot-1", state.handledBootId)

        sent.clear()
        onSend = {}
        poller.poll()
        assertEquals(ALL, sent)
        assertEquals("boot-2", state.handledBootId)
    }

    @Test
    fun `다른 서버가 잠금을 쥐고 있으면 아무것도 하지 않는다`() {
        every { sessionLock.tryWithLock(any(), any()) } returns false

        poller.poll()

        assertEquals(emptyList(), sent)
        assertEquals(NetworkResyncState(), state)
    }

    @Test
    fun `예상하지 못한 오류가 나도 다음 확인 때 다시 한다`() {
        every { sessionLock.tryWithLock(any(), any()) } throws IllegalStateException("DB 연결 실패") andThenAnswer {
            secondArg<() -> Unit>().invoke()
            true
        }

        poller.poll()
        poller.poll()

        assertEquals(ALL, sent)
    }

    private fun send(target: String) {
        sent += target
        onSend(target)
        failing[target]?.let { throw it }
    }

    private companion object {
        const val VM_A = "vm-k3m9x2p7q4ta"
        const val VM_B = "vm-a2b3c4d5e6f7"
        val NOW: Instant = Instant.parse("2026-12-01T00:00:00Z")
        val INTERVAL: Duration = Duration.ofMinutes(10)
        val ALL = listOf("routes", "ports:$VM_A", "firewall:$VM_A", "ports:$VM_B", "firewall:$VM_B")
    }
}
