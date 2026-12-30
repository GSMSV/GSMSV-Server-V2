package com.gsmsv.api.vm.crypto

import java.security.SecureRandom

/** VM 초기 비밀번호를 무작위로 만든다. 사용자가 옮겨 적기 쉽게 헷갈리는 글자(0·O·1·l·I)를 뺀 영문과 숫자만 쓴다 */
object VmPasswordGenerator {
    private const val LENGTH = 16
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
    private val random = SecureRandom()

    fun generate(): String = String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
}
