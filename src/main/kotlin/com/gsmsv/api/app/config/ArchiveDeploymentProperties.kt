package com.gsmsv.api.app.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.nio.file.Path

/**
 * 8.11 압축 파일 배포 설정. [directory]는 올린 파일을 빌드 전까지 두는 곳이다.
 *
 * [maxFileSize]를 바꾸면 `spring.servlet.multipart`의 한도도 함께 맞춘다. 그 한도가 더 작으면 이 값까지 받지 못한다
 */
@ConfigurationProperties("gsmsv.app.deployment.archive")
data class ArchiveDeploymentProperties(
    val directory: Path = Path.of("./data/app-archives"),
    val maxFileSize: DataSize = DataSize.ofMegabytes(100),
)
