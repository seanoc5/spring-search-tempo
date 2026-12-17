package com.oconeco.spring_search_tempo.base.model

import com.fasterxml.jackson.annotation.JsonInclude
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.OffsetDateTime

/** Token metadata. Never contains the secret or its hash. */
data class ApiTokenDTO(
    val id: Long,
    val name: String,
    val owner: String,
    val tokenPrefix: String,
    val expiresAt: OffsetDateTime?,
    val lastUsedAt: OffsetDateTime?,
    val revokedAt: OffsetDateTime?,
    val dateCreated: OffsetDateTime?,
    val active: Boolean
)

/** Request body for creating a token. */
data class ApiTokenCreateRequest(
    @field:NotBlank @field:Size(max = 100)
    var name: String? = null,
    var expiresAt: OffsetDateTime? = null
)

/** Returned once at creation; [token] is the only time the secret is visible. */
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ApiTokenCreatedDTO(
    val token: String,
    val metadata: ApiTokenDTO
)
