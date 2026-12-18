package com.oconeco.spring_search_tempo.base.config

import com.oconeco.spring_search_tempo.base.ApiTokenService
import com.oconeco.spring_search_tempo.base.model.BasicUserDetails
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

class ApiTokenAuthenticationFilterTest {

    private val service = mock(ApiTokenService::class.java)
    private val filter = ApiTokenAuthenticationFilter(service)

    @AfterEach
    fun clear() = SecurityContextHolder.clearContext()

    private fun request(auth: String?) = MockHttpServletRequest("GET", "/system").also {
        if (auth != null) it.addHeader("Authorization", auth)
    }

    @Test
    fun `no bearer header passes through untouched`() {
        val chain = MockFilterChain()
        val response = MockHttpServletResponse()

        filter.doFilter(request("Basic abc"), response, chain)

        assertEquals(200, response.status)
        assertTrue(chain.request != null)
    }

    @Test
    fun `invalid bearer token is 401 and never reaches the chain`() {
        `when`(service.authenticate("bad")).thenReturn(null)
        val chain = MockFilterChain()
        val response = MockHttpServletResponse()

        filter.doFilter(request("Bearer bad"), response, chain)

        assertEquals(401, response.status)
        assertEquals("Bearer error=\"invalid_token\"", response.getHeader("WWW-Authenticate"))
        assertNull(chain.request)
    }

    @Test
    fun `valid bearer token authenticates the request as the owner`() {
        val user = BasicUserDetails(1, "alice", "x", listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
        `when`(service.authenticate("good")).thenReturn(ApiTokenService.TokenPrincipal(user, 5, "ci"))
        var seen: Any? = null
        val chain = jakarta.servlet.FilterChain { _, _ ->
            seen = SecurityContextHolder.getContext().authentication
        }

        filter.doFilter(request("bearer good"), MockHttpServletResponse(), chain)

        assertTrue(seen is ApiTokenAuthentication)
        assertEquals("alice", (seen as ApiTokenAuthentication).name)
        assertNull(SecurityContextHolder.getContext().authentication, "context cleared after the request")
    }
}
