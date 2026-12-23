package com.gsmsv.api.app.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.Table
import java.io.Serializable

@Embeddable
data class AppVariableId(
    @Column(name = "service_id", length = 16)
    val serviceId: String,
    @Column(name = "environment_id", length = 12)
    val environmentId: String,
    @Column(name = "name", length = AppVariable.NAME_MAX_LENGTH)
    val name: String,
) : Serializable {
    val cellId: AppCellId
        get() = AppCellId(serviceId, environmentId)

    companion object {
        fun of(
            cellId: AppCellId,
            name: String,
        ) = AppVariableId(cellId.serviceId, cellId.environmentId, name)
    }
}

/**
 * 칸(서비스 × 환경)의 환경변수 (app-variable.yaml 8.17·8.18).
 *
 * 비밀 변수는 평문을 두지 않고 암호문만 둔다. [sizeBytes]는 이름+평문 값의 UTF-8 바이트 수로,
 * 칸 합계 크기 검사를 비밀 값을 풀지 않고 하려고 저장한다.
 */
@Entity
@Table(name = "app_variables")
class AppVariable private constructor(
    @EmbeddedId
    val id: AppVariableId,
    initialSecret: Boolean,
    initialValue: String?,
    initialEncryptedValue: String?,
    initialSizeBytes: Int,
) {
    @Column(name = "secret", nullable = false)
    final var secret: Boolean = initialSecret
        private set

    /** 일반 변수의 값. 비밀 변수는 `null`이다 */
    @Column(name = "value")
    final var value: String? = initialValue
        private set

    /** 비밀 변수의 암호문. 일반 변수는 `null`이다 */
    @Column(name = "encrypted_value")
    final var encryptedValue: String? = initialEncryptedValue
        private set

    @Column(name = "size_bytes", nullable = false)
    final var sizeBytes: Int = initialSizeBytes
        private set

    val name: String
        get() = id.name

    init {
        require(isValidName(id.name)) { "변수 이름 형식이 올바르지 않습니다." }
    }

    fun changeToPlain(value: String) {
        secret = false
        this.value = value
        encryptedValue = null
        sizeBytes = sizeOf(id.name, value)
    }

    /** [plainValue]는 크기 계산에만 쓰고 저장하지 않는다 */
    fun changeToSecret(
        encryptedValue: String,
        plainValue: String,
    ) {
        secret = true
        value = null
        this.encryptedValue = encryptedValue
        sizeBytes = sizeOf(id.name, plainValue)
    }

    // 엔티티를 로그에 찍어도 값이 나가지 않게 이름만 보인다
    override fun toString(): String = "AppVariable(id=$id, secret=$secret)"

    companion object {
        const val NAME_MAX_LENGTH = 255
        private val NAME_PATTERN = Regex("^[A-Z_][A-Z0-9_]*$")

        fun isValidName(name: String): Boolean = name.length <= NAME_MAX_LENGTH && NAME_PATTERN.matches(name)

        /** 칸 합계 32 KB는 이름+값의 UTF-8 바이트로 센다 (app-variable.yaml) */
        fun sizeOf(
            name: String,
            value: String,
        ): Int = name.toByteArray(Charsets.UTF_8).size + value.toByteArray(Charsets.UTF_8).size

        fun plain(
            id: AppVariableId,
            value: String,
        ) = AppVariable(id, false, value, null, sizeOf(id.name, value))

        fun secret(
            id: AppVariableId,
            encryptedValue: String,
            plainValue: String,
        ) = AppVariable(id, true, null, encryptedValue, sizeOf(id.name, plainValue))
    }
}
