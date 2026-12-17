package com.oconeco.spring_search_tempo.base.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EntityListeners
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.SequenceGenerator
import java.time.OffsetDateTime
import org.hibernate.annotations.OnDelete
import org.hibernate.annotations.OnDeleteAction
import org.springframework.data.annotation.CreatedDate
import org.springframework.data.annotation.LastModifiedDate
import org.springframework.data.jpa.domain.support.AuditingEntityListener

/**
 * Personal access token (issue #180). Authenticates API requests as [springUser]
 * with that user's *current* roles. Only the SHA-256 hash of the secret is stored.
 */
@Entity
@EntityListeners(AuditingEntityListener::class)
class ApiToken {

    @Id
    @Column(nullable = false, updatable = false)
    @SequenceGenerator(name = "api_token_sequence", sequenceName = "primary_sequence", allocationSize = 1)
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "api_token_sequence")
    var id: Long? = null

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "spring_user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    var springUser: SpringUser? = null

    @Column(nullable = false, columnDefinition = "text")
    var name: String? = null

    @Column(nullable = false, unique = true, length = 64)
    var tokenHash: String? = null

    /** First characters of the token, to help a human recognise it; not secret enough to authenticate. */
    @Column(nullable = false, length = 16)
    var tokenPrefix: String? = null

    @Column
    var expiresAt: OffsetDateTime? = null

    @Column
    var lastUsedAt: OffsetDateTime? = null

    @Column
    var revokedAt: OffsetDateTime? = null

    @CreatedDate
    @Column(nullable = false, updatable = false)
    var dateCreated: OffsetDateTime? = null

    @LastModifiedDate
    @Column(nullable = false)
    var lastUpdated: OffsetDateTime? = null
}
