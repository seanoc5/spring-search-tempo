package com.oconeco.spring_search_tempo.base.service

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.time.OffsetDateTime

/**
 * Opt-in query expansion for full-text search (issue #209).
 *
 * The query is embedded and the nearest terms from a small vocabulary table
 * (`search_term_vocab`: lemmatized nouns harvested from `content_chunks.nouns`, each embedded with
 * the same model as the chunks) are OR'd into the tsquery at a lower rank weight. Off by default.
 * See docs/guides/query-expansion.md.
 */
interface QueryExpansionService {

    /**
     * Find up to [k] vocabulary terms semantically closest to [query] (excluding words already in
     * it). Never throws for an unavailable embedding service or empty vocabulary: it returns an
     * [ExpansionResult] with no terms and a human-readable [ExpansionResult.note]. Queries using
     * NOT (`!`) are never expanded, so exclusions keep their meaning.
     *
     * @param k number of terms; null uses `app.search.expansion.k`; clamped to `1..max-k`
     */
    fun expand(query: String, k: Int? = null): ExpansionResult

    /**
     * Batch step: add vocabulary terms (and embeddings) for nouns that appear in at least
     * `min-doc-freq` chunks and are not yet in the vocabulary, most frequent first, at most
     * [maxNewTerms] per call. Idempotent; stops early if the embedding service goes away.
     */
    fun refreshVocabulary(maxNewTerms: Int? = null): VocabularyRefreshResult
}

data class ExpansionResult(
    /** Terms added to the query, nearest first. Empty when nothing was added. */
    val terms: List<String>,
    /** Why `terms` is empty (or null when expansion produced terms). Shown in the UI. */
    val note: String? = null
) {
    companion object {
        val NONE = ExpansionResult(emptyList())
    }
}

data class VocabularyRefreshResult(
    val candidates: Int,
    val added: Int,
    val failed: Int,
    val stoppedEarly: Boolean
)

@Service
class QueryExpansionServiceImpl(
    private val embeddingService: EmbeddingService,
    private val jdbc: JdbcTemplate,
    @Value("\${app.search.expansion.k:5}") private val defaultK: Int,
    @Value("\${app.search.expansion.max-k:20}") private val maxK: Int,
    @Value("\${app.search.expansion.max-distance:0.5}") private val maxDistance: Double,
    @Value("\${app.search.expansion.vocab.min-doc-freq:2}") private val minDocFreq: Int,
    @Value("\${app.search.expansion.vocab.max-new-terms:2000}") private val defaultMaxNewTerms: Int
) : QueryExpansionService {

    companion object {
        private val log = LoggerFactory.getLogger(QueryExpansionServiceImpl::class.java)

        /** Vocabulary terms must be plain lowercase words, so they are always safe inside a tsquery. */
        val SAFE_TERM = Regex("^[a-z][a-z0-9]+$")

        private val OPERATOR_CHARS = Regex("[&|!():<>'\"\\\\*]")
        private val WORD_SPLIT = Regex("\\s+")
    }

    override fun expand(query: String, k: Int?): ExpansionResult {
        // `(original) | t1 | t2` would let expansion terms re-admit documents the user excluded with NOT.
        if (query.contains('!')) return ExpansionResult(emptyList(), "Expansion is skipped for queries using NOT (!)")
        val text = query.replace(OPERATOR_CHARS, " ").trim()
        if (text.isBlank()) return ExpansionResult(emptyList(), "Nothing to expand")
        val limit = (k ?: defaultK).coerceIn(1, maxK)

        val embedding = try {
            embeddingService.embed(text).embedding
        } catch (e: EmbeddingUnavailableException) {
            log.warn("Query expansion skipped: embedding service unavailable ({})", e.message)
            return ExpansionResult(emptyList(), "Embedding service unavailable, searched without expansion")
        }

        val queryWords = text.lowercase().split(WORD_SPLIT).filter { it.isNotBlank() }.toSet()
        // Over-fetch so dropping the query's own words still leaves k terms.
        val rows = jdbc.query(
            """
            SELECT term FROM search_term_vocab
            WHERE embedding IS NOT NULL AND (embedding <=> CAST(? AS vector)) <= ?
            ORDER BY embedding <=> CAST(? AS vector)
            LIMIT ?
            """.trimIndent(),
            { rs, _ -> rs.getString(1) },
            EmbeddingAggregation.toPgVector(embedding), maxDistance,
            EmbeddingAggregation.toPgVector(embedding), limit + queryWords.size
        )
        val terms = rows.filter { SAFE_TERM.matches(it) && it !in queryWords }.take(limit)

        return if (terms.isEmpty()) {
            ExpansionResult(emptyList(), "No related terms found in the vocabulary")
        } else {
            ExpansionResult(terms)
        }
    }

    override fun refreshVocabulary(maxNewTerms: Int?): VocabularyRefreshResult {
        val cap = (maxNewTerms ?: defaultMaxNewTerms).coerceAtLeast(1)
        val candidates = jdbc.query(
            """
            SELECT term, cnt FROM (
                SELECT lower(btrim(n)) AS term, count(*) AS cnt
                FROM content_chunks c, unnest(string_to_array(c.nouns, ',')) AS n
                WHERE c.nouns IS NOT NULL
                GROUP BY 1
            ) t
            WHERE term ~ '^[a-z][a-z0-9]+$' AND length(term) BETWEEN 3 AND 40 AND cnt >= ?
              AND NOT EXISTS (
                  SELECT 1 FROM search_term_vocab v WHERE v.term = t.term AND v.embedding IS NOT NULL)
            ORDER BY cnt DESC, term
            LIMIT ?
            """.trimIndent(),
            { rs, _ -> rs.getString(1) to rs.getInt(2) },
            minDocFreq, cap
        )

        var added = 0
        var failed = 0
        var stoppedEarly = false
        for ((term, freq) in candidates) {
            val result = try {
                embeddingService.embed(term)
            } catch (e: EmbeddingUnavailableException) {
                log.warn("Vocabulary refresh stopped: embedding service unavailable ({})", e.message)
                stoppedEarly = true
                break
            } catch (e: Exception) {
                log.warn("Vocabulary refresh: failed to embed '{}': {}", term, e.message)
                failed++
                continue
            }
            jdbc.update(
                """
                INSERT INTO search_term_vocab (term, doc_freq, embedding, embedding_model, embedding_generated_at)
                VALUES (?, ?, CAST(? AS vector), ?, ?)
                ON CONFLICT (term) DO UPDATE SET
                    doc_freq = EXCLUDED.doc_freq, embedding = EXCLUDED.embedding,
                    embedding_model = EXCLUDED.embedding_model,
                    embedding_generated_at = EXCLUDED.embedding_generated_at
                """.trimIndent(),
                term, freq, EmbeddingAggregation.toPgVector(result.embedding), result.modelName,
                java.sql.Timestamp.from(OffsetDateTime.now().toInstant())
            )
            added++
        }
        log.info(
            "Search vocabulary refresh: {} candidates, {} added, {} failed{}",
            candidates.size, added, failed, if (stoppedEarly) " (stopped early: embedding unavailable)" else ""
        )
        return VocabularyRefreshResult(candidates.size, added, failed, stoppedEarly)
    }
}
