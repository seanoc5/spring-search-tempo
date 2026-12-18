package com.oconeco.spring_search_tempo.base.repos

import com.oconeco.spring_search_tempo.base.domain.ApiToken
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.OffsetDateTime

interface ApiTokenRepository : JpaRepository<ApiToken, Long> {

    @Query("select t from ApiToken t join fetch t.springUser where t.tokenHash = :hash")
    fun findByTokenHash(@Param("hash") hash: String): ApiToken?

    @Query("select t from ApiToken t join fetch t.springUser u where u.id = :userId order by t.id desc")
    fun findAllByUserId(@Param("userId") userId: Long): List<ApiToken>

    @Query("select t from ApiToken t join fetch t.springUser order by t.id desc")
    fun findAllWithUser(): List<ApiToken>

    @Modifying
    @Query("update ApiToken t set t.lastUsedAt = :now where t.id = :id")
    fun touchLastUsed(@Param("id") id: Long, @Param("now") now: OffsetDateTime): Int
}
