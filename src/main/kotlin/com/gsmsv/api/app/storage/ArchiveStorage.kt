package com.gsmsv.api.app.storage

import java.io.InputStream

/** 배포할 압축 파일 저장소. 파일 내용은 열지 않고 그대로 저장한다. 푸는 것은 빌드 쪽 일이다 */
interface ArchiveStorage {
    /** [input]을 [key] 이름으로 저장하고 쓴 바이트 수를 돌려준다 */
    fun write(
        key: String,
        input: InputStream,
    ): Long

    fun delete(key: String)
}
