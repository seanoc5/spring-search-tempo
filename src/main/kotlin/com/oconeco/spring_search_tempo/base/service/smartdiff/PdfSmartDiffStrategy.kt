package com.oconeco.spring_search_tempo.base.service.smartdiff

import com.oconeco.spring_search_tempo.base.domain.FSFile
import com.oconeco.spring_search_tempo.base.model.SmartDiffKind
import com.oconeco.spring_search_tempo.base.model.SmartDiffLine
import com.oconeco.spring_search_tempo.base.model.SmartDiffResult
import com.oconeco.spring_search_tempo.base.model.SmartDiffSection
import com.oconeco.spring_search_tempo.base.model.SmartDiffSummary
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import kotlin.io.path.Path

/**
 * Smart-diff strategy for `.pdf` files, working on the extracted text layer, one unit per page.
 * Issue #167; same shape as [PptxSmartDiffStrategy] (per-unit alignment, then the shared
 * [LineDiffEmitter] per aligned pair).
 *
 * ## Alignment
 *
 * Pages have no titles, so alignment is by content similarity: each old/new page pair gets a
 * line-set Jaccard score, and a Needleman-Wunsch style DP picks the globally best set of
 * in-order matches (pairs scoring below [MATCH_THRESHOLD] cannot match). A one-page insertion
 * therefore only adds one INSERTED section; every later page still pairs with its counterpart.
 * Old and new pages left unmatched inside the same gap between two anchors are paired by
 * position as CHANGED pages (a heavily rewritten page), the rest are INSERTED / DELETED.
 * Two text-less pages count as identical.
 *
 * ## No text layer
 *
 * No OCR. If neither side has any extractable text, the result has no lines and a leading note
 * saying so. If only one side lacks text, the diff is still produced (everything inserted or
 * deleted) with a note explaining why.
 */
@Component
class PdfSmartDiffStrategy : SmartDiffStrategy {

    private val log = LoggerFactory.getLogger(javaClass)

    override fun supportedContentTypes(): Set<String> = PDF_CONTENT_TYPES

    override fun diff(oldFile: FSFile, newFile: FSFile): SmartDiffResult {
        val oldPages = readPages(oldFile)
        val newPages = readPages(newFile)
        val oldHasText = oldPages.any { it.lines.isNotEmpty() }
        val newHasText = newPages.any { it.lines.isNotEmpty() }

        val notes = mutableListOf<String>()
        if (!oldHasText && !newHasText) {
            notes += "No diffable text: neither PDF has an extractable text layer (scanned or image-only PDFs are not supported; no OCR)."
            return result(oldFile, newFile, emptyList(), SmartDiffSummary(0, 0, 0, 0), notes + NOTES, emptyList())
        }
        if (!oldHasText) notes += "The older PDF has no extractable text layer (scanned or image-only); everything is shown as inserted."
        if (!newHasText) notes += "The newer PDF has no extractable text layer (scanned or image-only); everything is shown as deleted."

        val allLines = mutableListOf<SmartDiffLine>()
        val sections = mutableListOf<SmartDiffSection>()
        var ins = 0
        var del = 0
        var chg = 0
        var same = 0

        for (alignment in alignPages(oldPages, newPages)) {
            val start = allLines.size
            val kind: SmartDiffKind
            val key: String
            val label: String
            when (alignment) {
                is PageAlignment.Paired -> {
                    val e = LineDiffEmitter.emit(alignment.old.lines, alignment.new.lines)
                    allLines += e.lines
                    ins += e.summary.inserted; del += e.summary.deleted
                    chg += e.summary.changed; same += e.summary.unchanged
                    kind = if (e.summary.totalChanges == 0) SmartDiffKind.UNCHANGED else SmartDiffKind.CHANGED
                    key = "page-old-${alignment.old.index}-new-${alignment.new.index}"
                    label = if (alignment.old.index == alignment.new.index) "Page ${alignment.new.index}"
                    else "Page ${alignment.old.index} → ${alignment.new.index}"
                }
                is PageAlignment.Inserted -> {
                    val lines = alignment.new.lines.mapIndexed { i, t ->
                        SmartDiffLine(kind = SmartDiffKind.INSERTED, newLineNo = i + 1, text = t)
                    }
                    allLines += lines
                    ins += lines.size
                    kind = SmartDiffKind.INSERTED
                    key = "page-new-${alignment.new.index}"
                    label = "Page ${alignment.new.index} [new]"
                }
                is PageAlignment.Deleted -> {
                    val lines = alignment.old.lines.mapIndexed { i, t ->
                        SmartDiffLine(kind = SmartDiffKind.DELETED, oldLineNo = i + 1, text = t)
                    }
                    allLines += lines
                    del += lines.size
                    kind = SmartDiffKind.DELETED
                    key = "page-old-${alignment.old.index}"
                    label = "Page ${alignment.old.index} [removed]"
                }
            }
            sections += SmartDiffSection(key, label, kind, start, allLines.size)
        }

        return result(oldFile, newFile, allLines, SmartDiffSummary(ins, del, chg, same), notes + NOTES, sections)
    }

