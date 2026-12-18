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
     * Optional sentiment filter, one or more of POSITIVE / NEGATIVE / NEUTRAL (OR semantics).
     * Applied at chunk level: a chunk, or a file/email/OneDrive item that owns at least one
     * chunk, matches when a chunk carries one of these sentiments. Bookmarks have no chunks,
     * so they are excluded while this filter is active. Null or empty means no filtering;
     * unrecognised values are ignored (see [normalizeSentiments]).
     */
    val sentiments: Set<String>? = null,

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
    val folderFilter: String? = null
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

    /**
     * Valid, upper-cased sentiments from [sentiments]; empty when the filter is inactive.
     */
    fun effectiveSentiments(): List<String> = normalizeSentiments(sentiments)

    companion object {
        val VALID_SENTIMENTS = listOf("POSITIVE", "NEGATIVE", "NEUTRAL")

        /**
         * Trim, upper-case, de-duplicate and drop anything that is not a known sentiment.
         */
        fun normalizeSentiments(values: Collection<String>?): List<String> =
            values.orEmpty()
                .map { it.trim().uppercase() }
                .filter { it in VALID_SENTIMENTS }
                .distinct()
    }
}
