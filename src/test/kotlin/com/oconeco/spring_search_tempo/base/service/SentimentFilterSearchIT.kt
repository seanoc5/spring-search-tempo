package com.oconeco.spring_search_tempo.base.service

import com.jayway.jsonpath.JsonPath
import com.oconeco.spring_search_tempo.SpringSearchTempoApplication
import com.oconeco.spring_search_tempo.base.config.BaseIT
import com.oconeco.spring_search_tempo.base.domain.AnalysisStatus
import com.oconeco.spring_search_tempo.base.domain.ContentChunk
import com.oconeco.spring_search_tempo.base.domain.EmailMessage
import com.oconeco.spring_search_tempo.base.domain.FSFile
import com.oconeco.spring_search_tempo.base.domain.Status
import com.oconeco.spring_search_tempo.base.model.SearchFilterDTO
import com.oconeco.spring_search_tempo.base.repos.ContentChunkRepository
import com.oconeco.spring_search_tempo.base.repos.EmailMessageRepository
import com.oconeco.spring_search_tempo.base.repos.FSFileRepository
import com.oconeco.spring_search_tempo.web.rest.SearchResource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.data.domain.PageRequest
import org.springframework.data.web.PageableHandlerMethodArgumentResolver
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/**
 * Issue #208: the `sentiment` filter on full-text search narrows results at chunk level
 * (service and REST), and omitting it changes nothing.
 *
 * Fixture, every file/chunk mentions "zebrafish":
 * - alpha:   one POSITIVE chunk
 * - beta:    one NEGATIVE chunk
 * - gamma:   one NEUTRAL chunk
 * - delta:   two chunks, POSITIVE and NEGATIVE (a file matches if ANY chunk matches, once)
 * - epsilon: no chunks at all (matches only when no sentiment filter is given)
 * - one email whose body mentions zebrafish, with one NEGATIVE chunk (the all-content REST search
 *   never covers emails, so it must not start returning them just because a sentiment is given)
 *
 * No `@Transactional` and no RANDOM_PORT, deliberately: the REST layer is a standalone MockMvc
 * over the real service, so it sees committed rows without adding another Spring context to the
 * shared Testcontainers Postgres.
 */
@SpringBootTest(classes = [SpringSearchTempoApplication::class])
@DisplayName("Sentiment filter on full-text search (issue #208)")
class SentimentFilterSearchIT : BaseIT() {

    @Autowired lateinit var fsFileRepository: FSFileRepository
    @Autowired lateinit var contentChunkRepository: ContentChunkRepository
    @Autowired lateinit var emailMessageRepository: EmailMessageRepository
    @Autowired lateinit var searchService: FullTextSearchService

    private val mockMvc by lazy {
        MockMvcBuilders.standaloneSetup(
            SearchResource(
                searchService,
                Mockito.mock(SemanticSearchService::class.java),
                Mockito.mock(HybridSearchService::class.java),
                Mockito.mock(SearchSuggestionService::class.java),
                Mockito.mock(SearchStatsService::class.java)
            )
        ).setCustomArgumentResolvers(PageableHandlerMethodArgumentResolver()).build()
    }

    private val page = PageRequest.of(0, 50)
    private val fileAndChunk = setOf(ContentType.FILE, ContentType.CHUNK)
    private val allButBookmarks = ContentType.entries.toSet() - ContentType.BOOKMARK

    private lateinit var files: Map<String, FSFile>

    @BeforeEach
    fun seed() {
        files = listOf("alpha", "beta", "gamma", "delta", "epsilon").associateWith { name ->
            fsFileRepository.save(FSFile().apply {
                uri = "/it/issue-208/$name.txt"
                label = "$name.txt"
                bodyText = "zebrafish $name"
                status = Status.CURRENT
                analysisStatus = AnalysisStatus.ANALYZE
                version = 0L
            })
        }
        chunk("alpha", 0, "POSITIVE")
        chunk("beta", 0, "NEGATIVE")
        chunk("gamma", 0, "NEUTRAL")
        chunk("delta", 0, "POSITIVE")
        chunk("delta", 1, "NEGATIVE")

        val email = emailMessageRepository.save(EmailMessage().apply {
            uri = "/it/issue-208/email-1"
            label = "zebrafish email"
            messageId = "<issue-208@test>"
            subject = "zebrafish email"
            bodyText = "zebrafish email body"
            status = Status.CURRENT
            version = 0L
        })
        contentChunkRepository.save(ContentChunk().apply {
            emailMessage = email
            chunkNumber = 0
            chunkType = "Paragraph"
            text = "zebrafish email chunk"
            sentiment = "NEGATIVE"
            sentimentScore = 0.5
        })
    }

