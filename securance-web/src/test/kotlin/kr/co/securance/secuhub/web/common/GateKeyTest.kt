package kr.co.securance.secuhub.web.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class GateKeyTest {

    @Test
    fun `같은 장비는 같은 키를 받고 키로 원래 IP를 찾는다`() {
        val key = GateKey.of("192.168.0.120")
        assertEquals(key, GateKey.of(" 192.168.0.120 "))
        assertNotEquals(key, GateKey.of("192.168.0.121"))
        assertEquals("192.168.0.120", GateKey.ipOf(key))
        assertFalse("192.168" in key)
    }

    @Test
    fun `발급하지 않은 키와 IP 자체는 받지 않는다`() {
        GateKey.of("192.168.0.120")
        assertNull(GateKey.ipOf("192.168.0.120"))
        assertNull(GateKey.ipOf("unknown"))
    }
}
