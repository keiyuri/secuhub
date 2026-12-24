package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.GateTimeZone
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

/** #7/#15(Phase 5) 타임존 CRUD·목록·전체동기화 대상 조회. */
interface GateTimeZoneRepository : JpaRepository<GateTimeZone, Long> {
    fun findByUseYnTrueOrderByTimezoneIdDesc(): List<GateTimeZone>

    /** 장비에 보낸 정의를 기록한다. [previous]를 읽은 뒤 다른 곳에서 고친 행은 건드리지 않는다(0 반환). */
    @Modifying
    @Query("UPDATE GateTimeZone t SET t.timezoneHexData = :sent WHERE t.timezoneId = :id AND t.timezoneHexData = :previous")
    fun updateSentHex(@Param("id") id: Long, @Param("sent") sent: String, @Param("previous") previous: String): Int
}