    private fun result(
        oldFile: FSFile,
        newFile: FSFile,
        lines: List<SmartDiffLine>,
        summary: SmartDiffSummary,
        notes: List<String>,
        sections: List<SmartDiffSection>,
    ) = SmartDiffResult(
        oldFileId = oldFile.id!!,
        newFileId = newFile.id!!,
        oldLabel = oldFile.label,
        newLabel = newFile.label,
        contentType = newFile.contentType ?: oldFile.contentType,
        lines = lines,
        summary = summary,
        notes = notes,
        sections = sections,
    )

    private fun readPages(file: FSFile): List<PageContent> {
        val uri = file.uri ?: throw IllegalArgumentException("FSFile ${file.id} has no uri")
        val path = Path(uri)
        if (!Files.exists(path)) throw NoSuchFileException(uri)
        return PDDocument.load(path.toFile()).use { doc ->
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            (1..doc.numberOfPages).map { p ->
                stripper.startPage = p
                stripper.endPage = p
                val lines = stripper.getText(doc).lines()
                    .map { it.replace(WHITESPACE, " ").trim() }
                    .filter { it.isNotEmpty() }
                PageContent(p, lines)
            }
        }.also { log.debug("Extracted {} pages from {}", it.size, file.uri) }
    }

    internal fun alignPages(oldPages: List<PageContent>, newPages: List<PageContent>): List<PageAlignment> {
        val n = oldPages.size
        val m = newPages.size
        if (n.toLong() * m > MAX_DP_CELLS) {
            // Pathologically large documents: fall back to pure positional pairing.
            return (0 until maxOf(n, m)).map { i ->
                when {
                    i >= n -> PageAlignment.Inserted(newPages[i])
                    i >= m -> PageAlignment.Deleted(oldPages[i])
                    else -> PageAlignment.Paired(oldPages[i], newPages[i])
                }
            }
        }
        // score[i][j] = best total similarity aligning old[i..] with new[j..]
        val sim = Array(n) { i -> DoubleArray(m) { j -> similarity(oldPages[i], newPages[j]) } }
        val score = Array(n + 1) { DoubleArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            var best = maxOf(score[i + 1][j], score[i][j + 1])
            if (sim[i][j] >= MATCH_THRESHOLD) best = maxOf(best, score[i + 1][j + 1] + sim[i][j])
            score[i][j] = best
        }

        // Trace out the anchors (in-order matched pairs).
        val anchors = mutableListOf<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (sim[i][j] >= MATCH_THRESHOLD && score[i][j] == score[i + 1][j + 1] + sim[i][j]) {
                anchors += i to j; i++; j++
            } else if (score[i][j] == score[i + 1][j]) i++ else j++
        }
        anchors += n to m // sentinel

        val out = mutableListOf<PageAlignment>()
        var oi = 0
        var nj = 0
        for ((ai, aj) in anchors) {
            // Gap [oi, ai) x [nj, aj): pair by position, rest inserted/deleted.
            val oldGap = ai - oi
            val newGap = aj - nj
            val paired = minOf(oldGap, newGap)
            for (k in 0 until paired) out += PageAlignment.Paired(oldPages[oi + k], newPages[nj + k])
            for (k in paired until oldGap) out += PageAlignment.Deleted(oldPages[oi + k])
            for (k in paired until newGap) out += PageAlignment.Inserted(newPages[nj + k])
            if (ai < n) out += PageAlignment.Paired(oldPages[ai], newPages[aj])
            oi = ai + 1
            nj = aj + 1
        }
        return out
    }

    private fun similarity(a: PageContent, b: PageContent): Double {
        if (a.lines.isEmpty() && b.lines.isEmpty()) return 1.0
        if (a.lines.isEmpty() || b.lines.isEmpty()) return 0.0
        val sa = a.lineSet
        val sb = b.lineSet
        val inter = sa.count { it in sb }
        return inter.toDouble() / (sa.size + sb.size - inter)
    }

    /** One page's non-blank, whitespace-normalised text lines. [index] is 1-based. */
    internal data class PageContent(val index: Int, val lines: List<String>) {
        val lineSet: Set<String> = lines.toSet()
    }

    internal sealed interface PageAlignment {
        data class Paired(val old: PageContent, val new: PageContent) : PageAlignment
        data class Inserted(val new: PageContent) : PageAlignment
        data class Deleted(val old: PageContent) : PageAlignment
    }

    companion object {
        val PDF_CONTENT_TYPES = setOf("application/pdf")

        /** Minimum line-set Jaccard similarity for two pages to be anchored as "the same page". */
        private const val MATCH_THRESHOLD = 0.5
        private const val MAX_DP_CELLS = 4_000_000L
        private val WHITESPACE = Regex("\\s+")

        private val NOTES = listOf(
            "Compares the extracted text layer per page; layout, images, annotations and form fields are ignored.",
            "Pages are aligned by content similarity, so inserted or removed pages do not shift later pages.",
        )
    }
}
