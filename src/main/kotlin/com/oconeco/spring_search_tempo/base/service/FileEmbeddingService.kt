package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.base.repos.FSFileRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import kotlin.math.sqrt

/**
 * Computes document-level (file) embeddings by aggregating chunk embeddings (issue #168).
 *
 * **v1 aggregation: L2-normalized mean pooling** over the file's non-null chunk embeddings.
 * The mean is taken by pgvector (`avg`), then normalized to unit length in [EmbeddingAggregation].
 * Every chunk counts equally (no length weighting). To try another strategy (length-weighted,
 * max-pooling, reranking variants), replace [aggregateFile]; staleness tracking
 * (`embedding_chunk_count`, `embedding_source_at`) and the search queries stay unchanged.
 */
interface FileEmbeddingService {

    /**
     * (Re)compute the document embedding for one file.
     * @return true if an embedding was written; false if the file has no embedded chunks.
     */
    fun aggregateFile(fileId: Long): Boolean

    /**
     * Recompute embeddings for files that have none or whose chunk embeddings changed,
     * processing at most [limit] files. Idempotent: a second call finds nothing stale.
     * @return ids of the files that were recomputed
     */
    fun aggregateStale(limit: Int): List<Long>

    /**
     * One keyset page of [aggregateStale]: considers stale files with id > [afterId].
     * Each page's query only aggregates the chunks of the files it scans (issue #192).
     */
    fun aggregateStalePage(afterId: Long, limit: Int): StalePage

    /** Null out document embeddings of files that no longer have any embedded chunk. */
    fun clearOrphans(): Int
}

/**
 * Result of one stale-file page. [lastScannedId] is the keyset cursor (null when the page was
 * empty, i.e. the walk is finished); [scannedCount] is how many stale files the page examined
 * (fewer than the requested limit means no more pages); [recomputed] are the ids whose embedding
 * was written.
 */
data class StalePage(val lastScannedId: Long?, val recomputed: List<Long>, val scannedCount: Int = 0)

/**
 * Walks every stale file page by page, stopping after the first short page so no empty tail
 * query is issued. Returns the total number of files recomputed.
 */
fun FileEmbeddingService.aggregateAllStale(pageSize: Int, onPage: (StalePage) -> Unit = {}): Long {
    var total = 0L
    var cursor = 0L
    while (true) {
        // Keyset paging: the cursor always advances, so a file that stays stale cannot loop forever.
        val page = aggregateStalePage(cursor, pageSize)
        cursor = page.lastScannedId ?: break
        total += page.recomputed.size
        onPage(page)
        if (page.scannedCount < pageSize) break
    }
    return total
}

@Service
class FileEmbeddingServiceImpl(
    private val fsFileRepository: FSFileRepository
) : FileEmbeddingService {

    companion object {
        private val log = LoggerFactory.getLogger(FileEmbeddingServiceImpl::class.java)
    }

    @Transactional
    override fun aggregateFile(fileId: Long): Boolean {
        val row = fsFileRepository.meanChunkEmbedding(fileId).firstOrNull() ?: return false
        val meanText = row[0] as? String ?: return false
        val chunkCount = (row[1] as Number).toInt()
        if (chunkCount == 0) return false
        val model = row[2] as? String ?: "unknown"

        val pooled = EmbeddingAggregation.l2Normalize(EmbeddingAggregation.parsePgVector(meanText))
        val updated = fsFileRepository.updateDocumentEmbedding(
            fileId, EmbeddingAggregation.toPgVector(pooled), OffsetDateTime.now(), model, chunkCount
        )
        log.debug("Document embedding for file {}: pooled {} chunks", fileId, chunkCount)
        return updated > 0
    }

    @Transactional
    override fun aggregateStale(limit: Int): List<Long> = aggregateStalePage(0L, limit).recomputed

    @Transactional
    override fun aggregateStalePage(afterId: Long, limit: Int): StalePage {
        val ids = fsFileRepository.findFileIdsWithStaleDocumentEmbedding(afterId, limit)
        return StalePage(ids.lastOrNull(), ids.filter { aggregateFile(it) }, ids.size)
    }

    @Transactional
    override fun clearOrphans(): Int = fsFileRepository.clearOrphanDocumentEmbeddings()
}

/** Pure vector helpers for document-embedding aggregation (unit-testable, no DB). */
object EmbeddingAggregation {

    /** Mean pooling of equally-sized vectors. Throws on empty input or mismatched sizes. */
    fun mean(vectors: List<FloatArray>): FloatArray {
        require(vectors.isNotEmpty()) { "Cannot pool zero vectors" }
        val dims = vectors[0].size
        val sum = DoubleArray(dims)
        for (v in vectors) {
            require(v.size == dims) { "Dimension mismatch: ${v.size} vs $dims" }
            for (i in 0 until dims) sum[i] += v[i].toDouble()
        }
        return FloatArray(dims) { (sum[it] / vectors.size).toFloat() }
    }

    /** Scale to unit L2 length; a zero vector is returned unchanged. */
    fun l2Normalize(v: FloatArray): FloatArray {
        var sq = 0.0
        for (x in v) sq += x.toDouble() * x
        val norm = sqrt(sq)
        if (norm == 0.0) return v
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    /** Parse pgvector text format "[0.1,0.2,...]". */
    fun parsePgVector(text: String): FloatArray =
        text.trim().removePrefix("[").removeSuffix("]")
            .split(',').filter { it.isNotBlank() }.map { it.trim().toFloat() }.toFloatArray()

    fun toPgVector(v: FloatArray): String = v.joinToString(",", "[", "]")
}
