package com.oconeco.spring_search_tempo.base.rest

import com.oconeco.spring_search_tempo.base.ApiTokenService
import com.oconeco.spring_search_tempo.base.config.ApiTokenAuthentication
import com.oconeco.spring_search_tempo.base.model.ApiTokenCreateRequest
import com.oconeco.spring_search_tempo.base.model.ApiTokenCreatedDTO
import com.oconeco.spring_search_tempo.base.model.ApiTokenDTO
import com.oconeco.spring_search_tempo.base.util.UserRoles
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

/**
 * Personal access token management (issue #180).
 * `GET /api/tokens/all` is ADMIN-only (see BasicSecurityConfig).
 */
@RestController
@RequestMapping("/api/tokens", produces = ["application/json"])
class ApiTokenResource(private val apiTokenService: ApiTokenService) {

    @GetMapping
    fun mine(auth: Authentication): List<ApiTokenDTO> = apiTokenService.listFor(auth.name)

    @GetMapping("/all")
    fun all(): List<ApiTokenDTO> = apiTokenService.listAll()

    /** The secret is in the response body exactly once. A token cannot mint further tokens. */
    @PostMapping
    fun create(@RequestBody @Valid request: ApiTokenCreateRequest, auth: Authentication):
            ResponseEntity<ApiTokenCreatedDTO> {
        if (auth is ApiTokenAuthentication) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "Tokens cannot create tokens; sign in as the user")
        }
        val created = apiTokenService.create(auth.name, request.name!!, request.expiresAt)
        return ResponseEntity.status(HttpStatus.CREATED).body(created)
    }

    @DeleteMapping("/{id}")
    fun revoke(@PathVariable id: Long, auth: Authentication): ResponseEntity<Void> {
        val isAdmin = auth.authorities.any { it.authority == UserRoles.ADMIN }
        if (!apiTokenService.revoke(id, auth.name, isAdmin)) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND)
        }
        return ResponseEntity.noContent().build()
    }
}
