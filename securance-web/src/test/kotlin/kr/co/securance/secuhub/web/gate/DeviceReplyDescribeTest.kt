package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.domain.repository.DataReceiveAckRepository
import kr.co.securance.secuhub.protocol.DeviceConfigCodec
import org.mockito.Mockito.mock
import kotlin.test.Test
import kotlin.test.assertEquals

class DeviceReplyDescribeTest {
    private val service = DeviceReplyService(mock(DataReceiveAckRepository::class.java))

    /** 실장비 기능 조회 응답은 이름을 지정하지 않은 레인의 이름 32바이트를 `FF`로 채워 보낸다. */
    @Test
    fun `지정하지 않은 게이트 이름은 빈 값으로 보여 준다`() {
        val record = ByteArray(DeviceConfigCodec.Block.FUNCTION.recordLength) { 0xFF.toByte() }
        record[0] = 1

        val values = service.describe(DeviceConfigCodec.Block.FUNCTION, record)

        assertEquals("", values.first().value)
    }
}
