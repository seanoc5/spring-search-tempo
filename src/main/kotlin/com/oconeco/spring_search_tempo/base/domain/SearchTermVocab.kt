package com.oconeco.spring_search_tempo.base.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.OffsetDateTime

/**
 * One single-word term (a lemmatized noun from `content_chunks.nouns`) and its embedding, used for
 * opt-in query expansion (issue #209). Built by `QueryExpansionService.refreshVocabulary`.
 *
 * Rows are written only through native SQL (the `vector` column is not writable via Hibernate),
 * and never loaded as entities; this mapping exists so JPA creates/validates the table.
 */
@Entity
@Table(name = "search_term_vocab")
class SearchTermVocab {

    @Id
    @Column(name = "term", length = 64)
    var term: String? = null

    /** Number of chunks whose `nouns` contained this term when it was added. */
    @Column(name = "doc_freq", nullable = false)
    var docFreq: Int = 0

    @Column(name = "embedding", columnDefinition = "vector(1024)", insertable = false, updatable = false)
    var embedding: FloatArray? = null

    @Column(name = "embedding_model", length = 100)
    var embeddingModel: String? = null

    @Column(name = "embedding_generated_at")
    var embeddingGeneratedAt: OffsetDateTime? = null
}
