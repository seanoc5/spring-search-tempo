package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.base.service.ChromeFixtures.HistoryRow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path


/** Unit tests for [ChromeDataService] against the fixture Bookmarks JSON and a synthetic History DB. */
class ChromeDataServiceTest {

    @TempDir
    lateinit var tempDir: Path

    private val service = ChromeDataService()

    @Test
    fun `readBookmarks returns every url with GUID and folder hierarchy`() {
        val bookmarks = service.readBookmarks(ChromeFixtures.copyBookmarks(tempDir.resolve("Default")))

        assertThat(bookmarks.associate { it.guid to it.folderPath }).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "guid-kotlin" to "Bookmarks bar",
                "guid-spring" to "Bookmarks bar/Dev",
                "guid-deep" to "Bookmarks bar/Dev/Nested",
                "guid-hn" to "Other bookmarks"
            )
        )
        val kotlin = bookmarks.single { it.guid == "guid-kotlin" }
        assertThat(kotlin.url).isEqualTo("https://kotlinlang.org/")
        assertThat(kotlin.title).isEqualTo("Kotlin Programming Language")
        assertThat(kotlin.dateAdded).isNotNull()
    }

    @Test
    fun `readBookmarks skips javascript bookmarklets and tolerates a missing file`() {
        val bookmarks = service.readBookmarks(ChromeFixtures.copyBookmarks(tempDir.resolve("Default")))
        assertThat(bookmarks.map { it.url }).noneMatch { it.startsWith("javascript:") }

        assertThat(service.readBookmarks(tempDir.resolve("nope/Bookmarks"))).isEmpty()
    }

    @Test
    fun `webKit timestamps convert to the right instant`() {
        // 13_350_000_000_000_000 µs since 1601 -> 2023-... ; 1970-01-01 is the WebKit offset itself.
        assertThat(ChromeDataService.webKitToOffsetDateTime(ChromeDataService.WEBKIT_TO_UNIX_OFFSET_MICROS)!!.toEpochSecond())
            .isZero()
        assertThat(ChromeDataService.webKitToOffsetDateTime(0)).isNull()
        assertThat(ChromeDataService.webKitToOffsetDateTime(null)).isNull()
        assertThat(ChromeDataService.webKitToUnixMicros(ChromeDataService.unixMicrosToWebKit(123_456L)))
            .isEqualTo(123_456L)
    }

    @Test
    fun `readHistory returns visited http rows only and reports unix-micros watermark`() {
        val db = ChromeFixtures.buildHistory(tempDir.resolve("Default"), ChromeFixtures.standardHistory())

        val history = service.readHistory(db)

        assertThat(history.map { it.url })
            .containsExactlyInAnyOrder("https://example.com/a", "https://example.com/b", "https://kotlinlang.org/")
        val a = history.single { it.urlId == 1L }
        assertThat(a.visitCount).isEqualTo(5)
        assertThat(a.title).isEqualTo("A")
        // watermark unit is Unix-epoch microseconds, i.e. within the last few days of "now"
        assertThat(a.lastVisitUnixMicros / 1000)
            .isBetween(System.currentTimeMillis() - 3 * 86_400_000L, System.currentTimeMillis())
    }

    @Test
    fun `readHistory applies the watermark and retention cutoff`() {
        val rows = listOf(
            HistoryRow(1, "https://old.example/", "old", lastVisitWebKit = ChromeFixtures.webKitNow(daysAgo = 400)),
            HistoryRow(2, "https://mid.example/", "mid", lastVisitWebKit = ChromeFixtures.webKitNow(daysAgo = 10)),
            HistoryRow(3, "https://new.example/", "new", lastVisitWebKit = ChromeFixtures.webKitNow(daysAgo = 1))
        )
        val db = ChromeFixtures.buildHistory(tempDir.resolve("Default"), rows)

        assertThat(service.readHistory(db, retentionDays = 365).map { it.url })
            .containsExactlyInAnyOrder("https://mid.example/", "https://new.example/")

        val watermark = service.readHistory(db).single { it.urlId == 2L }.lastVisitUnixMicros
        assertThat(service.readHistory(db, sinceVisitUnixMicros = watermark).map { it.url })
            .containsExactly("https://new.example/")
    }

    @Test
    fun `readHistory reads a copy and leaves the source and temp dirs clean`() {
        val db = ChromeFixtures.buildHistory(tempDir.resolve("Default"), ChromeFixtures.standardHistory())
        val sizeBefore = Files.size(db)

        service.readHistory(db)

        assertThat(Files.size(db)).isEqualTo(sizeBefore)
        assertThat(service.readHistory(tempDir.resolve("missing/History"))).isEmpty()
    }

    @Test
    fun `only Bookmarks and History are ever read from the profile`() {
        val profile = tempDir.resolve("Default")
        ChromeFixtures.copyBookmarks(profile)
        val db = ChromeFixtures.buildHistory(profile, ChromeFixtures.standardHistory())
        // Sensitive siblings: unreadable garbage; reading them would throw.
        listOf("Login Data", "Cookies", "Web Data").forEach { Files.writeString(profile.resolve(it), "not a database") }

        assertThat(service.readBookmarks(profile.resolve("Bookmarks"))).isNotEmpty()
        assertThat(service.readHistory(db)).isNotEmpty()
    }
}
