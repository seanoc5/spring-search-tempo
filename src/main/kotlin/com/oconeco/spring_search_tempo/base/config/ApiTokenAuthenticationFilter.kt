package com.oconeco.spring_search_tempo.base.config

import com.oconeco.spring_search_tempo.base.ApiTokenService
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Authenticates `Authorization: Bearer <token>` requests as the token's owner (issue #180).
 *
 * A request that presents a Bearer header is decided here: an unknown, revoked, expired
 * or disabled-user token is a 401, never a fall-through to session/basic auth. The
 * security context is set for this request only (no session is created). The token
 * itself is never logged.
 */
class ApiTokenAuthenticationFilter(private val apiTokenService: ApiTokenService) : OncePerRequestFilter() {

    override fun doFilterInternal(
        request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain
    ) {
        val secret = bearerToken(request)
        if (secret == null) {
            chain.doFilter(request, response)
            return
        }
        val principal = apiTokenService.authenticate(secret)
        if (principal == null) {
            log.warn("API token rejected: {} {}", request.method, request.requestURI)
            SecurityContextHolder.clearContext()
            response.setHeader("WWW-Authenticate", "Bearer error=\"invalid_token\"")
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED)
            return
        }
        log.info("API token request: user={} token='{}' {} {}",
            principal.user.username, principal.tokenName, request.method, request.requestURI)
        val auth = ApiTokenAuthentication(principal.user, principal.tokenId, principal.tokenName)
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = auth
        SecurityContextHolder.setContext(context)
        try {
            chain.doFilter(request, response)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    companion object {
        private val log = LoggerFactory.getLogger(ApiTokenAuthenticationFilter::class.java)

        /** The Bearer secret, or null when the request has no Bearer Authorization header. */
        fun bearerToken(request: HttpServletRequest): String? {
            val header = request.getHeader("Authorization") ?: return null
            if (!header.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) return null
            return header.substring(7).trim().ifEmpty { null }
        }
    }
}
