package com.oconeco.spring_search_tempo.base.repos

import com.oconeco.spring_search_tempo.base.domain.BrowserBookmark
import com.oconeco.spring_search_tempo.base.domain.BrowserType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query


interface BrowserBookmarkRepository : JpaRepository<BrowserBookmark, Long> {

    fun findByUrl(url: String): BrowserBookmark?

    fun findByUri(uri: String): BrowserBookmark?

    fun findByFirefoxPlaceId(firefoxPlaceId: Long): BrowserBookmark?

    fun findByDomain(domain: String, pageable: Pageable): Page<BrowserBookmark>

    fun countByBrowserProfileId(browserProfileId: Long): Long

    fun existsByUrl(url: String): Boolean

    /**
     * Rows with [url] that belong to a profile of [browserType] (or to no profile).
     *
     * Several browsers can hold the same URL, so the global [findByUrl] /
     * [existsByUrl] are ambiguous once more than one browser is imported.
     * Each browser's importer dedupes only against its own kind.
     */
    @Query(
        """
        SELECT b FROM BrowserBookmark b LEFT JOIN b.browserProfile p
        WHERE b.url = :url AND (p IS NULL OR p.browserType = :browserType)
        ORDER BY b.id
        """
    )
    fun findAllByUrlAndBrowserType(url: String, browserType: BrowserType): List<BrowserBookmark>

    @Query(
        """
        SELECT COUNT(b) > 0 FROM BrowserBookmark b LEFT JOIN b.browserProfile p
        WHERE b.url = :url AND (p IS NULL OR p.browserType = :browserType)
        """
    )
    fun existsByUrlAndBrowserType(url: String, browserType: BrowserType): Boolean

    /** All rows (bookmark and history) for [url] inside one browser profile. */
    fun findByBrowserProfileIdAndUrl(browserProfileId: Long, url: String): List<BrowserBookmark>

    @Query("SELECT DISTINCT b.domain FROM BrowserBookmark b WHERE b.domain IS NOT NULL ORDER BY b.domain")
    fun findDistinctDomains(): List<String>

    @Query("""
        SELECT b.domain, COUNT(b)
        FROM BrowserBookmark b
        WHERE b.domain IS NOT NULL
        GROUP BY b.domain
        ORDER BY COUNT(b) DESC
    """)
    fun findDomainCounts(pageable: Pageable): List<Array<Any>>

    /**
     * Find bookmarks that need content fetching (no bodyText yet).
     */
    @Query("""
        SELECT b FROM BrowserBookmark b
        WHERE b.fetchedAt IS NULL
        AND b.url IS NOT NULL
        AND (b.scheme = 'http' OR b.scheme = 'https')
    """)
    fun findBookmarksNeedingFetch(pageable: Pageable): Page<BrowserBookmark>

    /**
     * Find bookmarks that need chunking (have bodyText but not yet chunked or re-chunked).
     */
    @Query("""
        SELECT b FROM BrowserBookmark b
        WHERE b.bodyText IS NOT NULL
        AND (b.chunkedAt IS NULL OR b.lastUpdated > b.chunkedAt)
    """)
    fun findBookmarksNeedingChunking(pageable: Pageable): Page<BrowserBookmark>

    /**
     * Full-text search across bookmarks and history entries.
     *
     * Ranking blends FTS relevance with visit-frequency: the FTS score is
     * multiplied by `1 + log(visit_count + 1)`, so a result the user has
     * actually visited many times outranks a same-relevance result they
     * have not. Linear log keeps the boost from dominating relevance for
     * extreme outliers (one tab opened 10,000 times in dev tooling).
     */
    @Query(
        value = """
            SELECT * FROM browser_bookmark
            WHERE fts_vector @@ plainto_tsquery('english', :query)
            ORDER BY ts_rank(fts_vector, plainto_tsquery('english', :query))
                     * (1 + ln(COALESCE(visit_count, 0) + 1)) DESC
        """,
        countQuery = """
            SELECT COUNT(*) FROM browser_bookmark
            WHERE fts_vector @@ plainto_tsquery('english', :query)
        """,
        nativeQuery = true
    )
    fun searchByText(query: String, pageable: Pageable): Page<BrowserBookmark>

}
