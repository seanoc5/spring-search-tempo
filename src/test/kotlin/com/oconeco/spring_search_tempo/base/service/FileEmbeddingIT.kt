package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.SpringSearchTempoApplication
import com.oconeco.spring_search_tempo.base.config.BaseIT
import com.oconeco.spring_search_tempo.base.domain.AnalysisStatus
import com.oconeco.spring_search_tempo.base.domain.ContentChunk
import com.oconeco.spring_search_tempo.base.domain.FSFile
import com.oconeco.spring_search_tempo.base.domain.Status
import com.oconeco.spring_search_tempo.base.repos.ContentChunkRepository
import com.oconeco.spring_search_tempo.base.repos.FSFileRepository
import com.jayway.jsonpath.JsonPath
import com.oconeco.spring_search_tempo.base.repos.EmailMessageRepository
import com.oconeco.spring_search_tempo.web.rest.SearchResource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.time.OffsetDateTime

/**
 * Issue #168: document-level embeddings (aggregation math, idempotency, staleness)
 * and the two file-level REST endpoints.
 *
 * Chunk vectors are 1024-dim basis-direction vectors so expected means, norms and
 * cosine orderings can be computed by hand.
 */
@SpringBootTest(classes = [SpringSearchTempoApplication::class])
@DisplayName("File (document-level) embeddings (issue #168)")
class FileEmbeddingIT : BaseIT() {

    @Autowired lateinit var fsFileRepository: FSFileRepository
    @Autowired lateinit var contentChunkRepository: ContentChunkRepository
    @Autowired lateinit var fileEmbeddingService: FileEmbeddingService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var txManager: PlatformTransactionManager

    @Autowired lateinit var emailMessageRepository: EmailMessageRepository

    // Deliberately no @MockitoBean / RANDOM_PORT: that would add one more cached Spring context
    // (and Hikari pool) to the shared Testcontainers Postgres, which already runs close to its
    // connection limit. The service and controller are wired by hand over the real repositories.
    private val embeddingService: EmbeddingService = Mockito.mock(EmbeddingService::class.java)
    private val semanticService by lazy {
        SemanticSearchServiceImpl(embeddingService, contentChunkRepository, fsFileRepository, emailMessageRepository, 35)
    }
    private val mockMvc by lazy {
        MockMvcBuilders.standaloneSetup(
            SearchResource(
                Mockito.mock(FullTextSearchService::class.java), semanticService,
                Mockito.mock(HybridSearchService::class.java), Mockito.mock(SearchSuggestionService::class.java),
                Mockito.mock(SearchStatsService::class.java)
            )
        ).build()
    }

    private fun getJson(url: String): com.jayway.jsonpath.DocumentContext =
        JsonPath.parse(mockMvc.perform(get(url)).andExpect(status().isOk).andReturn().response.contentAsString)

    private val dims = 1024
    private val eps = Offset.offset(1e-5)

    private fun vec(vararg comps: Pair<Int, Float>): FloatArray =
        FloatArray(dims).also { v -> comps.forEach { (i, x) -> v[i] = x } }

    private fun saveFile(name: String): FSFile = fsFileRepository.save(FSFile().apply {
        uri = "/it/issue-168/$name"
        label = name
        status = Status.CURRENT
        analysisStatus = AnalysisStatus.ANALYZE
        version = 0L
    })

    private fun addEmbeddedChunk(file: FSFile, n: Int, v: FloatArray, at: OffsetDateTime = OffsetDateTime.now()) {
        val chunk = contentChunkRepository.save(ContentChunk().apply {
            concept = file; text = "chunk $n"; chunkNumber = n; chunkType = "Paragraph"
        })
        TransactionTemplate(txManager).executeWithoutResult {
            contentChunkRepository.updateEmbedding(chunk.id!!, EmbeddingAggregation.toPgVector(v), at, "test-model")
        }
    }

    private fun docEmbedding(id: Long): FloatArray? =
        jdbc.queryForObject("SELECT CAST(embedding AS text) FROM fs_file WHERE id = ?", String::class.java, id)
            ?.let(EmbeddingAggregation::parsePgVector)

    /** A: e0+e1 chunks, B: e0 only, C: e2 only. Returns (A, B, C). */
    private fun seed(): Triple<FSFile, FSFile, FSFile> {
        val a = saveFile("a.txt"); val b = saveFile("b.txt"); val c = saveFile("c.txt")
        addEmbeddedChunk(a, 0, vec(0 to 1f)); addEmbeddedChunk(a, 1, vec(1 to 1f))
        addEmbeddedChunk(b, 0, vec(0 to 1f))
        addEmbeddedChunk(c, 0, vec(2 to 1f))
        // a file with an un-embedded chunk only must stay without a document embedding
        val d = saveFile("d.txt")
        contentChunkRepository.save(ContentChunk().apply { concept = d; text = "x"; chunkNumber = 0 })
        return Triple(a, b, c)
    }

