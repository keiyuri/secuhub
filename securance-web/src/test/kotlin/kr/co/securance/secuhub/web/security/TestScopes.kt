package kr.co.securance.secuhub.web.security

import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/** 테스트용 권한 범위 제공자. 기본은 제한 없음. */
fun scopeProviderOf(scope: AccessScope = AccessScope.UNRESTRICTED): AccessScopeProvider =
    mock(AccessScopeProvider::class.java).also {
        `when`(it.current()).thenReturn(scope)
        if (!scope.restricted) `when`(it.allowedLanes()).thenReturn(null)
    }
