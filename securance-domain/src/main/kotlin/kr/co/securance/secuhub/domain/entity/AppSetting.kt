package kr.co.securance.secuhub.domain.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.LocalDateTime

/** `tb_app_setting` — 운영 중에 관리자가 화면에서 바꾸는 설정. 재기동과 다중 인스턴스에 걸쳐 유지돼야 해 DB에 둔다. */
@Entity
@Table(name = "tb_app_setting")
class AppSetting(
    @Id
    @Column(name = "setting_key", nullable = false, length = 100)
    val key: String,

    @Column(name = "setting_value", nullable = false, length = 255)
    var value: String,

    @Column(name = "mod_user", nullable = false, length = 50)
    var modUser: String,

    @Column(name = "mod_date", nullable = false)
    var modDate: LocalDateTime = LocalDateTime.now(),
)
