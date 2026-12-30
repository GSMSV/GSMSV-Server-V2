package com.gsmsv.api.app.domain

import com.fasterxml.jackson.annotation.JsonIgnore

sealed interface AppServiceSource {
    data class Github(
        val connectionId: String,
        val repo: String,
        val rootDir: String? = null,
        val watchPaths: List<String> = emptyList(),
    ) : AppServiceSource {
        init {
            require(connectionId.isNotBlank() && repo.isNotBlank()) { "GitHub 연결과 저장소가 필요합니다." }
        }
    }

    class Image(
        val image: String,
        @get:JsonIgnore
        val registryAuth: EncryptedRegistryAuth? = null,
    ) : AppServiceSource {
        val hasRegistryAuth: Boolean
            get() = registryAuth != null

        init {
            require(image.isNotBlank()) { "이미지 이름이 필요합니다." }
            require(registryAuth == null || image.startsWith("${registryAuth.registryAddress}/")) {
                "레지스트리 인증 정보의 주소가 이미지 주소와 다릅니다."
            }
        }
    }

    data object Archive : AppServiceSource
}

/** 암호문과 해당 레지스트리 주소만 보관한다. 평문은 엔티티에 전달하지 않는다. */
class EncryptedRegistryAuth internal constructor(
    val registryAddress: String,
    val ciphertext: String,
)
