package com.gsmsv.api.app.storage

import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** 로컬 디스크에 저장한다. [key]는 우리가 만든 id 기반 이름만 받고, 디렉터리 밖을 가리키면 거절한다 */
class LocalFileArchiveStorage(
    directory: Path,
) : ArchiveStorage {
    private val root: Path = directory.toAbsolutePath().normalize().also { Files.createDirectories(it) }

    override fun write(
        key: String,
        input: InputStream,
    ): Long {
        val target = resolve(key)
        // 쓰다 실패한 파일이 완성된 파일처럼 남지 않도록 임시 파일에 다 쓴 뒤 옮긴다
        val temp = Files.createTempFile(root, "archive-", ".part")
        try {
            Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING)
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return Files.size(target)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun delete(key: String) {
        Files.deleteIfExists(resolve(key))
    }

    private fun resolve(key: String): Path {
        val path = root.resolve(key).normalize()
        require(path.parent == root) { "저장소 밖을 가리키는 키입니다." }
        return path
    }
}
