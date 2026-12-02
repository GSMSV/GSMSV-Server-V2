package com.gsmsv.api.app.crypto

import com.gsmsv.api.app.domain.EncryptedRegistryAuth
import com.gsmsv.api.database.crypto.DatabasePasswordCipher

/** 별도 키를 쓰는 AES-256-GCM 암호화. 주소도 암호문에 넣어 다른 레지스트리에 재사용하지 못하게 한다. */
class AppRegistryAuthCipher(
    base64Key: String,
) {
    private val delegate = DatabasePasswordCipher(base64Key)

    fun encrypt(
        registryAddress: String,
        username: String,
        password: String,
    ): EncryptedRegistryAuth {
        require(registryAddress.isNotBlank() && username.isNotBlank() && password.isNotBlank()) { "레지스트리 인증 정보가 비어 있습니다." }
        require(listOf(registryAddress, username, password).none { SEPARATOR in it }) { "레지스트리 인증 정보 형식이 올바르지 않습니다." }
        val plain = listOf(registryAddress, username, password).joinToString(SEPARATOR.toString())
        return EncryptedRegistryAuth(registryAddress, delegate.encrypt(plain))
    }

    fun decrypt(auth: EncryptedRegistryAuth): RegistryCredentials {
        val parts = delegate.decrypt(auth.ciphertext).split(SEPARATOR, limit = 3)
        require(parts.size == 3 && parts[0] == auth.registryAddress) { "레지스트리 인증 정보의 주소가 다릅니다." }
        return RegistryCredentials(parts[1], parts[2])
    }

    private companion object {
        const val SEPARATOR = '\u0000'
    }
}

class RegistryCredentials(
    val username: String,
    val password: String,
)
