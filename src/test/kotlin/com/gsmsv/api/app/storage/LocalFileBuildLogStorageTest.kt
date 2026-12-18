package com.gsmsv.api.app.storage

import com.gsmsv.api.global.exception.BusinessException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.springframework.util.unit.DataSize
import java.nio.file.Path
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalFileBuildLogStorageTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `저장한 로그를 그대로 읽는다`() {
        val storage = LocalFileBuildLogStorage(directory, DataSize.ofKilobytes(1))

        storage.write(ID, "Step 1/2 : FROM base\n".byteInputStream())

        assertEquals(
            "Step 1/2 : FROM base\n",
            storage
                .find(ID)!!
                .inputStream
                .readAllBytes()
                .decodeToString(),
        )
    }

    @Test
    fun `상한을 넘는 뒷부분은 버린다`() {
        val storage = LocalFileBuildLogStorage(directory, DataSize.ofBytes(4))

        val written = storage.write(ID, "abcdefgh".byteInputStream())

        assertEquals(4, written)
        assertContentEquals("abcd".toByteArray(), storage.find(ID)!!.inputStream.readAllBytes())
    }

    @Test
    fun `로그가 없으면 null이고 지운 뒤에도 null이다`() {
        val storage = LocalFileBuildLogStorage(directory, DataSize.ofKilobytes(1))
        assertNull(storage.find(ID))

        storage.write(ID, "log".byteInputStream())
        storage.delete(ID)

        assertNull(storage.find(ID))
    }

    @Test
    fun `배포 id 형식이 아니면 파일 경로로 쓰지 않는다`() {
        val storage = LocalFileBuildLogStorage(directory, DataSize.ofKilobytes(1))

        assertThrows<BusinessException> { storage.find("../deployment-8q4n6c3v") }
        assertThrows<BusinessException> { storage.delete("service-6b1n5m9k") }
    }

    private companion object {
        const val ID = "deployment-8q4n6c3v"
    }
}
