package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.base.ApiTokenService
import com.oconeco.spring_search_tempo.base.domain.ApiToken
import com.oconeco.spring_search_tempo.base.model.ApiTokenCreatedDTO
import com.oconeco.spring_search_tempo.base.model.ApiTokenDTO
import com.oconeco.spring_search_tempo.base.repos.ApiTokenRepository
import com.oconeco.spring_search_tempo.base.repos.SpringUserRepository
import org.slf4j.LoggerFactory
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.server.ResponseStatusException
import org.springframework.http.HttpStatus
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.util.Base64

@Service
class ApiTokenServiceImpl(
    private val apiTokenRepository: ApiTokenRepository,
    private val springUserRepository: SpringUserRepository,
    private val userDetailsService: BasicUserDetailsService,
    private val clock: Clock = Clock.systemUTC()
) : ApiTokenService {

    private val random = SecureRandom()

    @Transactional
    override fun create(ownerLabel: String, name: String, expiresAt: OffsetDateTime?): ApiTokenCreatedDTO {
        val owner = springUserRepository.findByLabelIgnoreCase(ownerLabel)
            ?: throw UsernameNotFoundException("User $ownerLabel not found")
        if (expiresAt != null && !expiresAt.isAfter(now())) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "expiresAt must be in the future")
        }
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        val secret = TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val entity = ApiToken().apply {
            springUser = owner
            this.name = name.trim()
            tokenHash = hash(secret)
            tokenPrefix = secret.take(DISPLAY_PREFIX_LEN)
            this.expiresAt = expiresAt
        }
        val saved = apiTokenRepository.save(entity)
        // never log the secret
        log.info("API token created: user={} token='{}' id={}", owner.label, saved.name, saved.id)
        return ApiTokenCreatedDTO(secret, toDto(saved))
    }

    @Transactional(readOnly = true)
    override fun listFor(ownerLabel: String): List<ApiTokenDTO> {
        val owner = springUserRepository.findByLabelIgnoreCase(ownerLabel) ?: return emptyList()
        return apiTokenRepository.findAllByUserId(owner.id!!).map(::toDto)
    }

    @Transactional(readOnly = true)
    override fun listAll(): List<ApiTokenDTO> = apiTokenRepository.findAllWithUser().map(::toDto)

    @Transactional
    override fun revoke(id: Long, actorLabel: String, actorIsAdmin: Boolean): Boolean {
        val token = apiTokenRepository.findById(id).orElse(null) ?: return false
        val ownedByActor = token.springUser?.label.equals(actorLabel, ignoreCase = true)
        if (!ownedByActor && !actorIsAdmin) return false
        if (token.revokedAt == null) {
            token.revokedAt = now()
            log.info("API token revoked: token='{}' id={} owner={} by={}",
                token.name, token.id, token.springUser?.label, actorLabel)
        }
        return true
    }

    @Transactional
    override fun authenticate(secret: String): ApiTokenService.TokenPrincipal? {
        val token = apiTokenRepository.findByTokenHash(hash(secret)) ?: return null
        val now = now()
        if (token.revokedAt != null) return null
        if (token.expiresAt?.isAfter(now) == false) return null
        // Check enabled here rather than relying on loadUserByUsername throwing: that call joins this
        // transaction, and its exception would mark it rollback-only (-> UnexpectedRollbackException/500).
        if (token.springUser?.enabled != true) return null
        // Re-load the user on every request so enable/disable and role changes apply at once.
        val details = try {
            userDetailsService.loadUserByUsername(token.springUser!!.label!!)
        } catch (e: UsernameNotFoundException) {
            return null
        }
        val last = token.lastUsedAt
        if (last == null || Duration.between(last, now) >= LAST_USED_RESOLUTION) {
            apiTokenRepository.touchLastUsed(token.id!!, now)
        }
        return ApiTokenService.TokenPrincipal(details, token.id!!, token.name!!)
    }

    private fun now(): OffsetDateTime = OffsetDateTime.now(clock)

    private fun toDto(t: ApiToken): ApiTokenDTO {
        val now = now()
        val active = t.revokedAt == null && (t.expiresAt?.isAfter(now) ?: true) &&
            t.springUser?.enabled == true
        return ApiTokenDTO(
            id = t.id!!, name = t.name!!, owner = t.springUser?.label ?: "",
            tokenPrefix = t.tokenPrefix!!, expiresAt = t.expiresAt, lastUsedAt = t.lastUsedAt,
            revokedAt = t.revokedAt, dateCreated = t.dateCreated, active = active
        )
    }

    companion object {
        private val log = LoggerFactory.getLogger(ApiTokenServiceImpl::class.java)
        const val TOKEN_PREFIX = "sst_"
        private const val DISPLAY_PREFIX_LEN = 8
        /** lastUsedAt is refreshed at most this often, to avoid a write per request. */
        private val LAST_USED_RESOLUTION: Duration = Duration.ofMinutes(1)

        /** Tokens are 256-bit random, so a plain SHA-256 is sufficient (no need for bcrypt). */
        fun hash(secret: String): String =
            MessageDigest.getInstance("SHA-256").digest(secret.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
