package com.gsmsv.api.user.service

import com.gsmsv.api.user.config.ProfileImageProperties
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProfileImageStorageTest {
    @Test
    fun `허용된 PNG는 정규화해서 저장한다`() {
        val directory = Files.createTempDirectory("profile-image-test")
        val storage = LocalProfileImageStorage(ProfileImageProperties(storageDir = directory))

        val fileName = storage.save(imageBytes(2, 2))

        assertTrue(Files.exists(directory.resolve(fileName)))
        assertTrue(ImageIO.read(directory.resolve(fileName).toFile()).width == 256)
    }

    @Test
    fun `허용되지 않은 형식은 저장하지 않는다`() {
        val directory = Files.createTempDirectory("profile-image-test")
        val storage = LocalProfileImageStorage(ProfileImageProperties(storageDir = directory))

        assertFailsWith<IllegalArgumentException> { storage.save("not-an-image".toByteArray()) }
    }

    @Test
    fun `원본 픽셀 수가 제한을 넘으면 디코딩하지 않는다`() {
        val directory = Files.createTempDirectory("profile-image-test")
        val storage =
            LocalProfileImageStorage(
                ProfileImageProperties(storageDir = directory, maxSourcePixels = 1),
            )

        assertFailsWith<IllegalArgumentException> { storage.save(imageBytes(2, 2)) }
    }

    @Test
    fun `WebP는 디코딩하지 않고 거절한다`() {
        val directory = Files.createTempDirectory("profile-image-test")
        val storage = LocalProfileImageStorage(ProfileImageProperties(storageDir = directory))
        // RIFF....WEBP 시그니처만 맞춘 파일. 디코더에 넘어가기 전에 거절돼야 한다
        val webpBytes = "RIFF".toByteArray() + ByteArray(4) + "WEBPVP8L".toByteArray() + ByteArray(32)

        assertFailsWith<IllegalArgumentException> { storage.save(webpBytes) }
        assertTrue(Files.list(directory).use { it.count() } == 0L)
    }

    @Test
    fun `JPEG는 정규화해서 저장한다`() {
        val directory = Files.createTempDirectory("profile-image-test")
        val storage = LocalProfileImageStorage(ProfileImageProperties(storageDir = directory))

        val fileName = storage.save(imageBytes(2, 2, "jpeg"))

        assertTrue(ImageIO.read(directory.resolve(fileName).toFile()).width == 256)
    }

    private fun imageBytes(
        width: Int,
        height: Int,
        format: String = "png",
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        return java.io.ByteArrayOutputStream().use { output ->
            check(ImageIO.write(image, format, output))
            output.toByteArray()
        }
    }
}
