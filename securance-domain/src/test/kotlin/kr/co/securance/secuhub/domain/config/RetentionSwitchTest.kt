package kr.co.securance.secuhub.domain.config

import kr.co.securance.secuhub.domain.repository.AppSettingRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.test.context.TestPropertySource

@DataJpaTest
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
class RetentionSwitchTest {

    @Autowired
    private lateinit var repository: AppSettingRepository

    private val retentionSwitch by lazy { RetentionSwitch(repository) }

    @Test
    fun `아무도 선택하지 않았으면 꺼져 있다`() {
        assertFalse(retentionSwitch.isEnabled())
        assertNull(retentionSwitch.current())
    }

    @Test
    fun `켜고 끈 선택과 변경한 사용자를 남긴다`() {
        retentionSwitch.change(true, "admin1")
        assertTrue(retentionSwitch.isEnabled())

        retentionSwitch.change(false, "admin2")

        assertFalse(retentionSwitch.isEnabled())
        assertEquals("admin2", retentionSwitch.current()?.modUser)
        assertEquals(1, repository.count())
    }

    @Test
    fun `설정을 읽지 못하면 삭제하지 않도록 꺼짐으로 본다`() {
        val broken = mock(AppSettingRepository::class.java)
        `when`(broken.findById(anyString())).thenThrow(IllegalStateException("테이블 없음"))

        assertFalse(RetentionSwitch(broken).isEnabled())
    }
}
