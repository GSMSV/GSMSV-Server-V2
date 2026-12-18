package com.gsmsv.api.global.json

import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PatchableTest {
    private val mapper = JsonMapper.builder().findAndAddModules().build()

    data class Sample(
        val name: Patchable<String> = Patchable.absent(),
    )

    @Test
    fun `키가 없으면 absent다`() {
        val sample = mapper.readValue("{}", Sample::class.java)

        assertFalse(sample.name.isPresent)
    }

    @Test
    fun `키가 null이면 present이고 값은 null이다`() {
        val sample = mapper.readValue("""{"name":null}""", Sample::class.java)

        assertTrue(sample.name.isPresent)
        assertEquals(null, sample.name.value)
    }

    @Test
    fun `값이 있으면 present이고 그 값이다`() {
        val sample = mapper.readValue("""{"name":"backend"}""", Sample::class.java)

        assertTrue(sample.name.isPresent)
        assertEquals("backend", sample.name.value)
    }

    @Test
    fun `보내지 않은 값을 읽으면 예외를 던진다`() {
        val sample = mapper.readValue("{}", Sample::class.java)

        kotlin.test.assertFailsWith<IllegalStateException> { sample.name.value }
    }
}
