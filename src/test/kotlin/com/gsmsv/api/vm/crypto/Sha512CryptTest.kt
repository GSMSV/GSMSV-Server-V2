package com.gsmsv.api.vm.crypto

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class Sha512CryptTest {
    // Ulrich Drepper, "Unix crypt using SHA-256 and SHA-512"의 SHA-512 테스트 벡터
    @Test
    fun `기본 반복 횟수는 명세의 테스트 벡터와 같다`() {
        assertEquals(
            "\$6\$saltstring\$svn8UoSVapNtMuq1ukKS4tPQd8iKwSMHWjl/O817G3uBnIFNjnQJuesI68u4OTLiBFdcbYEdFCoEOfaS35inz1",
            Sha512Crypt.hash("Hello world!", "saltstring"),
        )
    }

    @Test
    fun `반복 횟수를 바꾸면 rounds를 남기고 솔트는 16자까지만 쓴다`() {
        assertEquals(
            "\$6\$rounds=10000\$saltstringsaltst\$OW1/O6BYHV6BcXZu8QVeXbDWra3Oeqh0sbHbbMCVNSnCM/UrjmM0Dp8vOuZeHBy/YTBmSK6H9qs/y3RnOaw5v.",
            Sha512Crypt.hash("Hello world!", "saltstringsaltstring", rounds = 10000),
        )
    }

    @Test
    fun `반복 횟수를 명시하면 기본값과 같아도 rounds를 남긴다`() {
        assertEquals(
            "\$6\$rounds=5000\$toolongsaltstrin\$lQ8jolhgVRVhY4b5pZKaysCLi0QBxGoNeKQzQ3glMhwllF7oGDZxUhx1yxdYcz/e1JSbq3y6JMxxl8audkUEm0",
            Sha512Crypt.hash("This is just a test", "toolongsaltstring", rounds = 5000),
        )
    }

    @Test
    fun `범위보다 작은 반복 횟수는 명세대로 1000으로 맞추고 결과에도 맞춘 값을 남긴다`() {
        assertEquals(
            "\$6\$rounds=1000\$roundstoolow\$kUMsbe306n21p9R.FRkW3IGn.S9NPN0x50YhH1xhLsPuWGsUSklZt58jaTfF4ZEQpyUNGc0dqbpBYYBaHHrsX.",
            Sha512Crypt.hash("the minimum number is still observed", "roundstoolow", rounds = 10),
        )
    }

    @Test
    fun `솔트를 주지 않으면 무작위 16자 솔트로 Infra가 받는 모양을 만든다`() {
        val first = Sha512Crypt.hash("example-password-1")
        val second = Sha512Crypt.hash("example-password-1")

        // Contracts-V2 openapi/internal.yaml VmCloudInit.password_hash의 pattern
        val contract = Regex("""^\$6\$(rounds=[0-9]+\$)?[./0-9A-Za-z]{1,16}\$[./0-9A-Za-z]{86}$""")
        assertTrue(contract.matches(first))
        assertNotEquals(first, second)
    }
}
