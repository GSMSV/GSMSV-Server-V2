package com.gsmsv.api.app.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.nio.file.Path

/** 8.23 빌드 로그 설정. [maxSize]를 넘는 로그는 뒷부분을 버리고 저장한다 */
@ConfigurationProperties("gsmsv.app.deployment.build-log")
data class BuildLogProperties(
    val directory: Path = Path.of("./data/app-build-logs"),
    val maxSize: DataSize = DataSize.ofMegabytes(10),
)
