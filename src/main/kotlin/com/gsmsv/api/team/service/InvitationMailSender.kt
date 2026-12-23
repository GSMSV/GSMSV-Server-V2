package com.gsmsv.api.team.service

import org.springframework.beans.factory.annotation.Value
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.stereotype.Component

interface InvitationMailSender {
    fun send(
        email: String,
        token: String,
    )
}

@Component
class SmtpInvitationMailSender(
    private val javaMailSender: JavaMailSender,
    @Value("\${app.mail.from}") private val from: String,
    @Value("\${app.web-url}") private val webUrl: String,
) : InvitationMailSender {
    override fun send(
        email: String,
        token: String,
    ) {
        val message =
            SimpleMailMessage().apply {
                setFrom(from)
                setTo(email)
                subject = "GSMSV 팀 초대"
                text = "팀 초대를 수락하려면 다음 링크를 여세요: $webUrl/teams/invitations/accept?token=$token"
            }
        javaMailSender.send(message)
    }
}
