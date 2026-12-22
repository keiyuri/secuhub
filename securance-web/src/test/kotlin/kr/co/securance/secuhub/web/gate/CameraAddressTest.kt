package kr.co.securance.secuhub.web.gate

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CameraAddressTest {
    @Test
    fun `빈 주소는 NA가 되고 허용 형식만 받는다`() {
        assertEquals("NA", CameraAddressService.normalize("  "))
        assertEquals("rtsp://10.0.0.1:554/live", CameraAddressService.normalize(" rtsp://10.0.0.1:554/live "))
        for (bad in listOf("10.0.0.1", "file:///etc/passwd", "javascript:alert(1)", "rtsp://" + "a".repeat(200))) {
            assertFailsWith<IllegalArgumentException> { CameraAddressService.normalize(bad) }
        }
    }
}
