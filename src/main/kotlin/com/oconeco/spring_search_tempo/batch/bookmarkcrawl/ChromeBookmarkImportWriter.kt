package com.oconeco.spring_search_tempo.batch.bookmarkcrawl

import com.oconeco.spring_search_tempo.base.service.ChromeDataService.ChromeBookmarkData
import com.oconeco.spring_search_tempo.base.service.ChromeImportService
import org.slf4j.LoggerFactory
import org.springframework.batch.item.Chunk
import org.springframework.batch.item.ItemWriter


/** Upserts a chunk of Chrome bookmarks via [ChromeImportService] (idempotent by GUID). */
class ChromeBookmarkImportWriter(
    private val chromeImportService: ChromeImportService,
    private val browserProfileId: Long
) : ItemWriter<ChromeBookmarkData> {

    companion object {
        private val log = LoggerFactory.getLogger(ChromeBookmarkImportWriter::class.java)
    }

    override fun write(chunk: Chunk<out ChromeBookmarkData>) {
        if (chunk.isEmpty) return
        val stats = chromeImportService.upsertBookmarks(browserProfileId, chunk.items)
        log.debug("Chrome bookmark chunk: created={} updated={} unchanged={}",
            stats.created, stats.updated, stats.unchanged)
    }

}
