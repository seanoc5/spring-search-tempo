package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.SpringSearchTempoApplication
import com.oconeco.spring_search_tempo.base.config.BaseIT
import com.oconeco.spring_search_tempo.base.domain.AnalysisStatus
import com.oconeco.spring_search_tempo.base.domain.ContentChunk
import com.oconeco.spring_search_tempo.base.domain.FSFile
import com.oconeco.spring_search_tempo.base.domain.Status
import com.oconeco.spring_search_tempo.base.model.SearchFilterDTO
import com.oconeco.spring_search_tempo.base.repos.ContentChunkRepository
import com.oconeco.spring_search_tempo.base.repos.FSFileRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate

/**
 * Issue #209: opt-in query expansion with embeddings.
 *
 * Acceptance: with `expand=true` a query returns a document that contains a related term but not
 * the query term; with expansion off it does not. Also prints search latency with and without
 * expansion over a fixture corpus (see docs/guides/query-expansion.md for recorded numbers).
 *
 * The embedding service is a deterministic stub (word -> hand-made vector), so no Ollama is
 * needed. The expansion and search services are wired by hand over the real DB, deliberately
 * without @MockitoBean, to avoid one more cached Spring context on the shared Testcontainers
 * Postgres (same approach as FileEmbeddingIT).
 */
@SpringBootTest(classes = [SpringSearchTempoApplication::class])
@DisplayName("Query expansion with embeddings (issue #209)")
class QueryExpansionIT : BaseIT() {

    @Autowired lateinit var fsFileRepository: FSFileRepository
    @Autowired lateinit var contentChunkRepository: ContentChunkRepository
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var entityManager: EntityManager

    private val dims = 1024

    private fun vec(vararg comps: Pair<Int, Float>): FloatArray =
        FloatArray(dims).also { v -> comps.forEach { (i, x) -> v[i] = x } }

    /** Hand-made geometry: car ~ automobile (distance 0), vehicle (0.2); banana is orthogonal (1.0). */
    private class StubEmbeddingService(private val vectors: Map<String, FloatArray>) : EmbeddingService {
        var down = false
        override fun embed(text: String): EmbeddingResult {
            if (down) throw EmbeddingUnavailableException("stub embedding service is down")
            val v = vectors[text.trim().lowercase()]
                ?: FloatArray(1024).also { it[100 + (text.hashCode() and 0x7fffffff) % 800] = 1f }
            return EmbeddingResult(v, "stub-model")
        }
        override fun isAvailable() = !down
        override fun getModelName() = "stub-model"
        override fun checkGpuStatus() = GpuStatus(gpuAvailable = false)
    }

    private val stub by lazy {
        StubEmbeddingService(
            mapOf(
                "car" to vec(0 to 1f),
                "automobile" to vec(0 to 1f),
                "vehicle" to vec(0 to 0.8f, 1 to 0.6f),
                "banana" to vec(5 to 1f),
                "rare" to vec(0 to 1f)
            )
        )
    }
    private val expansion by lazy {
        QueryExpansionServiceImpl(stub, jdbc, defaultK = 5, maxK = 20, maxDistance = 0.5, minDocFreq = 2, defaultMaxNewTerms = 100)
    }
    private val search by lazy { FullTextSearchServiceImpl(entityManager, 35, expansion, 0.3) }

    private fun saveFile(name: String, body: String): FSFile = fsFileRepository.save(FSFile().apply {
        uri = "/it/issue-209/$name"
        label = name
        bodyText = body
        status = Status.CURRENT
        analysisStatus = AnalysisStatus.ANALYZE
        version = 0L
    })

    private fun addChunk(file: FSFile, n: Int, nouns: String) {
        contentChunkRepository.save(ContentChunk().apply {
            concept = file; text = "zzz"; chunkNumber = n; chunkType = "Paragraph"; this.nouns = nouns
        })
    }

    /** Returns (fileWithRelatedTermOnly, fileWithQueryTerm, unrelatedFile). */
    private fun seed(): Triple<FSFile, FSFile, FSFile> {
        val auto = saveFile("doc-auto.txt", "The automobile was parked outside the garage.")
        val car = saveFile("doc-car.txt", "A red car drove past the garage.")
        val fruit = saveFile("doc-fruit.txt", "Bananas are a yellow fruit.")
        // Vocabulary source: automobile/vehicle/banana in 2 chunks each; "rare" in only 1 (below min doc freq).
        addChunk(auto, 0, "automobile,vehicle,banana")
        addChunk(auto, 1, "Automobile,vehicle,banana,rare")
        return Triple(auto, car, fruit)
    }

    private fun fileFilter(q: String, terms: List<String> = emptyList()) =
        SearchFilterDTO(query = q, contentTypes = setOf(ContentType.FILE), expansionTerms = terms)

    private fun uris(filter: SearchFilterDTO): List<String> =
        search.searchWithFilters(filter, PageRequest.of(0, 50)).content.map { it.label }

    /** The UI/REST flow: expand (embed + KNN) first, then search with the terms. */
    private fun searchExpanded(q: String): Pair<ExpansionResult, List<String>> {
        val ex = search.expandQuery(q)
        return ex to uris(fileFilter(q, ex.terms))
    }

