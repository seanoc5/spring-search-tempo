package com.oconeco.spring_search_tempo.web.rest

import com.oconeco.spring_search_tempo.base.model.SearchFilterDTO
import com.oconeco.spring_search_tempo.base.service.ChunkSearchResult
import com.oconeco.spring_search_tempo.base.service.ContentType
import com.oconeco.spring_search_tempo.base.service.FileSearchResult
import com.oconeco.spring_search_tempo.base.service.FullTextSearchService
import com.oconeco.spring_search_tempo.base.service.SearchResult
import com.oconeco.spring_search_tempo.base.service.SemanticFileResult
import com.oconeco.spring_search_tempo.base.service.SemanticSearchResult
import com.oconeco.spring_search_tempo.base.service.SemanticSearchService
import com.oconeco.spring_search_tempo.base.service.SemanticSearchStats
import com.oconeco.spring_search_tempo.base.service.HybridSearchResult
import com.oconeco.spring_search_tempo.base.service.HybridSearchService
import com.oconeco.spring_search_tempo.base.service.HybridSearchStats
import com.oconeco.spring_search_tempo.base.service.SearchSuggestion
import com.oconeco.spring_search_tempo.base.service.SearchSuggestionService
import com.oconeco.spring_search_tempo.base.service.SearchStats
import com.oconeco.spring_search_tempo.base.service.SearchStatsService
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.domain.Sort
import org.springframework.data.web.PageableDefault
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

/**
 * REST API for full-text and semantic search operations.
 *
 * Provides endpoints for searching indexed content using:
 * - PostgreSQL FTS (keyword-based with NLP-enhanced ranking)
 * - pgvector semantic search (embedding-based similarity)
 *
 * Full-Text Search Endpoints:
 * - GET /api/search?q={query}&sentiment={filter} - Search all content (files + chunks)
 * - GET /api/search/files?q={query} - Search files only
 * - GET /api/search/chunks?q={query}&sentiment={filter} - Search chunks with sentiment filter
 * - GET /api/search/suggest?q={query} - Get search suggestions (future)
 * - GET /api/search/stats - Get search statistics (future)
 *
 * Semantic Search Endpoints:
 * - GET /api/search/semantic?q={query} - Semantic similarity search
 * - GET /api/search/semantic/similar/{chunkId} - Find similar content to a chunk
 * - GET /api/search/semantic/stats - Embedding service status
 *
 * Query syntax (FTS):
 * - Simple words: "spring kotlin" (automatically joined with AND)
 * - AND operator: "spring & kotlin"
 * - OR operator: "spring | kotlin"
 * - NOT operator: "spring & !java"
 * - Phrase search: "\"exact phrase\""
 *
 * Sentiment filter values: POSITIVE, NEGATIVE, NEUTRAL (case-insensitive). The parameter may be
 * repeated or comma-separated (`sentiment=POSITIVE&sentiment=NEUTRAL`, `sentiment=POSITIVE,NEUTRAL`);
 * values are OR-ed. It is applied at chunk level: a file or OneDrive item matches when one
 * of its chunks has a requested sentiment. Omitting it leaves results unchanged.
 */
