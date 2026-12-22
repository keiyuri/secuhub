package kr.co.securance.secuhub.domain.config

import kr.co.securance.secuhub.domain.entity.AppSetting
import kr.co.securance.secuhub.domain.repository.AppSettingRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 보존 정리(자동 영구 삭제)를 실행할지에 대한 관리자의 선택.
 *
 * 삭제는 되돌릴 수 없고 DB를 다른 클라이언트와 함께 쓰므로, 명시적으로 켠 경우에만 실행한다.
 */
@Component
class RetentionSwitch(private val repository: AppSettingRepository) {

    private val logger = LoggerFactory.getLogger(RetentionSwitch::class.java)

    /** 저장된 선택. 아직 아무도 선택하지 않았으면 null이며, 읽기에 실패하면 예외를 그대로 던진다. */
    fun current(): AppSetting? = repository.findById(KEY).orElse(null)

    /** 읽지 못하면(테이블 미생성, DB 장애 등) 지우지 않는 쪽을 택한다. */
    fun isEnabled(): Boolean = try {
        current()?.value == ENABLED
    } catch (ex: Exception) {
        logger.warn("[Retention] 정리 실행 설정을 읽지 못해 삭제하지 않습니다: {}", ex.message)
        false
    }

    fun change(enabled: Boolean, userId: String) {
        repository.save(AppSetting(KEY, if (enabled) ENABLED else DISABLED, userId))
        logger.warn("[Retention] 사용자 {}가 보존 정리 자동 삭제를 {}", userId, if (enabled) "켰습니다." else "껐습니다.")
    }

    private companion object {
        const val KEY = "retention.enabled"
        const val ENABLED = "Y"
        const val DISABLED = "N"
    }
}
