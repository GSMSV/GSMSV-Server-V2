package com.gsmsv.api.network.dto

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.reflect.KClass

/** IPv4·IPv6 주소 하나 또는 CIDR(`주소/접두사 길이`)만 받는다. null은 통과시킨다 (없으면 모두 허용) */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@MustBeDocumented
@Constraint(validatedBy = [IpOrCidrValidator::class])
annotation class IpOrCidr(
    val message: String = "IP 주소 또는 CIDR 형식이어야 합니다.",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class IpOrCidrValidator : ConstraintValidator<IpOrCidr, String> {
    override fun isValid(
        value: String?,
        context: ConstraintValidatorContext,
    ): Boolean = value == null || IpOrCidrFormat.isValid(value)
}

object IpOrCidrFormat {
    /** IPv6 최대 길이(45자)에 `/128`을 더한 값. DB 칸 길이와 같다 */
    const val MAX_LENGTH = 49

    private val IPV4 = Regex("^((25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])\\.){3}(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])$")

    // 첫 글자를 16진수·콜론으로 묶고 콜론을 꼭 넣어야 InetAddress가 리터럴로만 해석하고 DNS를 조회하지 않는다
    private val IPV6_CHARS = Regex("^[0-9a-fA-F:][0-9a-fA-F:.]*$")
    private val PREFIX = Regex("^(0|[1-9][0-9]{0,2})$")

    fun isValid(value: String): Boolean {
        if (value.isEmpty() || value.length > MAX_LENGTH) return false
        val parts = value.split('/')
        if (parts.size > 2) return false
        val address = parts[0]
        val maxPrefix =
            when {
                IPV4.matches(address) -> 32
                isIpv6(address) -> 128
                else -> return false
            }
        val prefix = parts.getOrNull(1) ?: return true
        return PREFIX.matches(prefix) && prefix.toInt() <= maxPrefix
    }

    private fun isIpv6(address: String): Boolean {
        if (':' !in address || !IPV6_CHARS.matches(address)) return false
        return try {
            InetAddress.getByName(address)
            true
        } catch (_: UnknownHostException) {
            false
        }
    }
}
