package com.gsmsv.api.app.storage

import org.springframework.core.io.Resource
import java.io.InputStream

/**
 * 배포 기록의 빌드 로그 저장소. 로그는 DB가 아니라 파일로 둔다.
 *
 * 비밀 변수 값은 빌드 러너가 가린 뒤 보낸다. 저장소는 받은 내용을 고치지 않는다 (Contracts-V2 `openapi/app-deployment.yaml`)
 */
interface BuildLogStorage {
    /** [input]을 [deploymentId]의 로그로 저장한다. 상한을 넘는 뒷부분은 버리고, 저장한 바이트 수를 돌려준다 */
    fun write(
        deploymentId: String,
        input: InputStream,
    ): Long

    /** 로그가 아직 없으면 null이다 */
    fun find(deploymentId: String): Resource?

    fun delete(deploymentId: String)
}
