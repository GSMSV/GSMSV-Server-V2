package com.gsmsv.api.network.config

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.boot.context.properties.bind.BindException
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PortForwardPropertiesTest {
    @Test
    fun `제외 포트는 쉼표로 구분한 값을 받는다`() {
        val properties = bind(excludedPorts = "40001, 40002,20003")

        assertEquals(setOf(40001, 40002, 20003), properties.excludedPorts)
    }

    @Test
    fun `제외 포트가 빈 값이면 빈 목록이다`() {
        val properties = bind(excludedPorts = "")

        assertTrue(properties.excludedPorts.isEmpty())
    }

    @Test
    fun `제외 포트를 넣지 않으면 빈 목록이다`() {
        val properties = bind(excludedPorts = null)

        assertTrue(properties.excludedPorts.isEmpty())
    }

    @Test
    fun `제외 포트가 1~65535를 벗어나면 기동에 실패한다`() {
        assertThrows<BindException> { bind(excludedPorts = "0") }
        assertThrows<BindException> { bind(excludedPorts = "40001,65536") }
    }

    private fun bind(excludedPorts: String?): PortForwardProperties {
        val values =
            buildMap {
                put("gsmsv.network.port-forward.public-host", "vm.example.com")
                put("gsmsv.network.port-forward.custom-port-min", "40000")
                put("gsmsv.network.port-forward.custom-port-max", "40009")
                if (excludedPorts != null) put("gsmsv.network.port-forward.excluded-ports", excludedPorts)
            }
        return Binder(MapConfigurationPropertySource(values))
            .bind("gsmsv.network.port-forward", PortForwardProperties::class.java)
            .get()
    }
}
