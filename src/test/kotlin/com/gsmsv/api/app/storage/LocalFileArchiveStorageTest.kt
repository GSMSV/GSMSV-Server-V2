package com.gsmsv.api.app.storage

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class LocalFileArchiveStorageTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `받은 내용을 그대로 저장하고 크기를 돌려준다`() {
        val storage = LocalFileArchiveStorage(directory)
        val bytes = byteArrayOf(1, 2, 3, 4)

        val written = storage.write("deployment-8q4n6c3v.zip", bytes.inputStream())

        assertEquals(4, written)
        assertArrayEquals(bytes, Files.readAllBytes(directory.resolve("deployment-8q4n6c3v.zip")))
        Files.list(directory).use { files -> assertEquals(1, files.count()) }
    }

    @Test
    fun `지우면 파일이 없어진다`() {
        val storage = LocalFileArchiveStorage(directory)
        storage.write("deployment-8q4n6c3v.zip", byteArrayOf(1).inputStream())

        storage.delete("deployment-8q4n6c3v.zip")

        assertFalse(Files.exists(directory.resolve("deployment-8q4n6c3v.zip")))
    }

    @Test
    fun `저장소 밖을 가리키는 키는 거절한다`() {
        val storage = LocalFileArchiveStorage(directory)

        for (key in listOf("../escape.zip", "sub/inner.zip")) {
            assertThrows<IllegalArgumentException> { storage.write(key, byteArrayOf(1).inputStream()) }
        }
    }
}
