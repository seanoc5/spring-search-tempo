package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.SpringSearchTempoApplication
import com.oconeco.spring_search_tempo.base.BrowserProfileService
import com.oconeco.spring_search_tempo.base.config.BaseIT
import com.oconeco.spring_search_tempo.base.domain.BrowserBookmark
import com.oconeco.spring_search_tempo.base.domain.BrowserProfile
import com.oconeco.spring_search_tempo.base.domain.BrowserSourceType
import com.oconeco.spring_search_tempo.base.domain.BrowserType
import com.oconeco.spring_search_tempo.base.repos.BrowserBookmarkRepository
import com.oconeco.spring_search_tempo.base.repos.BrowserProfileRepository
import com.oconeco.spring_search_tempo.batch.bookmarkcrawl.BookmarkImportJobBuilder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.batch.core.BatchStatus
import org.springframework.batch.core.JobParametersBuilder
import org.springframework.batch.core.launch.support.TaskExecutorJobLauncher
import org.springframework.batch.core.repository.JobRepository
import org.springframework.core.task.SyncTaskExecutor
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.TestPropertySource
import java.nio.file.Path


/**
 * Chrome ingestion against a real PostgreSQL: bookmark + history rows land with the
 * CHROME discriminator, re-runs are idempotent, edits refresh in place, and Chrome
 * rows never interfere with Firefox rows that share a URL.
 */
