package com.gsmsv.api.user.service

import com.gsmsv.api.global.authorization.AdminActor
import com.gsmsv.api.global.authorization.RequestActor
import com.gsmsv.api.global.authorization.UserActor
import com.gsmsv.api.global.grn.IdGenerator
import com.gsmsv.api.global.security.Role
import com.gsmsv.api.user.domain.User
import com.gsmsv.api.user.domain.UserStatus
import com.gsmsv.api.user.dto.UserSummary
import com.gsmsv.api.user.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UserService(
    private val userRepository: UserRepository,
) {
    /** 탈퇴하지 않은 계정을 DataGSM id로 찾는다. 로그인 때 역할과 상태를 확인한다. */
    @Transactional(readOnly = true)
    fun findByDataGsmId(dataGsmId: String): User? = userRepository.findByDataGsmIdAndDeletedAtIsNull(dataGsmId)

    @Transactional(readOnly = true)
    fun findById(id: String): User? = userRepository.findById(id).orElse(null)

    @Transactional(readOnly = true)
    fun findAuthorizationActorById(id: String): RequestActor? =
        userRepository.findById(id).orElse(null)?.takeIf { it.status == UserStatus.ACTIVE && it.deletedAt == null }?.let { user ->
            when (user.role) {
                Role.USER -> UserActor(user.id)
                Role.ADMIN -> AdminActor(user.id)
            }
        }

    @Transactional(readOnly = true)
    fun findByEmail(email: String): User? = userRepository.findByEmailIgnoreCaseAndDeletedAtIsNull(email)

    @Transactional(readOnly = true)
    fun findSummariesByIds(userIds: Collection<String>): Map<String, UserSummary> =
        userRepository
            .findAllById(userIds)
            .associate { user -> user.id to UserSummary(user.id, user.name, user.email) }

    /** 탈퇴한 사용자는 빼고 이름만 준다. 목록 한 장의 사용자를 한 번에 찾는 데 쓴다 */
    @Transactional(readOnly = true)
    fun findActiveNamesByIds(userIds: Collection<String>): Map<String, String> {
        if (userIds.isEmpty()) return emptyMap()
        return userRepository
            .findAllById(userIds)
            .filter { it.deletedAt == null }
            .associate { it.id to it.name }
    }

    @Transactional
    fun findOrCreateFromDataGsm(
        dataGsmId: String,
        email: String,
        name: String,
        grade: Int?,
        classNumber: Int?,
        studentNumber: Int?,
        major: String? = null,
    ): User {
        val existingUser = userRepository.findByDataGsmIdAndDeletedAtIsNull(dataGsmId)
        if (existingUser != null) {
            existingUser.updateFromDataGsm(email, name, grade, classNumber, studentNumber, major)
            return existingUser
        }

        return userRepository.save(
            User(
                id = IdGenerator.userId(),
                dataGsmId = dataGsmId,
                email = email,
                name = name,
                role = Role.USER,
                status = UserStatus.ACTIVE,
                grade = grade,
                classNumber = classNumber,
                studentNumber = studentNumber,
                major = major,
            ),
        )
    }
}
