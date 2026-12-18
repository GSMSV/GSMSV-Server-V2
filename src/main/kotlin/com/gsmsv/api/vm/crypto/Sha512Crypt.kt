package com.gsmsv.api.vm.crypto

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SHA-512 crypt(`$6$`) 해시. Ulrich Drepper의 "Unix crypt using SHA-256 and SHA-512" 명세를 그대로 구현했다.
 *
 * Infra의 VM 만들기(Contracts-V2 `openapi/internal.yaml` `VmCloudInit.password_hash`)는 이 모양만 받는다.
 * Proxmox와 cloud-init이 해시로 알아보는 모양 중 하나라서 평문 대신 넘길 수 있다. yescrypt(`$y$`)는 알아보지 못한다.
 * 의존성을 늘리지 않으려고 직접 구현했다.
 */
object Sha512Crypt {
    private const val PREFIX = "\$6\$"
    private const val ROUNDS_PREFIX = "rounds="
    private const val DEFAULT_ROUNDS = 5000
    private const val MIN_ROUNDS = 1000
    private const val MAX_ROUNDS = 999_999_999
    private const val MAX_SALT_LENGTH = 16
    private const val ITOA64 = "./0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

    // 명세가 정한 결과 바이트의 순서. 세 바이트씩 묶어 4글자로 바꾼다
    private val BYTE_ORDER =
        intArrayOf(
            0,
            21,
            42,
            22,
            43,
            1,
            44,
            2,
            23,
            3,
            24,
            45,
            25,
            46,
            4,
            47,
            5,
            26,
            6,
            27,
            48,
            28,
            49,
            7,
            50,
            8,
            29,
            9,
            30,
            51,
            31,
            52,
            10,
            53,
            11,
            32,
            12,
            33,
            54,
            34,
            55,
            13,
            56,
            14,
            35,
            15,
            36,
            57,
            37,
            58,
            16,
            59,
            17,
            38,
            18,
            39,
            60,
            40,
            61,
            19,
            62,
            20,
            41,
        )

    private val random = SecureRandom()

    /** 무작위 16자 솔트로 [password]의 해시를 만든다 */
    fun hash(password: String): String = hash(password, randomSalt())

    /**
     * [salt]는 앞 16자만 쓴다. [rounds]를 주면 값과 상관없이 결과에 `rounds=`를 남기고, 주지 않으면 5000번 돌리고 남기지 않는다.
     * 명세대로 [rounds]는 1000~999,999,999로 맞추고, 결과의 `rounds=`에도 맞춘 값을 쓴다.
     * 명세의 테스트 벡터와 비교할 수 있게 공개한다.
     */
    fun hash(
        password: String,
        salt: String,
        rounds: Int? = null,
    ): String {
        val effectiveRounds = rounds?.coerceIn(MIN_ROUNDS, MAX_ROUNDS) ?: DEFAULT_ROUNDS
        val saltText = salt.take(MAX_SALT_LENGTH)
        require(saltText.all { it in ITOA64 }) { "솔트에 쓸 수 없는 글자가 있습니다." }
        val p = password.toByteArray(Charsets.UTF_8)
        val s = saltText.toByteArray(Charsets.US_ASCII)

        val b = sha512 { update(p, s, p) }
        val a =
            sha512 {
                update(p, s)
                repeatBytes(b, p.size)
                var length = p.size
                while (length > 0) {
                    update(if ((length and 1) == 1) b else p)
                    length = length shr 1
                }
            }
        val pBytes = sequenceFrom(sha512 { repeat(p.size) { update(p) } }, p.size)
        val sBytes = sequenceFrom(sha512 { repeat(16 + (a[0].toInt() and 0xff)) { update(s) } }, s.size)

        var c = a
        for (i in 0 until effectiveRounds) {
            val previous = c
            c =
                sha512 {
                    update(if (i % 2 == 1) pBytes else previous)
                    if (i % 3 != 0) update(sBytes)
                    if (i % 7 != 0) update(pBytes)
                    update(if (i % 2 == 1) previous else pBytes)
                }
        }

        val roundsPart = if (rounds == null) "" else "$ROUNDS_PREFIX$effectiveRounds\$"
        return "$PREFIX$roundsPart$saltText\$${encode(c)}"
    }

    private fun randomSalt(): String = String(CharArray(MAX_SALT_LENGTH) { ITOA64[random.nextInt(ITOA64.length)] })

    private inline fun sha512(block: MessageDigest.() -> Unit): ByteArray = MessageDigest.getInstance("SHA-512").apply(block).digest()

    private fun MessageDigest.update(vararg parts: ByteArray) = parts.forEach { update(it) }

    /** [source]를 이어 붙여 [length] 바이트만큼 넣는다 */
    private fun MessageDigest.repeatBytes(
        source: ByteArray,
        length: Int,
    ) {
        var remaining = length
        while (remaining > source.size) {
            update(source)
            remaining -= source.size
        }
        update(source, 0, remaining)
    }

    /** [digest]를 이어 붙여 [length] 바이트로 만든다 */
    private fun sequenceFrom(
        digest: ByteArray,
        length: Int,
    ): ByteArray = ByteArray(length) { digest[it % digest.size] }

    private fun encode(digest: ByteArray): String {
        val out = StringBuilder()
        for (i in BYTE_ORDER.indices step 3) {
            appendBase64(out, digest[BYTE_ORDER[i]], digest[BYTE_ORDER[i + 1]], digest[BYTE_ORDER[i + 2]], 4)
        }
        appendBase64(out, 0, 0, digest[63], 2)
        return out.toString()
    }

    private fun appendBase64(
        out: StringBuilder,
        b2: Byte,
        b1: Byte,
        b0: Byte,
        length: Int,
    ) {
        var w = ((b2.toInt() and 0xff) shl 16) or ((b1.toInt() and 0xff) shl 8) or (b0.toInt() and 0xff)
        repeat(length) {
            out.append(ITOA64[w and 0x3f])
            w = w shr 6
        }
    }
}