    private fun chunk(file: String, n: Int, sentiment: String) {
        contentChunkRepository.save(ContentChunk().apply {
            concept = files.getValue(file)
            chunkNumber = n
            chunkType = "Paragraph"
            text = "zebrafish $file chunk $n"
            this.sentiment = sentiment
            sentimentScore = 0.5
        })
    }

    private fun search(types: Set<ContentType>, sentiments: Set<String>?) =
        searchService.searchWithFilters(
            SearchFilterDTO(query = "zebrafish", contentTypes = types, sentiments = sentiments), page
        ).content

    private fun List<SearchResult>.fileLabels() =
        filter { it.sourceTable == "fs_file" }.map { it.label }.sorted()

    private fun List<SearchResult>.chunkCount() = count { it.sourceTable == "content_chunks" }

    private fun getJson(url: String) =
        JsonPath.parse(mockMvc.perform(get(url)).andExpect(status().isOk).andReturn().response.contentAsString)

    // ---- service: omitting the filter changes nothing

    @Test
    fun `omitted, empty or unrecognised sentiment returns everything`() {
        val baseline = search(fileAndChunk, null)
        assertThat(baseline.fileLabels())
            .containsExactly("alpha.txt", "beta.txt", "delta.txt", "epsilon.txt", "gamma.txt")
        assertThat(baseline.chunkCount()).isEqualTo(6) // 5 file chunks + 1 email chunk

        for (noFilter in listOf(emptySet(), setOf("bogus"), setOf(" "))) {
            val results = search(fileAndChunk, noFilter)
            assertThat(results.map { it.sourceTable to it.id }.toSet())
                .describedAs("sentiments=%s", noFilter)
                .isEqualTo(baseline.map { it.sourceTable to it.id }.toSet())
        }
    }

    // ---- service: narrowing

    @Test
    fun `single sentiment keeps only files and chunks with a matching chunk`() {
        val results = search(fileAndChunk, setOf("NEGATIVE"))

        assertThat(results.fileLabels()).containsExactly("beta.txt", "delta.txt")
        assertThat(results.chunkCount()).isEqualTo(3) // beta, delta #1, the email chunk
        assertThat(results.filter { it.sourceTable == "content_chunks" }.map { it.sentiment }).containsOnly("NEGATIVE")
    }

    @Test
    fun `several sentiments are OR-ed, case-insensitive, and a file with two matching chunks appears once`() {
        val results = search(fileAndChunk, setOf("positive", "Neutral"))

        assertThat(results.fileLabels()).containsExactly("alpha.txt", "delta.txt", "gamma.txt")
        assertThat(results.chunkCount()).isEqualTo(3)

        val all = search(fileAndChunk, setOf("POSITIVE", "NEGATIVE", "NEUTRAL"))
        assertThat(all.fileLabels()).containsExactly("alpha.txt", "beta.txt", "delta.txt", "gamma.txt")
        assertThat(all.fileLabels()).doesNotHaveDuplicates()
    }

    @Test
    fun `files-only search is filtered through the file's chunks, and the page total agrees`() {
        val filter = SearchFilterDTO(
            query = "zebrafish", contentTypes = setOf(ContentType.FILE), sentiments = setOf("NEUTRAL")
        )
        val result = searchService.searchWithFilters(filter, page)

        assertThat(result.content.map { it.label }).containsExactly("gamma.txt")
        assertThat(result.totalElements).isEqualTo(1)
    }