@SpringBootTest(
    classes = [SpringSearchTempoApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
// Test profiles disable history auto-trigger (issue #221); this test asserts the chained sync.
@TestPropertySource(properties = ["app.browser.history.auto-trigger=true"])
class ChromeImportIT : BaseIT() {

    @TempDir
    lateinit var tempDir: Path

    @Autowired private lateinit var chromeData: ChromeDataService
    @Autowired private lateinit var chromeImport: ChromeImportService
    @Autowired private lateinit var chromeProfiles: ChromeProfileService
    @Autowired private lateinit var profileRepo: BrowserProfileRepository
    @Autowired private lateinit var bookmarkRepo: BrowserBookmarkRepository
    @Autowired private lateinit var profileService: BrowserProfileService
    @Autowired private lateinit var bookmarkJobBuilder: BookmarkImportJobBuilder
    @Autowired private lateinit var jobRepository: JobRepository

    // The app's launcher is async (see BatchTaskExecutorConfig); run the bookmark job synchronously.
    // The history job it chains still goes through the async launcher, so tests wait for it.
    private val syncLauncher: TaskExecutorJobLauncher by lazy {
        TaskExecutorJobLauncher().apply {
            setJobRepository(jobRepository)
            setTaskExecutor(SyncTaskExecutor())
            afterPropertiesSet()
        }
    }

    private fun newProfile(type: BrowserType = BrowserType.CHROME, name: String = "Default"): BrowserProfile =
        profileRepo.save(BrowserProfile().apply {
            uri = "test:profile:${type}:$name:${System.nanoTime()}"
            label = "$type $name"
            browserType = type
            profileName = name
            profilePath = tempDir.resolve(name).toString()
        })

    private fun chromeRows(profile: BrowserProfile) =
        bookmarkRepo.findAll().filter { it.browserProfile?.id == profile.id }

    @Test
    fun `bookmarks ingest with folders and re-run creates no duplicates`() {
        val profile = newProfile()
        val items = chromeData.readBookmarks(ChromeFixtures.copyBookmarks(tempDir.resolve("Default")))

        val first = chromeImport.upsertBookmarks(profile.id!!, items)
        assertThat(first).isEqualTo(ChromeImportService.UpsertStats(created = 4, updated = 0, unchanged = 0))

        val rows = chromeRows(profile)
        assertThat(rows).hasSize(4)
        assertThat(rows).allMatch { it.sourceType == BrowserSourceType.BOOKMARK }
        assertThat(rows.single { it.url == "https://deep.example/page" }.folderPath)
            .isEqualTo("Bookmarks bar/Dev/Nested")
        assertThat(rows.map { it.uri }).contains(ChromeImportService.bookmarkUri(profile.id!!, "guid-spring"))

        val second = chromeImport.upsertBookmarks(profile.id!!, items)
        assertThat(second).isEqualTo(ChromeImportService.UpsertStats(created = 0, updated = 0, unchanged = 4))
        assertThat(chromeRows(profile)).hasSize(4)
    }

    @Test
    fun `renamed and moved bookmarks refresh in place`() {
        val profile = newProfile()
        val items = chromeData.readBookmarks(ChromeFixtures.copyBookmarks(tempDir.resolve("Default")))
        chromeImport.upsertBookmarks(profile.id!!, items)
        val idBefore = bookmarkRepo.findByUri(ChromeImportService.bookmarkUri(profile.id!!, "guid-hn"))!!.id

        val edited = items.map {
            if (it.guid == "guid-hn") it.copy(title = "HN renamed", folderPath = "Bookmarks bar/News") else it
        }
        val stats = chromeImport.upsertBookmarks(profile.id!!, edited)

        assertThat(stats).isEqualTo(ChromeImportService.UpsertStats(created = 0, updated = 1, unchanged = 3))
        val row = bookmarkRepo.findByUri(ChromeImportService.bookmarkUri(profile.id!!, "guid-hn"))!!
        assertThat(row.id).isEqualTo(idBefore)
        assertThat(row.title).isEqualTo("HN renamed")
        assertThat(row.folderPath).isEqualTo("Bookmarks bar/News")
        assertThat(chromeRows(profile)).hasSize(4)
    }

    @Test
    fun `history ingests, is idempotent, and refreshes visit counts in place`() {
        val profile = newProfile()
        val db = ChromeFixtures.buildHistory(tempDir.resolve("Default"), ChromeFixtures.standardHistory())
        val items = chromeData.readHistory(db)

        val first = chromeImport.upsertHistory(profile.id!!, items)
        assertThat(first.created).isEqualTo(3)
        assertThat(chromeRows(profile)).allMatch { it.sourceType == BrowserSourceType.HISTORY }

        assertThat(chromeImport.upsertHistory(profile.id!!, items))
            .isEqualTo(ChromeImportService.UpsertStats(created = 0, updated = 0, unchanged = 3))

        val bumped = items.map { if (it.urlId == 1L) it.copy(visitCount = 50) else it }
        val third = chromeImport.upsertHistory(profile.id!!, bumped)
        assertThat(third).isEqualTo(ChromeImportService.UpsertStats(created = 0, updated = 1, unchanged = 2))
        assertThat(bookmarkRepo.findByUri(ChromeImportService.historyUri(profile.id!!, 1))!!.visitCount).isEqualTo(50)
        assertThat(chromeRows(profile)).hasSize(3)
    }

    @Test
    fun `bookmarking a visited url promotes the history row instead of duplicating it`() {
        val profile = newProfile()
        val profileDir = tempDir.resolve("Default")
        val db = ChromeFixtures.buildHistory(profileDir, ChromeFixtures.standardHistory())
        chromeImport.upsertHistory(profile.id!!, chromeData.readHistory(db))
        val historyRowId = bookmarkRepo.findByUri(ChromeImportService.historyUri(profile.id!!, 3))!!.id

        chromeImport.upsertBookmarks(profile.id!!, chromeData.readBookmarks(ChromeFixtures.copyBookmarks(profileDir)))

        val promoted = bookmarkRepo.findByUri(ChromeImportService.bookmarkUri(profile.id!!, "guid-kotlin"))!!
        assertThat(promoted.id).isEqualTo(historyRowId)
        assertThat(promoted.sourceType).isEqualTo(BrowserSourceType.BOOKMARK)
        assertThat(promoted.visitCount).isEqualTo(9)   // visit data from history is kept
        assertThat(chromeRows(profile).filter { it.url == "https://kotlinlang.org/" }).hasSize(1)

        // A later history sync refreshes the bookmark's visit data without re-adding a history row.
        chromeImport.upsertHistory(profile.id!!, chromeData.readHistory(db).map { it.copy(visitCount = 10) })
        assertThat(chromeRows(profile).filter { it.url == "https://kotlinlang.org/" }).hasSize(1)
        assertThat(bookmarkRepo.findById(historyRowId!!).get().visitCount).isEqualTo(10)
    }

    @Test
    fun `chrome and firefox rows with the same url stay independent`() {
        val firefox = newProfile(BrowserType.FIREFOX, "ff")
        bookmarkRepo.save(BrowserBookmark().apply {
            uri = "firefox:bookmark:1"; url = "https://kotlinlang.org/"; label = "ff"; browserProfile = firefox
        })
        val chrome = newProfile()

        chromeImport.upsertBookmarks(chrome.id!!, chromeData.readBookmarks(ChromeFixtures.copyBookmarks(tempDir.resolve("Default"))))

        assertThat(bookmarkRepo.existsByUrlAndBrowserType("https://kotlinlang.org/", BrowserType.FIREFOX)).isTrue()
        assertThat(bookmarkRepo.findAllByUrlAndBrowserType("https://kotlinlang.org/", BrowserType.FIREFOX)).hasSize(1)
        assertThat(bookmarkRepo.findAllByUrlAndBrowserType("https://kotlinlang.org/", BrowserType.CHROME)).hasSize(1)
        assertThat(chromeRows(firefox)).hasSize(1)
    }

    @Test
    fun `registerProfiles is idempotent and keeps an operator's disabled flag`() {
        val userData = tempDir.resolve("chromium")
        ChromeFixtures.copyBookmarks(userData.resolve("Default"))
        ChromeFixtures.buildHistory(userData.resolve("Default"), emptyList())
        val discovered = chromeProfiles.discoverProfilesIn("chromium", userData)

        assertThat(chromeProfiles.registerProfiles(discovered)).isEqualTo(1)
        val row = profileRepo.findByBrowserType(BrowserType.CHROME).single()
        assertThat(row.profileName).isEqualTo("chromium/Default")
        assertThat(row.placesDbPath).endsWith("Default/History")
        row.enabled = false
        profileRepo.save(row)

        assertThat(chromeProfiles.registerProfiles(discovered)).isZero()
        assertThat(profileRepo.findByBrowserType(BrowserType.CHROME).single().enabled).isFalse()
    }

    @Test
    fun `bookmark job then chained history job ingest a profile end to end and re-run cleanly`() {
        val profileDir = tempDir.resolve("Default")
        ChromeFixtures.copyBookmarks(profileDir)
        val history = ChromeFixtures.buildHistory(profileDir, ChromeFixtures.standardHistory())
        val profile = newProfile()
        profile.placesDbPath = history.toString()
        profile.profilePath = profileDir.toString()
        profileRepo.save(profile)

        fun run(): BatchStatus {
            val dto = profileService.get(profile.id!!)
            val job = bookmarkJobBuilder.buildJob(dto)
            val params = JobParametersBuilder()
                .addString("profileId", profile.id.toString())
                .addLong("timestamp", System.nanoTime())
                .toJobParameters()
            return syncLauncher.run(job, params).status
        }

        fun awaitHistorySync(previous: java.time.OffsetDateTime?) {
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline) {
                val at = profileRepo.findById(profile.id!!).get().lastHistorySyncAt
                if (at != null && (previous == null || at.isAfter(previous))) return
                Thread.sleep(200)
            }
            error("chained history job did not finish within 30s")
        }

        assertThat(run()).isEqualTo(BatchStatus.COMPLETED)
        awaitHistorySync(null)
        // 4 bookmarks; history adds example.com/a and /b (kotlinlang is already a bookmark)
        assertThat(chromeRows(profile)).hasSize(6)
        assertThat(chromeRows(profile).count { it.sourceType == BrowserSourceType.BOOKMARK }).isEqualTo(4)
        val afterFirst = profileRepo.findById(profile.id!!).get()
        assertThat(afterFirst.lastHistoryVisitPrTime).isNotNull()

        assertThat(run()).isEqualTo(BatchStatus.COMPLETED)
        awaitHistorySync(afterFirst.lastHistorySyncAt)
        assertThat(chromeRows(profile)).hasSize(6)
    }
}
