package kr.co.securance.secuhub.domain.repository

import kr.co.securance.secuhub.domain.entity.AppSetting
import org.springframework.data.jpa.repository.JpaRepository

interface AppSettingRepository : JpaRepository<AppSetting, String>
