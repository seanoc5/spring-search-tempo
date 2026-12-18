package com.oconeco.spring_search_tempo.base.config

import org.awaitility.Awaitility
import org.springframework.batch.core.explore.JobExplorer
import java.time.Duration

/**
 * Test helper for ITs that start a folder-audit run right after another one
 * finished (issue #205).
 *
 * The audit run row can read COMPLETED a moment before Spring Batch's
 * [JobExplorer] stops reporting the job as running. `startFilesystemAuditRun()`
 * saves its run row *before* the dedup check can bite at launch, so a launch in
 * that window leaves a FAILED run behind (an exception a retry cannot undo).
 * Waiting for the explorer to go quiet *before* launching avoids the race.
 */
object AuditJobTestSupport {
    const val AUDIT_JOB_NAME = "filesystemFolderAuditJob"

    /** Blocks until Spring Batch reports no running execution of the audit job. */
    fun awaitNoRunningAuditJob(jobExplorer: JobExplorer, timeout: Duration = Duration.ofSeconds(30)) {
        Awaitility.await("no running $AUDIT_JOB_NAME execution")
            .atMost(timeout)
            .pollInterval(Duration.ofMillis(20))
            .until { jobExplorer.findRunningJobExecutions(AUDIT_JOB_NAME).isEmpty() }
    }
}
