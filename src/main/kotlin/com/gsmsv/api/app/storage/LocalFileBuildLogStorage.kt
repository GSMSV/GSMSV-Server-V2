package com.gsmsv.api.app.storage

import com.gsmsv.api.global.grn.IdParser
import com.gsmsv.api.global.grn.SubResourceType
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.util.unit.DataSize
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** 로컬 디스크에 `{배포 id}.log`로 저장한다. 파일 이름은 형식을 검사한 배포 id로만 만든다 */
class LocalFileBuildLogStorage(
    directory: Path,
    private val maxSize: DataSize,
) : BuildLogStorage {
    private val root: Path = directory.toAbsolutePath().normalize().also { Files.createDirectories(it) }

    override fun write(
        deploymentId: String,
        input: InputStream,
    ): Long {
        val target = resolve(deploymentId)
        // 쓰다 실패한 파일이 완성된 로그처럼 보이지 않도록 임시 파일에 다 쓴 뒤 옮긴다
        val temp = Files.createTempFile(root, "build-log-", ".part")
        try {
            Files.newOutputStream(temp).use { output ->
                input.copyTo(output, maxSize.toBytes())
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return Files.size(target)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun find(deploymentId: String): Resource? {
        val path = resolve(deploymentId)
        return if (Files.isRegularFile(path)) FileSystemResource(path) else null
    }

    override fun delete(deploymentId: String) {
        Files.deleteIfExists(resolve(deploymentId))
    }

    private fun resolve(deploymentId: String): Path {
        IdParser.parseSubResourceId(deploymentId, SubResourceType.DEPLOYMENT)
        return root.resolve("$deploymentId.log")
    }

    private fun InputStream.copyTo(
        output: java.io.OutputStream,
        limit: Long,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = limit
        while (remaining > 0) {
            val read = read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) return
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private companion object {
        const val BUFFER_SIZE = 8192
    }
}
