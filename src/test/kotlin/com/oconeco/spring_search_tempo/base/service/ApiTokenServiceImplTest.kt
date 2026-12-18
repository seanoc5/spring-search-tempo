package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.base.domain.ApiToken
import com.oconeco.spring_search_tempo.base.domain.SpringUser
import com.oconeco.spring_search_tempo.base.model.BasicUserDetails
import com.oconeco.spring_search_tempo.base.repos.ApiTokenRepository
import com.oconeco.spring_search_tempo.base.repos.SpringUserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.web.server.ResponseStatusException
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Fast-tier tests for personal access token lifecycle rules (issue #180). */
class ApiTokenServiceImplTest {

    /** Mutable clock so expiry can be crossed without sleeping. */
    private class TestClock(var now: Instant) : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant(): Instant = now
    }

    private val store = mutableMapOf<Long, ApiToken>()
    private var nextId = 1L
    private val repo = mock(ApiTokenRepository::class.java)
    private val users = mock(SpringUserRepository::class.java)
    private val details = mock(BasicUserDetailsService::class.java)
    private val clock = TestClock(Instant.parse("2026-12-16T12:00:00Z"))
    private lateinit var service: ApiTokenServiceImpl

    private val alice = SpringUser().apply { id = 7; label = "alice"; enabled = true }

    private fun userDetails(role: String) = BasicUserDetails(
        7, "alice", "x", listOf(SimpleGrantedAuthority("LOGIN"), SimpleGrantedAuthority(role))
    )

    @BeforeEach
    fun setUp() {
        `when`(users.findByLabelIgnoreCase("alice")).thenReturn(alice)
        `when`(details.loadUserByUsername("alice")).thenReturn(userDetails("ROLE_ADMIN"))
        doAnswer { inv ->
            val t = inv.getArgument<ApiToken>(0)
            if (t.id == null) t.id = nextId++
            t.dateCreated = OffsetDateTime.now(clock)
            store[t.id!!] = t
            t
        }.`when`(repo).save(any(ApiToken::class.java))
        doAnswer { inv -> store.values.firstOrNull { it.tokenHash == inv.getArgument<String>(0) } }
            .`when`(repo).findByTokenHash(anyString())
        doAnswer { inv -> java.util.Optional.ofNullable(store[inv.getArgument<Long>(0)]) }
            .`when`(repo).findById(anyLong())
        service = ApiTokenServiceImpl(repo, users, details, clock)
    }

    @Test
    fun `secret is returned once and only its hash is stored`() {
        val created = service.create("alice", "ci", null)

        assertTrue(created.token.startsWith("sst_"))
        val stored = store.values.single()
        assertEquals(ApiTokenServiceImpl.hash(created.token), stored.tokenHash)
        assertFalse(stored.tokenHash!!.contains(created.token))
        assertEquals(created.token.take(8), stored.tokenPrefix)
        assertEquals("alice", created.metadata.owner)
    }

    @Test
    fun `valid token authenticates as owner with current roles`() {
        val created = service.create("alice", "ci", null)

        val principal = service.authenticate(created.token)

        assertNotNull(principal)
        assertEquals("alice", principal!!.user.username)
        assertEquals("ci", principal.tokenName)
        assertNotNull(store.values.single().let { it.id })
    }

    @Test
    fun `unknown secret is rejected`() {
        assertNull(service.authenticate("sst_nope"))
    }

    @Test
    fun `revoked token stops working`() {
        val created = service.create("alice", "ci", null)
        assertTrue(service.revoke(created.metadata.id, "alice", false))

        assertNull(service.authenticate(created.token))
    }

    @Test
    fun `expired token stops working`() {
        val created = service.create("alice", "ci", OffsetDateTime.now(clock).plusDays(1))
        assertNotNull(service.authenticate(created.token))

        clock.now = clock.now.plusSeconds(2 * 24 * 3600)

        assertNull(service.authenticate(created.token))
    }

    @Test
    fun `expiry in the past is refused at creation`() {
        org.junit.jupiter.api.assertThrows<ResponseStatusException> {
            service.create("alice", "ci", OffsetDateTime.now(clock).minusMinutes(1))
        }
    }

    @Test
    fun `disabled user stops the token`() {
        val created = service.create("alice", "ci", null)
        `when`(details.loadUserByUsername("alice")).thenThrow(UsernameNotFoundException("disabled"))

        assertNull(service.authenticate(created.token))
    }

    @Test
    fun `demotion applies on the next request`() {
        val created = service.create("alice", "ci", null)
        assertTrue(service.authenticate(created.token)!!.user.authorities.any { it.authority == "ROLE_ADMIN" })

        `when`(details.loadUserByUsername("alice")).thenReturn(userDetails("ROLE_USER"))

        val after = service.authenticate(created.token)!!
        assertFalse(after.user.authorities.any { it.authority == "ROLE_ADMIN" })
    }

    @Test
    fun `only owner or admin may revoke`() {
        val created = service.create("alice", "ci", null)
        val id = created.metadata.id

        assertFalse(service.revoke(id, "mallory", false))
        assertNull(store[id]!!.revokedAt)
        assertTrue(service.revoke(id, "root", true))
        assertNotNull(store[id]!!.revokedAt)
    }

    @Test
    fun `last used is written at most once a minute`() {
        val created = service.create("alice", "ci", null)
        service.authenticate(created.token)
        store.values.single().lastUsedAt = OffsetDateTime.now(clock)

        service.authenticate(created.token)

        org.mockito.Mockito.verify(repo, org.mockito.Mockito.times(1)).touchLastUsed(1L, OffsetDateTime.now(clock))
    }
}
