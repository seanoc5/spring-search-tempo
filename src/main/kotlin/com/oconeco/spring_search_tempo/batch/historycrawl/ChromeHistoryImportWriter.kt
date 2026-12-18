package com.oconeco.spring_search_tempo.batch.historycrawl

import com.oconeco.spring_search_tempo.base.service.ChromeDataService.ChromeHistoryData
import com.oconeco.spring_search_tempo.base.service.ChromeImportService
import org.springframework.batch.item.Chunk
import org.springframework.batch.item.ItemWriter


/**
 * Upserts a chunk of Chrome history via [ChromeImportService] and accumulates the
 * stats (including the max visit time, in Unix-epoch microseconds) that
 * [HistoryImportJobListener] persists as the next incremental-sync watermark.
 */
class ChromeHistoryImportWriter(
    private val chromeImportService: ChromeImportService,
    private val browserProfileId: Long
) : ItemWriter<ChromeHistoryData> {

    private var processed = 0
    private var created = 0
    private var updated = 0
    private var maxVisitUnixMicros = 0L

    override fun write(chunk: Chunk<out ChromeHistoryData>) {
        if (chunk.isEmpty) return
        val stats = chromeImportService.upsertHistory(browserProfileId, chunk.items)
        processed += chunk.items.size
        created += stats.created
        updated += stats.updated
        maxVisitUnixMicros = maxOf(maxVisitUnixMicros, chunk.items.maxOf { it.lastVisitUnixMicros })
    }

    fun getStats() = HistoryImportProcessor.Stats(
        processed = processed,
        created = created,
        updated = updated,
        errors = 0,
        maxVisitPrTime = maxVisitUnixMicros.takeIf { it > 0L }
    )

}
