package kr.co.securance.secuhub.domain.entity

import kotlin.test.Test
import kotlin.test.assertEquals

/** 송신 행의 상태 판별 검증. */
class DataSendStateTest {

    @Test
    fun `운영자가 취소한 미전송 행만 취소로 본다`() {
        fun cancelled(sndYn: String, chkYn: String, modUser: String?) =
            DataSend(sndDate = "20261224", dtlIp = "192.168.0.10", dtlLaneNo = 1, sndYn = sndYn, chkYn = chkYn).also { it.modUser = modUser }.isCancelled

        assertEquals(true, cancelled("N", "X", "SEND_CANCEL"))
        assertEquals(false, cancelled("N", "X", "AUTO_BLOCK"))
        assertEquals(false, cancelled("N", "X", null))
        assertEquals(false, cancelled("N", "N", "SEND_CANCEL"))
        assertEquals(false, cancelled("Y", "X", "SEND_CANCEL"))
    }
}
