package com.oconeco.spring_search_tempo.base.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile


/**
 * Reads Chrome/Chromium bookmarks and history from a profile directory.
 *
 * Only two files are ever touched: `Bookmarks` (JSON) and `History` (SQLite).
 * `Login Data`, `Cookies`, `Web Data` and friends are deliberately never opened.
 *
 * Chrome keeps `History` locked while running, so it is copied (with its `-wal`
 * sidecar when present) to a temp dir and read from the copy, as
 * [FirefoxPlacesService] does for places.sqlite.
 *
 * Chrome timestamps are "WebKit time": microseconds since 1601-01-01 UTC.
 */
@Service
class ChromeDataService {

    companion object {
        private val log = LoggerFactory.getLogger(ChromeDataService::class.java)
        private val mapper = ObjectMapper()

        /** Microseconds between 1601-01-01 (WebKit epoch) and 1970-01-01 (Unix epoch). */
        const val WEBKIT_TO_UNIX_OFFSET_MICROS = 11_644_473_600_000_000L

        private val ROOT_ORDER = listOf("bookmark_bar", "other", "synced")
        private val HISTORY_SCHEMES = listOf("http://", "https://", "file://", "ftp://")

        fun webKitToUnixMicros(webKit: Long): Long = webKit - WEBKIT_TO_UNIX_OFFSET_MICROS

        fun unixMicrosToWebKit(unixMicros: Long): Long = unixMicros + WEBKIT_TO_UNIX_OFFSET_MICROS

        fun webKitToOffsetDateTime(webKit: Long?): OffsetDateTime? {
            if (webKit == null || webKit <= 0L) return null
            val instant = Instant.ofEpochMilli(webKitToUnixMicros(webKit) / 1000)
            return OffsetDateTime.ofInstant(instant, ZoneId.systemDefault())
        }
    }

    /**
     * One bookmark from the `Bookmarks` JSON. [guid] is the natural key
     * (falls back to `id-<id>` for very old profiles without GUIDs).
     */
    data class ChromeBookmarkData(
        val guid: String,
        val url: String,
        val title: String?,
        val dateAdded: OffsetDateTime?,
        val folderPath: String
    )

    /**
     * One `urls` row from the `History` DB. [urlId] is the natural key within a
     * profile; [lastVisitUnixMicros] is the watermark unit stored on BrowserProfile.
     */
    data class ChromeHistoryData(
        val urlId: Long,
        val url: String,
        val title: String?,
        val visitCount: Int,
        val lastVisitDate: OffsetDateTime?,
        val lastVisitUnixMicros: Long
    )

    /** Read every bookmark (with folder path) from a profile's `Bookmarks` file. */
    fun readBookmarks(bookmarksFile: Path): List<ChromeBookmarkData> {
        if (!bookmarksFile.exists() || !bookmarksFile.isRegularFile()) {
            log.warn("Chrome Bookmarks file does not exist: {}", bookmarksFile)
            return emptyList()
        }
        val roots = mapper.readTree(bookmarksFile.toFile()).path("roots")
        val rootNames = roots.fieldNames().asSequence().filter { roots.get(it).isObject }.toList()
        val ordered = ROOT_ORDER.filter { it in rootNames } + rootNames.filter { it !in ROOT_ORDER }

        val out = mutableListOf<ChromeBookmarkData>()
        for (rootKey in ordered) {
            val root = roots.get(rootKey)
            collect(root, root.path("name").asText(rootKey), isRoot = true, out)
        }
        log.info("Read {} bookmarks from {}", out.size, bookmarksFile)
        return out
    }

    private fun collect(node: JsonNode, path: String, isRoot: Boolean, out: MutableList<ChromeBookmarkData>) {
        when (node.path("type").asText()) {
            "folder" -> {
                val name = node.path("name").asText("")
                val here = if (isRoot) path else if (name.isEmpty()) path else "$path/$name"
                node.path("children").forEach { collect(it, here, isRoot = false, out) }
            }
            "url" -> {
                val url = node.path("url").asText("")
                // Bookmarklets are code, not locations.
                if (url.isBlank() || url.startsWith("javascript:", ignoreCase = true)) return
                val guid = node.path("guid").asText("").ifEmpty { "id-" + node.path("id").asText("") }
                out.add(
                    ChromeBookmarkData(
                        guid = guid,
                        url = url,
                        title = node.path("name").asText("").ifEmpty { null },
                        dateAdded = webKitToOffsetDateTime(node.path("date_added").asText("").toLongOrNull()),
                        folderPath = path
                    )
                )
            }
        }
    }

    /**
     * Read history rows from a profile's `History` SQLite file.
     *
     * @param sinceVisitUnixMicros watermark from the previous sync (Unix-epoch
     *   microseconds, as stored on BrowserProfile); only strictly newer rows return.
     * @param retentionDays ignore rows last visited longer ago than this; null = no cutoff.
     */
    fun readHistory(
        historyDb: Path,
        sinceVisitUnixMicros: Long? = null,
        retentionDays: Int? = null
    ): List<ChromeHistoryData> {
        if (!historyDb.exists() || !historyDb.isRegularFile()) {
            log.warn("Chrome History DB does not exist: {}", historyDb)
            return emptyList()
        }

        val retentionCutoffUnix = retentionDays?.let {
            (System.currentTimeMillis() - it.toLong() * 24L * 60L * 60L * 1000L) * 1000L
        } ?: 0L
        val effectiveUnix = maxOf(sinceVisitUnixMicros ?: 0L, retentionCutoffUnix)
        val sinceWebKit = if (effectiveUnix <= 0L) 0L else unixMicrosToWebKit(effectiveUnix)

        val tempDir = Files.createTempDirectory("chrome_history_")
        try {
            val copy = tempDir.resolve("History")
            Files.copy(historyDb, copy, StandardCopyOption.REPLACE_EXISTING)
            val wal = historyDb.resolveSibling(historyDb.fileName.toString() + "-wal")
            if (wal.exists()) {
                Files.copy(wal, tempDir.resolve("History-wal"), StandardCopyOption.REPLACE_EXISTING)
            }
            return queryHistory(copy, sinceWebKit)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    private fun queryHistory(dbCopy: Path, sinceWebKit: Long): List<ChromeHistoryData> {
        val schemeFilter = HISTORY_SCHEMES.joinToString(" OR ") { "url LIKE '$it%'" }
        val sql = """
            SELECT id, url, title, visit_count, last_visit_time
            FROM urls
            WHERE hidden = 0
              AND visit_count > 0
              AND last_visit_time > ?
              AND ($schemeFilter)
            ORDER BY last_visit_time DESC
        """
        val out = mutableListOf<ChromeHistoryData>()
        DriverManager.getConnection("jdbc:sqlite:${dbCopy.toAbsolutePath()}").use { conn ->
            conn.prepareStatement(sql).use { stmt ->
                stmt.setLong(1, sinceWebKit)
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        val url = rs.getString("url") ?: continue
                        val lastVisit = rs.getLong("last_visit_time")
                        out.add(
                            ChromeHistoryData(
                                urlId = rs.getLong("id"),
                                url = url,
                                title = rs.getString("title")?.ifEmpty { null },
                                visitCount = rs.getInt("visit_count"),
                                lastVisitDate = webKitToOffsetDateTime(lastVisit),
                                lastVisitUnixMicros = webKitToUnixMicros(lastVisit)
                            )
                        )
                    }
                }
            }
        }
        log.info("Read {} history entries from Chrome History (sinceWebKit={})", out.size, sinceWebKit)
        return out
    }

}
