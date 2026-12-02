package com.gsmsv.api.user.service

import com.gsmsv.api.audit.domain.AuditEventType
import com.gsmsv.api.audit.service.AuditRecorder
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.exception.BusinessException
import com.gsmsv.api.global.exception.ErrorCode
import com.gsmsv.api.user.client.ExternalIdentity
import com.gsmsv.api.user.domain.ConnectionProvider
import com.gsmsv.api.user.repository.UserConnectionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock

@Service
class UserConnectionWriter(
    private val connectionRepository: UserConnectionRepository,
    private val auditRecorder: AuditRecorder,
    private val clock: Clock = Clock.systemUTC(),
) {
    @Transactional
    fun link(
        userId: String,
        provider: ConnectionProvider,
        identity: ExternalIdentity,
    ) {
        if (connectionRepository.existsByUserIdAndProvider(userId, provider)) {
            throw BusinessException(ErrorCode.CONNECTION_EXISTS)
        }
        val inserted =
            connectionRepository.insertIfAbsent(
                userId,
                provider.name,
                identity.userId,
                identity.displayName,
                clock.instant(),
            )
        if (inserted == 0) {
            val code =
                if (connectionRepository.existsByUserIdAndProvider(userId, provider)) {
                    ErrorCode.CONNECTION_EXISTS
                } else {
                    ErrorCode.ALREADY_LINKED
                }
            throw BusinessException(code)
        }
        auditRecorder.record(
            UserActor(userId),
            AuditEventType.USER_CONNECTION_CREATE,
            userId,
            mapOf("provider" to provider.key),
        )
    }

    @Transactional
    fun disconnect(
        userId: String,
        provider: ConnectionProvider,
    ) {
        if (connectionRepository.deleteConnection(userId, provider) == 0) throw BusinessException(ErrorCode.NOT_FOUND)
        auditRecorder.record(
            UserActor(userId),
            AuditEventType.USER_CONNECTION_DELETE,
            userId,
            mapOf("provider" to provider.key),
        )
    }
}
