package com.oconeco.spring_search_tempo.base.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.OneToMany
import java.time.OffsetDateTime


/**
 * Browser profile configuration and sync state.
 *
 * Represents a browser profile source (e.g., Firefox default-release profile)
 * for importing bookmarks. Tracks sync progress for incremental imports.
 */
@Entity
class BrowserProfile : SaveableObject() {

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, columnDefinition = "text")
    var browserType: BrowserType? = null

    @Column(columnDefinition = "text")
    var profileName: String? = null

    @Column(columnDefinition = "text")
    var profilePath: String? = null

    /**
     * Firefox: path to `places.sqlite`. Chrome/Chromium: path to the profile's
     * `History` SQLite file (the `Bookmarks` JSON sits next to it in [profilePath]).
     */
    @Column(columnDefinition = "text")
    var placesDbPath: String? = null

    @Column
    var lastSyncAt: OffsetDateTime? = null

    @Column
    var lastSyncBookmarkCount: Int? = null

    /**
     * Last successful history sync timestamp.
     */
    @Column
    var lastHistorySyncAt: OffsetDateTime? = null

    /**
     * Number of history entries imported on the most recent history sync.
     */
    @Column
    var lastSyncHistoryCount: Int? = null

    /**
     * Watermark for incremental history sync. Stores the maximum
     * `moz_places.last_visit_date` (Firefox PRTime — microseconds since
     * Unix epoch) seen during the previous sync. Chrome rows store
     * `urls.last_visit_time` converted to the same Unix-epoch microseconds; the next sync only
     * pulls rows with a strictly greater `last_visit_date`.
     */
    @Column
    var lastHistoryVisitPrTime: Long? = null

    @Column
    var enabled: Boolean = true

    @Column(columnDefinition = "text")
    var lastError: String? = null

    @Column
    var lastErrorAt: OffsetDateTime? = null

    @OneToMany(mappedBy = "browserProfile")
    var bookmarks: MutableSet<BrowserBookmark> = mutableSetOf()

}

/**
 * Supported browser types.
 */
enum class BrowserType {
    FIREFOX,
    CHROME,   // Chrome and Chromium (profile dirs under ~/.config/google-chrome, ~/.config/chromium)
    EDGE      // Future
}

/**
 * Source that produced a BrowserBookmark row.
 *
 * - BOOKMARK: explicit user bookmark from `moz_bookmarks`
 * - HISTORY:  URL discovered through `moz_places` / `moz_historyvisits` only
 *             (visited but never bookmarked)
 */
enum class BrowserSourceType {
    BOOKMARK,
    HISTORY
}
