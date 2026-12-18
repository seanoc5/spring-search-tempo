package com.oconeco.spring_search_tempo.base.service

import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager


/**
 * Builds a fake Chrome profile directory for tests: the checked-in `Bookmarks`
 * JSON fixture plus a small `History` SQLite DB with Chrome's `urls` schema.
 */
object ChromeFixtures {

    /** Chrome WebKit time (µs since 1601) for "now minus [daysAgo]". */
    fun webKitNow(daysAgo: Long = 0): Long =
        ChromeDataService.unixMicrosToWebKit((System.currentTimeMillis() - daysAgo * 86_400_000L) * 1000L)

    fun copyBookmarks(profileDir: Path): Path {
        Files.createDirectories(profileDir)
        val target = profileDir.resolve("Bookmarks")
        ChromeFixtures::class.java.getResourceAsStream("/fixtures/chrome/Bookmarks")!!.use {
            Files.copy(it, target)
        }
        return target
    }

    fun buildHistory(profileDir: Path, rows: List<HistoryRow>): Path {
        Files.createDirectories(profileDir)
        val db = profileDir.resolve("History")
        DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}").use { conn ->
            conn.createStatement().use {
                it.execute(
                    """
                    CREATE TABLE urls(
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        url LONGVARCHAR,
                        title LONGVARCHAR,
                        visit_count INTEGER DEFAULT 0 NOT NULL,
                        typed_count INTEGER DEFAULT 0 NOT NULL,
                        last_visit_time INTEGER NOT NULL,
                        hidden INTEGER DEFAULT 0 NOT NULL)
                    """
                )
            }
            conn.prepareStatement(
                "INSERT INTO urls(id, url, title, visit_count, last_visit_time, hidden) VALUES (?,?,?,?,?,?)"
            ).use { ps ->
                rows.forEach { r ->
                    ps.setLong(1, r.id); ps.setString(2, r.url); ps.setString(3, r.title)
                    ps.setInt(4, r.visitCount); ps.setLong(5, r.lastVisitWebKit); ps.setInt(6, if (r.hidden) 1 else 0)
                    ps.executeUpdate()
                }
            }
        }
        return db
    }

    data class HistoryRow(
        val id: Long,
        val url: String,
        val title: String?,
        val visitCount: Int = 1,
        val lastVisitWebKit: Long = webKitNow(daysAgo = 1),
        val hidden: Boolean = false
    )

    /** The standard history set: 2 plain pages, 1 page that is also bookmarked, plus rows that must be ignored. */
    fun standardHistory() = listOf(
        HistoryRow(1, "https://example.com/a", "A", visitCount = 5),
        HistoryRow(2, "https://example.com/b", "B", visitCount = 2),
        HistoryRow(3, "https://kotlinlang.org/", "Kotlin (visited)", visitCount = 9),
        HistoryRow(4, "chrome://settings/", "Settings", visitCount = 3),
        HistoryRow(5, "https://hidden.example/", "Hidden", hidden = true),
        HistoryRow(6, "https://never.example/", "Never visited", visitCount = 0)
    )
}
