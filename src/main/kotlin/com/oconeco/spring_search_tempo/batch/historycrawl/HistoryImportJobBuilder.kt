package com.oconeco.spring_search_tempo.batch.historycrawl

import com.oconeco.spring_search_tempo.base.BrowserProfileService
import com.oconeco.spring_search_tempo.base.config.BrowserHistoryConfiguration
import com.oconeco.spring_search_tempo.base.domain.BrowserType
import com.oconeco.spring_search_tempo.base.model.BrowserProfileDTO
import com.oconeco.spring_search_tempo.base.repos.BrowserBookmarkRepository
import com.oconeco.spring_search_tempo.base.repos.BrowserProfileRepository
import com.oconeco.spring_search_tempo.base.service.BrowserBookmarkMapper
import com.oconeco.spring_search_tempo.base.service.ChromeDataService
import com.oconeco.spring_search_tempo.base.service.ChromeImportService
import com.oconeco.spring_search_tempo.base.service.FirefoxPlacesService
import com.oconeco.spring_search_tempo.batch.config.JobExecutionAdvisoryLockListener
import com.oconeco.spring_search_tempo.batch.config.LazyListItemReader
import org.slf4j.LoggerFactory
import org.springframework.batch.core.Job
import org.springframework.batch.core.Step
import org.springframework.batch.core.job.builder.JobBuilder
import org.springframework.batch.core.launch.support.RunIdIncrementer
import org.springframework.batch.core.repository.JobRepository
import org.springframework.batch.core.step.builder.StepBuilder
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import java.nio.file.Path


/**
 * Builds Spring Batch jobs for importing Firefox history entries.
 *
 * One job per browser profile, mirroring the bookmark-import flow.
 */
@Component
class HistoryImportJobBuilder(
    private val jobRepository: JobRepository,
    private val transactionManager: PlatformTransactionManager,
    private val firefoxPlacesService: FirefoxPlacesService,
    private val browserProfileService: BrowserProfileService,
    private val browserBookmarkRepository: BrowserBookmarkRepository,
    private val browserProfileRepository: BrowserProfileRepository,
    private val browserBookmarkMapper: BrowserBookmarkMapper,
    private val browserHistoryConfiguration: BrowserHistoryConfiguration,
    private val advisoryLockListener: JobExecutionAdvisoryLockListener,
    private val chromeDataService: ChromeDataService,
    private val chromeImportService: ChromeImportService
) {

    companion object {
        private val log = LoggerFactory.getLogger(HistoryImportJobBuilder::class.java)
        const val CHUNK_SIZE = 200
    }

    fun buildJob(profile: BrowserProfileDTO): Job {
        log.info("Building history import job for profile: {} (id={})",
            profile.profileName, profile.id)

        val profileId = profile.id ?: throw IllegalArgumentException("Profile ID is required")
        if (profile.browserType == BrowserType.CHROME) return buildChromeJob(profile, profileId)
        val placesDbPath = profile.placesDbPath
            ?: throw IllegalArgumentException("Places database path is required")

        // Capture the processor so the listener can read its end-of-job stats
        // (counts + max-visit watermark). The processor is recreated per step
        // execution, so we store the most recent instance through a holder.
        var processorRef: HistoryImportProcessor? = null

        val step = buildImportStep(profileId, Path.of(placesDbPath), profile.lastHistoryVisitPrTime) {
            processorRef = it
        }

        return JobBuilder("historyImportJob_${profileId}", jobRepository)
            .incrementer(RunIdIncrementer())
            .listener(advisoryLockListener)
            .listener(
                HistoryImportJobListener(
                    browserProfileService = browserProfileService,
                    browserProfileRepository = browserProfileRepository,
                    profileId = profileId,
                    statsHolder = { processorRef?.getStats() }
                )
            )
            .start(step)
            .build()
    }

    private fun buildImportStep(
        profileId: Long,
        placesDbPath: Path,
        sinceVisitPrTime: Long?,
        processorSink: (HistoryImportProcessor) -> Unit
    ): Step {
        val retentionDays = browserHistoryConfiguration.retentionDays
        log.info(
            "Building history import step for profile {} from {} (retentionDays={}, sincePrTime={})",
            profileId, placesDbPath, retentionDays, sinceVisitPrTime
        )

        val processor = HistoryImportProcessor(
            browserBookmarkRepository = browserBookmarkRepository,
            browserProfileId = profileId
        )
        processorSink(processor)

        return StepBuilder("historyImport_${profileId}", jobRepository)
            .chunk<FirefoxPlacesService.FirefoxHistoryData, HistoryProcessorResult>(
                CHUNK_SIZE, transactionManager
            )
            .reader(HistoryImportReader(placesDbPath, firefoxPlacesService, sinceVisitPrTime, retentionDays))
            .processor(processor)
            .writer(
                HistoryImportWriter(
                    browserBookmarkRepository = browserBookmarkRepository,
                    browserProfileRepository = browserProfileRepository,
                    browserBookmarkMapper = browserBookmarkMapper,
                    browserProfileId = profileId
                )
            )
            .build()
    }

    /** Chrome/Chromium: reads the profile's History DB; the watermark is Unix-epoch microseconds. */
    private fun buildChromeJob(profile: BrowserProfileDTO, profileId: Long): Job {
        val historyDb = Path.of(
            profile.placesDbPath ?: throw IllegalArgumentException("History DB path is required for Chrome profiles")
        )
        val retentionDays = browserHistoryConfiguration.retentionDays
        val since = profile.lastHistoryVisitPrTime
        val writer = ChromeHistoryImportWriter(chromeImportService, profileId)

        val step = StepBuilder("historyImport_${profileId}", jobRepository)
            .chunk<ChromeDataService.ChromeHistoryData, ChromeDataService.ChromeHistoryData>(
                CHUNK_SIZE, transactionManager
            )
            .reader(LazyListItemReader { chromeDataService.readHistory(historyDb, since, retentionDays) })
            .writer(writer)
            .build()

        return JobBuilder("historyImportJob_${profileId}", jobRepository)
            .incrementer(RunIdIncrementer())
            .listener(advisoryLockListener)
            .listener(
                HistoryImportJobListener(
                    browserProfileService = browserProfileService,
                    browserProfileRepository = browserProfileRepository,
                    profileId = profileId,
                    statsHolder = { writer.getStats() }
                )
            )
            .start(step)
            .build()
    }

}
