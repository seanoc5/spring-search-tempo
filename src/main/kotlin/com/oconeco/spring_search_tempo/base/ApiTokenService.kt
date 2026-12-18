package com.oconeco.spring_search_tempo.base

import com.oconeco.spring_search_tempo.base.model.ApiTokenCreatedDTO
import com.oconeco.spring_search_tempo.base.model.ApiTokenDTO
import com.oconeco.spring_search_tempo.base.model.BasicUserDetails
import java.time.OffsetDateTime

/** Personal access tokens (issue #180): create, list, revoke and authenticate. */
interface ApiTokenService {

    /** Creates a token for the user with [ownerLabel]; the secret is only in the result. */
    fun create(ownerLabel: String, name: String, expiresAt: OffsetDateTime?): ApiTokenCreatedDTO

    fun listFor(ownerLabel: String): List<ApiTokenDTO>

    fun listAll(): List<ApiTokenDTO>

    /**
     * Revokes a token. Owners may revoke their own; [actorIsAdmin] allows any.
     * Returns false when the token does not exist or is not the actor's to revoke
     * (the caller should answer 404 either way, to avoid leaking ids).
     */
    fun revoke(id: Long, actorLabel: String, actorIsAdmin: Boolean): Boolean

    /**
     * Resolves a presented secret to the owning user with their *current* roles, or
     * null when the token is unknown, revoked, expired, or its user is gone/disabled.
     */
    fun authenticate(secret: String): TokenPrincipal?

    class TokenPrincipal(val user: BasicUserDetails, val tokenId: Long, val tokenName: String)
}
