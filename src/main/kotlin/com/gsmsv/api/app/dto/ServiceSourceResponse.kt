package com.gsmsv.api.app.dto

import com.gsmsv.api.app.domain.AppServiceSource

/** 서비스 상세·목록 응답의 `source`. 비공개 레지스트리 로그인 정보 값은 담지 않는다 (계약 `ImageSourceView`). */
sealed interface ServiceSourceResponse {
    val type: String

    data class Github(
        val connectionId: String,
        val repo: String,
        val rootDir: String?,
        val watchPaths: List<String>,
    ) : ServiceSourceResponse {
        override val type: String = "github"
    }

    data class Image(
        val image: String,
        val hasRegistryAuth: Boolean,
    ) : ServiceSourceResponse {
        override val type: String = "image"
    }

    data object Archive : ServiceSourceResponse {
        override val type: String = "archive"
    }

    companion object {
        fun of(source: AppServiceSource): ServiceSourceResponse =
            when (source) {
                is AppServiceSource.Github -> Github(source.connectionId, source.repo, source.rootDir, source.watchPaths)
                is AppServiceSource.Image -> Image(source.image, source.hasRegistryAuth)
                AppServiceSource.Archive -> Archive
            }
    }
}