    @Test
    fun `vocabulary refresh embeds frequent nouns once and is idempotent`() {
        seed()
        val first = expansion.refreshVocabulary()
        assertThat(first.added).isEqualTo(3) // automobile, vehicle, banana (not 'rare': doc freq 1)
        assertThat(jdbc.queryForList("SELECT term FROM search_term_vocab ORDER BY term", String::class.java))
            .containsExactly("automobile", "banana", "vehicle")

        val second = expansion.refreshVocabulary()
        assertThat(second.candidates).isZero()
        assertThat(second.added).isZero()
    }

    @Test
    fun `expand=true finds a document with a related term but not the query term, expand=false does not`() {
        val (auto, car, _) = seed()
        expansion.refreshVocabulary()

        // expand=false: only the document containing the literal query term
        assertThat(uris(fileFilter("car"))).containsExactly(car.label)

        // expand=true: also the related-term document, ranked below the literal match, never the unrelated one
        val (ex, expandedHits) = searchExpanded("car")
        assertThat(ex.terms).containsExactly("automobile", "vehicle") // banana is too far; 'car' itself excluded
        assertThat(expandedHits).containsExactly(car.label, auto.label)
    }

    @Test
    fun `searchAll with expansion terms matches the related document and plain searchAll does not`() {
        val (auto, car, _) = seed()
        expansion.refreshVocabulary()

        val plain = search.searchAll("car", PageRequest.of(0, 50)).content.filter { it.sourceTable == "fs_file" }
        assertThat(plain.map { it.label }).containsExactly(car.label)

        val expanded = search.searchAll("car", PageRequest.of(0, 50), search.expandQuery("car").terms)
            .content.filter { it.sourceTable == "fs_file" }
        assertThat(expanded.map { it.label }).containsExactly(car.label, auto.label)
        assertThat(expanded[0].rank).isGreaterThan(expanded[1].rank)
        assertThat(expanded[1].snippet).contains("<mark>automobile</mark>") // expansion terms are highlighted
    }

    @Test
    fun `expansion degrades to plain search when embeddings are unavailable or the vocabulary is empty`() {
        val (_, car, _) = seed()

        // vocabulary not built yet
        val (empty, hits) = searchExpanded("car")
        assertThat(empty.terms).isEmpty()
        assertThat(empty.note).isNotBlank()
        assertThat(hits).containsExactly(car.label)

        // embedding service down
        expansion.refreshVocabulary()
        stub.down = true
        try {
            val (down, downHits) = searchExpanded("car")
            assertThat(down.terms).isEmpty()
            assertThat(down.note).contains("unavailable")
            assertThat(downHits).containsExactly(car.label)
        } finally {
            stub.down = false
        }
    }

    @Test
    fun `queries using NOT are never expanded so exclusions keep their meaning`() {
        val (auto, car, _) = seed()
        expansion.refreshVocabulary()

        val ex = search.expandQuery("car & !banana")
        assertThat(ex.terms).isEmpty()
        assertThat(ex.note).contains("NOT")
        // even if a caller passes terms anyway, the search ignores them for a NOT query
        assertThat(uris(fileFilter("car & !banana", listOf("automobile")))).containsExactly(car.label)
        assertThat(uris(fileFilter("car & !banana", listOf("automobile")))).doesNotContain(auto.label)
    }

    @Test
    fun `unsafe expansion terms are ignored instead of altering the tsquery`() {
        val (auto, car, fruit) = seed()
        val hits = uris(fileFilter("car", listOf("x' | banana", "!car", "automobile")))
        assertThat(hits).containsExactly(car.label, auto.label)
        assertThat(hits).doesNotContain(fruit.label)
    }

    @Test
    fun `latency with and without expansion on a fixture corpus`() {
        seed()
        // ~600 filler files so the numbers are not dominated by an empty table
        val words = listOf("alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel", "india", "juliet")
        val rnd = java.util.Random(209)
        fsFileRepository.saveAll((1..600).map { i ->
            FSFile().apply {
                uri = "/it/issue-209/filler-$i"; label = "filler-$i"
                bodyText = (1..60).joinToString(" ") { words[rnd.nextInt(words.size)] } + if (i % 50 == 0) " car" else ""
                status = Status.CURRENT; analysisStatus = AnalysisStatus.ANALYZE; version = 0L
            }
        })
        expansion.refreshVocabulary()

        fun median(runs: Int, block: () -> Unit): Double {
            repeat(10) { block() } // warm-up
            val ms = (1..runs).map { val t = System.nanoTime(); block(); (System.nanoTime() - t) / 1e6 }.sorted()
            return ms[ms.size / 2]
        }

        val plain = median(50) { uris(fileFilter("car")) }
        val expandedSearchOnly = run {
            val terms = search.expandQuery("car").terms
            median(50) { uris(fileFilter("car", terms)) }
        }
        val expandKnn = median(50) { search.expandQuery("car") }
        println(
            "QUERY-EXPANSION-LATENCY corpus=${fsFileRepository.count()} files, median of 50 runs (stub embedding, " +
                "so embedding-call time is excluded): plain=%.1f ms, expanded search=%.1f ms, vocabulary KNN lookup=%.1f ms"
                    .format(plain, expandedSearchOnly, expandKnn)
        )
        assertThat(uris(fileFilter("car"))).hasSize(13) // 12 fillers with " car" + doc-car
        assertThat(uris(fileFilter("car", search.expandQuery("car").terms))).hasSize(14) // + doc-auto
    }
}
