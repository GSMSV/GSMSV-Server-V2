package com.gsmsv.api.notification.channel

import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.service.UserConnectionService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.beans.factory.annotation.Value
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.stereotype.Component

private val log = KotlinLogging.logger {}

// 실제 발송 구현이 들어오기 전까지 쓰는 자리다. 제목·본문·주소는 로그에 남기지 않는다
@Component
class SmtpEmailChannel(
    private val javaMailSender: JavaMailSender,
    @Value("\${app.mail.from}") private val from: String,
    private val userService: com.gsmsv.api.user.service.UserService,
) : NotificationChannel {
    override val type = ChannelType.EMAIL

    override fun send(delivery: NotificationDelivery) {
        val email = userService.findSummariesByIds(listOf(delivery.userId))[delivery.userId]?.email ?: return
        javaMailSender.send(
            SimpleMailMessage().apply {
                setFrom(from)
                setTo(email)
                subject = delivery.title
                text = delivery.body
            },
        )
    }
}

@Component
class LoggingDiscordChannel(
    private val userConnectionService: UserConnectionService,
) : NotificationChannel {
    override val type = ChannelType.DISCORD

    override fun send(delivery: NotificationDelivery) {
        if (!userConnectionService.isConnected(delivery.userId, ConnectionProvider.DISCORD)) return
        log.info { "Discord 알림 발송(로그만): userId=${delivery.userId}, category=${delivery.category.key}" }
    }
}