    @Test
    fun `filter works with every source type selected and drops bookmarks`() {
        // Exercises the email and OneDrive branches' SQL too. 2 files + 1 email + 3 chunks.
        val negative = search(allButBookmarks, setOf("NEGATIVE"))
        assertThat(negative).hasSize(6)
        assertThat(negative.count { it.sourceTable == "email_message" }).isEqualTo(1)

        val withBookmarks = searchService.searchWithFilters(
            SearchFilterDTO(query = "zebrafish", sentiments = setOf("NEGATIVE")), page
        )
        assertThat(withBookmarks.totalElements).isEqualTo(6)

        val bookmarkOnly = searchService.searchWithFilters(
            SearchFilterDTO(
                query = "zebrafish", contentTypes = setOf(ContentType.BOOKMARK), sentiments = setOf("NEGATIVE")
            ), page
        )
        assertThat(bookmarkOnly.totalElements).isZero()
    }

    @Test
    fun `emails match through their own chunks`() {
        val emailOnly = setOf(ContentType.EMAIL)
        assertThat(search(emailOnly, null)).hasSize(1)
        assertThat(search(emailOnly, setOf("NEGATIVE"))).hasSize(1)
        assertThat(search(emailOnly, setOf("POSITIVE", "NEUTRAL"))).isEmpty()
    }

    @Test
    fun `chunk search narrows by one or more sentiments and ignores a missing one`() {
        assertThat(searchService.searchChunks("zebrafish", null, page).totalElements).isEqualTo(6)
        assertThat(searchService.searchChunks("zebrafish", emptyList(), page).totalElements).isEqualTo(6)
        assertThat(searchService.searchChunks("zebrafish", listOf("negative"), page).content.map { it.sentiment })
            .containsExactly("NEGATIVE", "NEGATIVE", "NEGATIVE")
        assertThat(searchService.searchChunks("zebrafish", listOf("POSITIVE", "NEUTRAL"), page).totalElements)
            .isEqualTo(3)
    }

    // ---- REST

    @Test
    fun `api search without sentiment is unchanged and with sentiment is narrowed`() {
        // 5 files + 6 chunks (incl. the email's), exactly what searchAll returns today.
        // searchAll never lists emails themselves, and the filtered path must not start to.
        val unfiltered = getJson("/api/search?q=zebrafish&size=50")
        assertThat(unfiltered.read<Int>("$.totalElements")).isEqualTo(11)
        assertThat(unfiltered.read<List<Any>>("$.content[?(@.sourceTable=='email_message')]")).isEmpty()

        val negative = getJson("/api/search?q=zebrafish&size=50&sentiment=NEGATIVE")
        assertThat(negative.read<Int>("$.totalElements")).isEqualTo(5) // 2 files + 3 chunks
        assertThat(negative.read<List<Any>>("$.content[?(@.sourceTable=='email_message')]")).isEmpty()
        assertThat(negative.read<List<String>>("$.content[?(@.sourceTable=='fs_file')].label"))
            .containsExactlyInAnyOrder("beta.txt", "delta.txt")

        // repeated and comma-separated forms are equivalent
        assertThat(getJson("/api/search?q=zebrafish&size=50&sentiment=positive&sentiment=neutral")
            .read<Int>("$.totalElements")).isEqualTo(6)
        assertThat(getJson("/api/search?q=zebrafish&size=50&sentiment=positive,neutral")
            .read<Int>("$.totalElements")).isEqualTo(6)

        // an unrecognised value is ignored, i.e. behaves like omitting the parameter
        assertThat(getJson("/api/search?q=zebrafish&size=50&sentiment=bogus").read<Int>("$.totalElements"))
            .isEqualTo(11)
    }

    @Test
    fun `api chunk search accepts repeated sentiment values`() {
        assertThat(getJson("/api/search/chunks?q=zebrafish&size=50").read<Int>("$.totalElements")).isEqualTo(6)

        val json = getJson("/api/search/chunks?q=zebrafish&size=50&sentiment=NEGATIVE&sentiment=NEUTRAL")
        assertThat(json.read<Int>("$.totalElements")).isEqualTo(4) // beta, delta #1, gamma, the email chunk
        assertThat(json.read<List<String>>("$.content[*].sentiment")).containsOnly("NEGATIVE", "NEUTRAL")
    }
}