    @Test
    fun `aggregation is the L2-normalized mean of chunk embeddings and is idempotent`() {
        val (a, b, c) = seed()

        val first = fileEmbeddingService.aggregateStale(100)
        assertThat(first).containsExactlyInAnyOrder(a.id, b.id, c.id)

        val av = docEmbedding(a.id!!)!!
        val expected = (1.0 / Math.sqrt(2.0))
        assertThat(av[0].toDouble()).isCloseTo(expected, eps)
        assertThat(av[1].toDouble()).isCloseTo(expected, eps)
        assertThat(av.sumOf { it.toDouble() * it }).isCloseTo(1.0, eps)
        assertThat(docEmbedding(b.id!!)!![0].toDouble()).isCloseTo(1.0, eps)

        // un-embedded-chunk file has no document embedding
        assertThat(fsFileRepository.countWithDocumentEmbedding()).isEqualTo(3L)

        // idempotent: nothing stale on re-run
        assertThat(fileEmbeddingService.aggregateStale(100)).isEmpty()
    }

    @Test
    fun `keyset paging walks every stale file once with a page size of one`() {
        val (a, b, c) = seed()
        val seen = mutableListOf<Long>()
        var cursor = 0L
        while (true) {
            val page = fileEmbeddingService.aggregateStalePage(cursor, 1)
            cursor = page.lastScannedId ?: break
            seen += page.recomputed
        }
        assertThat(seen).containsExactly(a.id, b.id, c.id)
        assertThat(fileEmbeddingService.aggregateStalePage(0L, 100).lastScannedId).isNull()
    }

    @Test
    fun `a file is recomputed when a chunk embedding is added or refreshed`() {
        val (_, b, _) = seed()
        fileEmbeddingService.aggregateStale(100)
        assertThat(docEmbedding(b.id!!)!![2].toDouble()).isCloseTo(0.0, eps)

        addEmbeddedChunk(b, 1, vec(2 to 1f), OffsetDateTime.now().plusMinutes(1))
        assertThat(fileEmbeddingService.aggregateStale(100)).containsExactly(b.id)
        val bv = docEmbedding(b.id!!)!!
        assertThat(bv[0].toDouble()).isCloseTo(1.0 / Math.sqrt(2.0), eps)
        assertThat(bv[2].toDouble()).isCloseTo(1.0 / Math.sqrt(2.0), eps)
        assertThat(fileEmbeddingService.aggregateStale(100)).isEmpty()
    }

    @Test
    fun `document embedding is cleared when no embedded chunks remain`() {
        val (_, b, _) = seed()
        fileEmbeddingService.aggregateStale(100)
        jdbc.update("UPDATE content_chunks SET embedding = NULL WHERE concept_id = ?", b.id)
        assertThat(fileEmbeddingService.clearOrphans()).isEqualTo(1)
        assertThat(docEmbedding(b.id!!)).isNull()
    }

    @Test
    fun `semantic files endpoint ranks by cosine distance and similar-files excludes the source`() {
        val (a, b, c) = seed()
        fileEmbeddingService.aggregateStale(100)

        // query direction = e0 + small e1: closest to B (e0), then A (e0+e1), then C (e2)
        Mockito.`when`(embeddingService.embed(Mockito.anyString()))
            .thenReturn(EmbeddingResult(vec(0 to 1f, 1 to 0.2f), "test-model"))

        val ids = getJson("/api/search/semantic/files?q=anything&limit=10")
            .read<List<Int>>("$[*].fileId").map { it.toLong() }
        assertThat(ids).containsExactly(b.id, a.id, c.id)

        // similar to B: A (cos 0.707) before C (orthogonal); B itself excluded
        val similar = getJson("/api/search/semantic/similar-files/${b.id}")
        assertThat(similar.read<List<Int>>("$[*].fileId").map { it.toLong() }).containsExactly(a.id, c.id)
        val sims = similar.read<List<Double>>("$[*].similarity")
        assertThat(sims[0]).isGreaterThan(sims[1])

        // a file without a document embedding yields an empty list, not an error
        val noEmb = fsFileRepository.findAll().first { it.label == "d.txt" }
        assertThat(getJson("/api/search/semantic/similar-files/${noEmb.id}").read<List<Any>>("$")).isEmpty()
    }
}
