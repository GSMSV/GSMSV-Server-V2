package com.gsmsv.api.app.crypto

import com.gsmsv.api.app.domain.AppVariableId
import com.gsmsv.api.database.crypto.DatabasePasswordCipher

/**
 * 비밀 변수 값을 저장할 때 쓰는 AES-256-GCM 암호화. 키는 다른 암호화와 따로 둔다.
 *
 * 칸·이름도 암호문에 넣어, 암호문을 다른 칸이나 다른 이름의 변수에 옮겨 쓰지 못하게 한다.
 */
class AppVariableCipher(
    base64Key: String,
) {
    private val delegate = DatabasePasswordCipher(base64Key)

    fun encrypt(
        id: AppVariableId,
        value: String,
    ): String = delegate.encrypt(bindingOf(id) + SEPARATOR + value)

    fun decrypt(
        id: AppVariableId,
        ciphertext: String,
    ): String {
        val parts = delegate.decrypt(ciphertext).split(SEPARATOR, limit = 2)
        require(parts.size == 2 && parts[0] == bindingOf(id)) { "비밀 변수의 칸·이름이 다릅니다." }
        return parts[1]
    }

    // 서비스·환경 id와 변수 이름에는 NUL이 들어갈 수 없어(형식 검사) 값과 섞이지 않는다
    private fun bindingOf(id: AppVariableId): String = listOf(id.serviceId, id.environmentId, id.name).joinToString("/")

    private companion object {
        const val SEPARATOR = '\u0000'
    }
}
