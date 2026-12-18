package com.oconeco.spring_search_tempo.base.service

import com.oconeco.spring_search_tempo.base.domain.AnalysisStatus
import com.oconeco.spring_search_tempo.base.domain.BrowserBookmark
import com.oconeco.spring_search_tempo.base.domain.BrowserSourceType
import com.oconeco.spring_search_tempo.base.domain.Status
import com.oconeco.spring_search_tempo.base.repos.BrowserBookmarkRepository
import com.oconeco.spring_search_tempo.base.repos.BrowserProfileRepository
import com.oconeco.spring_search_tempo.base.service.ChromeDataService.ChromeBookmarkData
import com.oconeco.spring_search_tempo.base.service.ChromeDataService.ChromeHistoryData
import com.oconeco.spring_search_tempo.base.util.NotFoundException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URI
import java.time.OffsetDateTime


/**
 * Idempotent upsert of Chrome bookmarks / history into [BrowserBookmark] rows.
 *
 * Natural keys live in the (globally unique) `uri` column, so no Chrome-only
 * columns or tables are needed; the browser-type discriminator is the owning
 * profile's `browserType` (CHROME):
 * - bookmark: `chrome:<profileId>:bookmark:<guid>`
 * - history:  `chrome:<profileId>:history:<urls.id>`
 *
 * Re-running an import updates changed titles/folders/visit data in place and
 * never inserts a second row for the same key. A history row whose URL is later
 * bookmarked is promoted to a BOOKMARK row in place.
 */
@Service
class ChromeImportService(
    private val browserBookmarkRepository: BrowserBookmarkRepository,
    private val browserProfileRepository: BrowserProfileRepository
) {

    companion object {
        fun bookmarkUri(profileId: Long, guid: String) = "chrome:$profileId:bookmark:$guid"
        fun historyUri(profileId: Long, urlId: Long) = "chrome:$profileId:history:$urlId"
    }

    data class UpsertStats(val created: Int, val updated: Int, val unchanged: Int)

    @Transactional
    fun upsertBookmarks(profileId: Long, items: Collection<ChromeBookmarkData>): UpsertStats {
        val profile = browserProfileRepository.findById(profileId)
            .orElseThrow { NotFoundException("BrowserProfile not found: $profileId") }
        var created = 0
        var updated = 0
        var unchanged = 0

        for (item in items) {
            val uri = bookmarkUri(profileId, item.guid)
            var row = browserBookmarkRepository.findByUri(uri)
            var changed = false
            var isNew = false

            if (row == null) {
                // Promote a same-URL history row from this profile instead of duplicating it.
                row = browserBookmarkRepository.findByBrowserProfileIdAndUrl(profileId, item.url)
                    .firstOrNull { it.sourceType == BrowserSourceType.HISTORY }
                if (row == null) {
                    row = BrowserBookmark().apply {
                        status = Status.NEW
                        browserProfile = profile
                    }
                    isNew = true
                }
                row.uri = uri
                row.sourceType = BrowserSourceType.BOOKMARK
                row.analysisStatus = AnalysisStatus.SEMANTIC
                changed = true
            }

            val (domain, scheme) = BrowserUrlUtils.domainAndScheme(item.url)
            changed = set(row.url, item.url) { row.url = it } or changed
            changed = set(row.title, item.title) { row.title = it } or changed
            changed = set(row.domain, domain) { row.domain = it } or changed
            changed = set(row.scheme, scheme) { row.scheme = it } or changed
            changed = set(row.folderPath, item.folderPath) { row.folderPath = it } or changed
            changed = set(row.dateAdded, item.dateAdded) { row.dateAdded = it } or changed
            changed = set(row.label, item.title ?: BrowserUrlUtils.titleFromUrl(item.url)) { row.label = it } or changed

            if (changed) {
                browserBookmarkRepository.save(row)
                if (isNew) created++ else updated++
            } else {
                unchanged++
            }
        }
        return UpsertStats(created, updated, unchanged)
    }

    @Transactional
    fun upsertHistory(profileId: Long, items: Collection<ChromeHistoryData>): UpsertStats {
        val profile = browserProfileRepository.findById(profileId)
            .orElseThrow { NotFoundException("BrowserProfile not found: $profileId") }
        var created = 0
        var updated = 0
        var unchanged = 0

        for (item in items) {
            val sameUrl = browserBookmarkRepository.findByBrowserProfileIdAndUrl(profileId, item.url)
            if (sameUrl.isNotEmpty()) {
                // Already known (bookmarked or earlier history): refresh visit data only.
                var anyChanged = false
                for (row in sameUrl) {
                    var changed = set(row.visitCount, item.visitCount) { row.visitCount = it }
                    changed = set(row.lastVisitDate, item.lastVisitDate) { row.lastVisitDate = it } or changed
                    if (row.sourceType == BrowserSourceType.HISTORY && item.title != null) {
                        changed = set(row.title, item.title) { row.title = it } or changed
                        changed = set(row.label, item.title) { row.label = it } or changed
                    }
                    if (changed) {
                        browserBookmarkRepository.save(row)
                        anyChanged = true
                    }
                }
                if (anyChanged) updated++ else unchanged++
                continue
            }

            // Chrome can reuse a urls.id after history is cleared: re-point the old row.
            val uri = historyUri(profileId, item.urlId)
            val row = browserBookmarkRepository.findByUri(uri) ?: BrowserBookmark().apply {
                this.uri = uri
                status = Status.NEW
                browserProfile = profile
            }
            val isNew = row.id == null
            val (domain, scheme) = BrowserUrlUtils.domainAndScheme(item.url)
            row.sourceType = BrowserSourceType.HISTORY
            // History entries are URL-only signals; no body to extract yet.
            row.analysisStatus = AnalysisStatus.LOCATE
            row.url = item.url
            row.title = item.title
            row.domain = domain
            row.scheme = scheme
            row.visitCount = item.visitCount
            row.lastVisitDate = item.lastVisitDate
            row.label = item.title ?: BrowserUrlUtils.titleFromUrl(item.url)
            browserBookmarkRepository.save(row)
            if (isNew) created++ else updated++
        }
        return UpsertStats(created, updated, unchanged)
    }

    /** Assign [new] via [setter] only when it differs; returns whether it did. */
    private fun <T> set(current: T?, new: T?, setter: (T?) -> Unit): Boolean {
        // OffsetDateTime equals() is zone-sensitive; compare instants.
        val same = if (current is OffsetDateTime && new is OffsetDateTime) current.toInstant() == new.toInstant()
        else current == new
        if (same) return false
        setter(new)
        return true
    }

}

/** URL helpers shared by the Chrome importers. */
internal object BrowserUrlUtils {

    fun domainAndScheme(url: String): Pair<String?, String?> = try {
        val uri = URI(url)
        uri.host?.lowercase()?.removePrefix("www.") to uri.scheme?.lowercase()
    } catch (e: Exception) {
        null to null
    }

    fun titleFromUrl(url: String): String = try {
        URI(url).host ?: url.take(50)
    } catch (e: Exception) {
        url.take(50)
    }

}
