package com.gsmsv.api.webhook.repository

import com.gsmsv.api.TestcontainersConfiguration
import com.gsmsv.api.webhook.domain.GitHubWebhookDecision
import com.gsmsv.api.webhook.domain.GitHubWebhookResult
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["gsmsv.security.jwt.secret=dGVzdC1vbmx5LWtleS10ZXN0LW9ubHkta2V5LXRlc3Q="])
@Tag("integration")
class GitHubWebhookDeliveryRepositoryTest
    @Autowired
    constructor(
        private val repository: GitHubWebhookDeliveryRepository,
        private val transactionManager: PlatformTransactionManager,
    ) {
        @Test
        fun `동일 delivery를 동시에 예약해도 한 요청만 판정 주체가 된다`() {
            val deliveryId = UUID.randomUUID().toString()
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            val transactionTemplate = TransactionTemplate(transactionManager)

            try {
                val reservations =
                    (1..2).map {
                        executor.submit<Int> {
                            ready.countDown()
                            assertTrue(start.await(5, TimeUnit.SECONDS))
                            transactionTemplate.execute {
                                val inserted =
                                    repository.insertIfAbsent(
                                        deliveryId,
                                        GitHubWebhookResult.IGNORED.name,
                                        GitHubWebhookDecision.NO_DEPLOY.name,
                                    )
                                if (inserted == 1) {
                                    assertEquals(
                                        1,
                                        repository.updateResult(
                                            deliveryId,
                                            GitHubWebhookResult.LINKED_ACTOR.name,
                                            GitHubWebhookDecision.DEPLOY_ALLOWED.name,
                                        ),
                                    )
                                }
                                inserted
                            }
                        }
                    }

                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                assertEquals(listOf(0, 1), reservations.map { it.get(10, TimeUnit.SECONDS) }.sorted())

                val stored = repository.findById(deliveryId).orElseThrow()
                assertEquals(GitHubWebhookResult.LINKED_ACTOR, stored.result)
                assertEquals(GitHubWebhookDecision.DEPLOY_ALLOWED, stored.decision)
            } finally {
                executor.shutdownNow()
            }
        }
    }
