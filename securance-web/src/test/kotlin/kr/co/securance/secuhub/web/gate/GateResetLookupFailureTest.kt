package kr.co.securance.secuhub.web.gate

import kr.co.securance.secuhub.TestJpaApplication
import kr.co.securance.secuhub.domain.entity.GateDetail
import kr.co.securance.secuhub.domain.entity.GateGroup
import kr.co.securance.secuhub.domain.entity.GateLocation
import kr.co.securance.secuhub.domain.repository.DataSendRepository
import kr.co.securance.secuhub.domain.repository.GateDetailRepository
import kr.co.securance.secuhub.domain.repository.OprStatusRepository
import kr.co.securance.secuhub.server.config.ServerModeConfig
import kr.co.securance.secuhub.server.connection.GateConnectionRegistryImpl
import kr.co.securance.secuhub.server.control.GateLastModeLookup
import kr.co.securance.secuhub.web.security.scopeProviderOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.test.context.ContextConfiguration
import org.springframework.test.context.TestPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 마지막 모드 조회가 실패해도 리셋 명령은 커밋돼야 한다. 조회가 리셋과 같은 트랜잭션에서 실패하면 예외를
 * 잡아도 rollback-only가 되어 커밋에서 실패하는데, 모킹만으로는 드러나지 않아 실제 트랜잭션으로 확인한다.
 */
@DataJpaTest
@ContextConfiguration(classes = [TestJpaApplication::class])
@TestPropertySource(properties = ["spring.jpa.hibernate.ddl-auto=none"])
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GateResetLookupFailureTest {

    @Autowired
    private lateinit var dataSendRepository: DataSendRepository

    @Autowired
    private lateinit var oprStatusRepository: OprStatusRepository

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Test
    fun `마지막 모드 조회가 실패해도 리셋 명령은 등록된다`() {
        // 이 모듈의 시험 스키마에는 tb_opr_status가 없어 조회가 실제로 실패한다.
        assertThrows<Exception> {
            oprStatusRepository.findFirstByIdDtlIpAndIdDtlLaneNoAndUseYnOrderByIdOprDateDescIdOprSeqDesc(IP, 3, "Y")
        }
        val location = GateLocation(locId = 7L, locName = "본관")
        val detail = GateDetail(
            dtlId = 42L,
            location = location,
            group = GateGroup(grpId = 5L, location = location, grpName = "1층"),
            dtlIp = IP,
            dtlLaneNo = 3,
            dtlType = 2,
        )
        val detailRepository = mock(GateDetailRepository::class.java)
        `when`(detailRepository.findById(42L)).thenReturn(Optional.of(detail))
        val lookup = GateLastModeLookup(mock(GateConnectionRegistryImpl::class.java), oprStatusRepository, ServerModeConfig())
        val service = GateControlService(detailRepository, dataSendRepository, scopeProviderOf(), lookup)

        try {
            assertTrue(TransactionTemplate(transactionManager).execute { service.sendReset(42L, "admin") } == true)

            val saved = dataSendRepository.findAll().single { it.dtlIp == IP }
            assertEquals("AC", saved.sndTypeCd)
            assertEquals(listOf<Any?>(2, 42L, 7L, 5L), listOf(saved.dtlType, saved.dtlId, saved.locId, saved.grpId))
        } finally {
            // 트랜잭션을 실제로 커밋하므로 같은 컨텍스트를 쓰는 다른 시험에 행을 남기지 않는다.
            dataSendRepository.deleteAll(dataSendRepository.findAll().filter { it.dtlIp == IP })
        }
    }

    private companion object {
        const val IP = "192.168.0.142"
    }
}
