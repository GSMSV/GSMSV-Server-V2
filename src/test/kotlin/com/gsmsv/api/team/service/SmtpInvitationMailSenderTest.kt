package com.gsmsv.api.team.service

import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Test
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import kotlin.test.assertEquals

class SmtpInvitationMailSenderTest {
    @Test
    fun `초대 메일은 프런트 수락 경로와 토큰을 포함한다`() {
        val javaMailSender = mockk<JavaMailSender>(relaxed = true)
        val sender = SmtpInvitationMailSender(javaMailSender, "sender@example.test", "https://example.test")
        val message = slot<SimpleMailMessage>()

        sender.send("student@example.test", "synthetic-token")

        verify(exactly = 1) { javaMailSender.send(capture(message)) }
        assertEquals(
            "팀 초대를 수락하려면 다음 링크를 여세요: https://example.test/teams/invitations/accept?token=synthetic-token",
            message.captured.text,
        )
    }
}
