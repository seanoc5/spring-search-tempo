package com.oconeco.spring_search_tempo.base.model

import com.oconeco.spring_search_tempo.base.domain.EmailCategory
import com.oconeco.spring_search_tempo.base.service.ContentType
import java.time.LocalDate

/**
 * Filter parameters for full-text search.
 */
data class SearchFilterDTO(
    /**
     * The search query string.
     */
    val query: String,

    /**
     * Content types to include in results.
     * Defaults to all types.
     */
    val contentTypes: Set<ContentType> = ContentType.entries.toSet(),

    /**
     * Optional sentiment filter for chunks.
     * Values: "POSITIVE", "NEGATIVE", "NEUTRAL", or null for all.
     */
    val sentiment: String? = null,

    /**
     * Optional email category filter.
     */
    val emailCategory: EmailCategory? = null,

    /**
     * Optional date range filter - start date (inclusive).
     * Filters by lastModified for files, receivedAt for emails.
     */
    val fromDate: LocalDate? = null,

    /**
     * Optional date range filter - end date (inclusive).
     * Filters by lastModified for files, receivedAt for emails.
     */
    val toDate: LocalDate? = null,

    /**
     * Optional author/sender filter.
     * Matches file author or email sender.
     */
    val author: String? = null,

    /**
     * Optional entity types filter for chunk search.
     * Filters chunks containing entities of specified types (PERSON, ORGANIZATION, LOCATION, etc.)
     */
    val entityTypes: Set<String>? = null,

    /**
     * Optional bookmark tag filter. Matches bookmarks whose `bookmark_tag.name`
     * (lowercased) equals any of the given values. Parsed server-side from
     * `tag:foo` tokens in the raw query string.
     */
    val tagFilters: Set<String>? = null,

    /**
     * Optional bookmark folder filter. Matches bookmarks whose `folder_path`
     * contains the given substring (case-insensitive). Parsed server-side
     * from `folder:bar` tokens in the raw query string.
     */
    val folderFilter: String? = null,

    /**
     * Opt-in query expansion (issue #209): vocabulary terms to OR into the query at a lower rank
     * weight. Empty (default) means plain search. Obtain via `FullTextSearchService.expandQuery`.
     */
    val expansionTerms: List<String> = emptyList()
) {
    /**
     * Check if file results should be included.
     */
    fun includeFiles(): Boolean = ContentType.FILE in contentTypes

    /**
     * Check if email results should be included.
     */
    fun includeEmails(): Boolean = ContentType.EMAIL in contentTypes

    /**
     * Check if OneDrive results should be included.
     */
    fun includeOneDrive(): Boolean = ContentType.ONEDRIVE in contentTypes

    /**
     * Check if chunk results should be included.
     */
    fun includeChunks(): Boolean = ContentType.CHUNK in contentTypes

    /**
     * Check if browser bookmark results should be included.
     */
    fun includeBookmarks(): Boolean = ContentType.BOOKMARK in contentTypes
}
