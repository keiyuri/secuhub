package kr.co.securance.secuhub.web.common

import kotlin.test.Test
import kotlin.test.assertEquals

/** 템플릿이 쓰는 표시용 헬퍼. 규칙 자체는 `IpMaskingUtilTest`가 검증한다. */
class IpDisplayUtilTest {

    private val util = IpDisplayUtil()

    @Test
    fun `앞 두 옥텟을 가리고 장비 식별용 뒤 옥텟은 남긴다`() {
        assertEquals("*.*.0.120", util.mask("192.168.0.120"))
        assertEquals("", util.mask(null))
        assertEquals("*", util.mask("not-an-ip"))
    }
}