@RestController
@RequestMapping("/api/search")
class SearchResource(
    private val searchService: FullTextSearchService,
    private val semanticSearchService: SemanticSearchService,
    private val hybridSearchService: HybridSearchService,
    private val suggestionService: SearchSuggestionService,
    private val statsService: SearchStatsService
) {

    /**
     * Search across all indexed files and content chunks.
     * Results are ranked by relevance using PostgreSQL's ts_rank.
     *
     * With `sentiment`, results are restricted to items having a chunk with one of the given
     * sentiments (files, OneDrive items and the chunks themselves, the same sources this
     * endpoint always searches). Without it the behaviour is unchanged.
     */
    @GetMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun searchAll(
        @RequestParam q: String,
        @RequestParam(required = false) sentiment: List<String>?,
        @PageableDefault(size = 20, sort = ["rank"], direction = Sort.Direction.DESC)
        pageable: Pageable
    ): ResponseEntity<Page<SearchResult>> {
        val sentiments = SearchFilterDTO.normalizeSentiments(sentiment)
        val results = if (sentiments.isEmpty()) {
            searchService.searchAll(q, pageable)
        } else {
            searchService.searchWithFilters(
                SearchFilterDTO(
                    query = q,
                    // Exactly the sources searchAll covers, so the filter only ever narrows.
                    contentTypes = setOf(ContentType.FILE, ContentType.ONEDRIVE, ContentType.CHUNK),
                    sentiments = sentiments.toSet()
                ),
                pageable
            )
        }
        return ResponseEntity.ok(results)
    }

    /**
     * Search only in the fs_file table.
     * Returns file-specific metadata including author, title, and content type.
     */
    @GetMapping("/files", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun searchFiles(
        @RequestParam q: String,
        @PageableDefault(size = 20, sort = ["rank"], direction = Sort.Direction.DESC)
        pageable: Pageable
    ): ResponseEntity<Page<FileSearchResult>> {
        val results = searchService.searchFiles(q, pageable)
        return ResponseEntity.ok(results)
    }

    /**
     * Search only in the content_chunks table.
     * Returns chunk-specific information including chunk number, type, and NLP data.
     *
     * NLP-enhanced features:
     * - Results ranked by named entities (highest), nouns, text, and verbs (lowest)
     * - Returns sentiment analysis (POSITIVE/NEGATIVE/NEUTRAL) and score
     * - Returns named entities extracted from the chunk
     * - Optional sentiment filter to narrow results
     *
     * @param q Search query
     * @param sentiment Optional filter, one or more of POSITIVE, NEGATIVE, NEUTRAL (case-insensitive, OR-ed)
     * @param pageable Pagination parameters
     */
    @GetMapping("/chunks", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun searchChunks(
        @RequestParam q: String,
        @RequestParam(required = false) sentiment: List<String>?,
        @PageableDefault(size = 20, sort = ["rank"], direction = Sort.Direction.DESC)
        pageable: Pageable
    ): ResponseEntity<Page<ChunkSearchResult>> {
        val results = searchService.searchChunks(q, sentiment, pageable)
        return ResponseEntity.ok(results)
    }

    /**
     * Get search term suggestions using trigram similarity.
     *
     * Finds terms similar to the partial query from indexed titles, labels,
     * authors, and keywords. Requires pg_trgm extension.
     *
     * @param q Partial query (minimum 2 characters)
     * @param limit Maximum suggestions to return (default 10, max 50)
     * @return List of suggestions with similarity scores
     */
    @GetMapping("/suggest", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun getSuggestions(
        @RequestParam q: String,
        @RequestParam(defaultValue = "10") limit: Int
    ): ResponseEntity<List<SearchSuggestion>> {
        val suggestions = suggestionService.suggest(q, limit)
        return ResponseEntity.ok(suggestions)
    }

    /**
     * Get search index statistics.
     *
     * Returns statistics about indexed content including:
     * - Total and indexed file counts
     * - Total and indexed chunk counts
     * - Embedding coverage
     * - Feature availability (suggestions, semantic search)
     */
    @GetMapping("/stats", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun getStats(): ResponseEntity<SearchStats> {
        val stats = statsService.getStats()
        return ResponseEntity.ok(stats)
    }

    /**
     * Refresh the search statistics materialized view.
     *
     * Call this after bulk indexing operations to update statistics.
     */
    @PostMapping("/stats/refresh", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun refreshStats(): ResponseEntity<Map<String, String>> {
        statsService.refreshStats()
        return ResponseEntity.ok(mapOf("status" to "refreshed"))
    }

    // ==================== SEMANTIC SEARCH (Vector Similarity) ====================

    /**
     * Semantic search using vector embeddings.
     *
     * Finds content chunks that are semantically similar to the query text,
     * regardless of exact keyword matches. Uses cosine similarity with pgvector.
     *
     * @param q The query text to find similar content for
     * @param limit Maximum number of results (default 10, max 100)
     * @param maxDistance Optional maximum cosine distance threshold (0-2, lower = more similar)
     * @return List of semantically similar chunks ordered by similarity
     */
    @GetMapping("/semantic", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun searchSemantic(
        @RequestParam q: String,
        @RequestParam(defaultValue = "10") limit: Int,
        @RequestParam(required = false) maxDistance: Double?
    ): ResponseEntity<List<SemanticSearchResult>> {
        val effectiveLimit = limit.coerceIn(1, 100)
        val results = semanticSearchService.search(q, effectiveLimit, maxDistance)
        return ResponseEntity.ok(results)
    }

    /**
     * Find content similar to a specific chunk.
     *
     * Uses the embedding of an existing chunk to find other semantically
     * similar content. Useful for "related content" features.
     *
     * @param chunkId The ID of the chunk to find similar content for
     * @param limit Maximum number of results (default 10, max 100)
     * @return List of similar chunks, excluding the source chunk
     */
    @GetMapping("/semantic/similar/{chunkId}", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun findSimilar(
        @PathVariable chunkId: Long,
        @RequestParam(defaultValue = "10") limit: Int
    ): ResponseEntity<List<SemanticSearchResult>> {
        val effectiveLimit = limit.coerceIn(1, 100)
        val results = semanticSearchService.findSimilar(chunkId, effectiveLimit)
        return ResponseEntity.ok(results)
    }

    /**
     * File-level semantic search (issue #168): K-NN over document embeddings, i.e. the
     * L2-normalized mean of each file's chunk embeddings. Returns whole files, not chunks.
     */
    @GetMapping("/semantic/files", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun searchSemanticFiles(
        @RequestParam q: String,
        @RequestParam(defaultValue = "10") limit: Int,
        @RequestParam(required = false) maxDistance: Double?
    ): ResponseEntity<List<SemanticFileResult>> =
        ResponseEntity.ok(semanticSearchService.searchFiles(q, limit.coerceIn(1, 100), maxDistance))

    /**
     * "Find similar files": files whose document embedding is nearest to the given file's.
     * Empty list if the file has no document embedding (yet).
     */
    @GetMapping("/semantic/similar-files/{fileId}", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun findSimilarFiles(
        @PathVariable fileId: Long,
        @RequestParam(defaultValue = "10") limit: Int
    ): ResponseEntity<List<SemanticFileResult>> =
        ResponseEntity.ok(semanticSearchService.findSimilarFiles(fileId, limit.coerceIn(1, 100)))

    /**
     * Get semantic search status and statistics.
     *
     * Returns information about the embedding service availability,
     * model in use, and embedding coverage of content chunks.
     */
    @GetMapping("/semantic/stats", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun getSemanticStats(): ResponseEntity<SemanticSearchStats> {
        val stats = semanticSearchService.getStats()
        return ResponseEntity.ok(stats)
    }

    // ==================== HYBRID SEARCH (FTS + Semantic) ====================

    /**
     * Hybrid search combining keyword (FTS) and semantic (vector) results.
     *
     * Uses Reciprocal Rank Fusion (RRF) to merge results from both search methods:
     * - FTS provides exact keyword matching with linguistic analysis
     * - Semantic search finds conceptually similar content regardless of keywords
     *
     * @param q Search query
     * @param limit Maximum results (default 20, max 100)
     * @param ftsWeight Weight for FTS results (0.0-1.0, default 0.5)
     * @param semanticWeight Weight for semantic results (0.0-1.0, default 0.5)
     * @return Combined and re-ranked results
     */
    @GetMapping("/hybrid", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun searchHybrid(
        @RequestParam q: String,
        @RequestParam(defaultValue = "20") limit: Int,
        @RequestParam(defaultValue = "0.5") ftsWeight: Double,
        @RequestParam(defaultValue = "0.5") semanticWeight: Double
    ): ResponseEntity<List<HybridSearchResult>> {
        val effectiveLimit = limit.coerceIn(1, 100)
        val results = hybridSearchService.search(q, effectiveLimit, ftsWeight, semanticWeight)
        return ResponseEntity.ok(results)
    }

    /**
     * Get hybrid search status and statistics.
     */
    @GetMapping("/hybrid/stats", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun getHybridStats(): ResponseEntity<HybridSearchStats> {
        val stats = hybridSearchService.getStats()
        return ResponseEntity.ok(stats)
    }
}
