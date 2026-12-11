package com.gsmsv.api.network.dto

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpOrCidrFormatTest {
    @ParameterizedTest
    @ValueSource(
        strings = [
            "203.0.113.5",
            "0.0.0.0/0",
            "203.0.113.0/24",
            "203.0.113.5/32",
            "2001:db8::1",
            "2001:db8::/32",
            "::/0",
            "::1/128",
            "::ffff:203.0.113.5",
            "::ffff:203.0.113.0/120",
        ],
    )
    fun `IP 주소와 CIDR을 받는다`(value: String) {
        assertTrue(IpOrCidrFormat.isValid(value))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "example.com",
            "localhost",
            "256.0.0.1",
            "203.0.113",
            "203.0.113.05",
            "203.0.113.0/33",
            "203.0.113.0/",
            "203.0.113.0/024",
            "203.0.113.0/-1",
            "203.0.113.0/24/1",
            " 203.0.113.5",
            "2001:db8::/129",
            "2001:db8::g",
            "[2001:db8::1]",
            "fe80::1%eth0",
            ".:",
            ".:1",
            "1.2.3.4.5",
        ],
    )
    fun `IP 주소나 CIDR이 아니면 거절한다`(value: String) {
        assertFalse(IpOrCidrFormat.isValid(value))
    }

    @Test
    fun `DB 칸 길이보다 길면 거절한다`() {
        assertFalse(IpOrCidrFormat.isValid("0:0:0:0:0:ffff:255.255.255.255/128" + "0".repeat(20)))
    }
}
