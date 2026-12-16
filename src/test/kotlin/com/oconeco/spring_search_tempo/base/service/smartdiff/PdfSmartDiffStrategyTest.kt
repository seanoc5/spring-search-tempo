package com.oconeco.spring_search_tempo.base.service.smartdiff

import com.oconeco.spring_search_tempo.base.domain.FSFile
import com.oconeco.spring_search_tempo.base.model.SmartDiffKind
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Strategy tests for [PdfSmartDiffStrategy] (issue #167) using PDFBox-generated fixture PDFs. */
@DisplayName("PdfSmartDiffStrategy (issue #167)")
class PdfSmartDiffStrategyTest {

    private val strategy = PdfSmartDiffStrategy()

    @TempDir
    lateinit var tmp: Path

    private val intro = listOf("Introduction", "This report covers the quarterly results.", "Read it carefully.")
    private val body = listOf("Revenue grew steadily", "Costs were flat", "Margins improved")
    private val outro = listOf("Conclusion", "Thank you for reading.", "Questions welcome.")

    @Test
    @DisplayName("declares application/pdf")
    fun contentType() {
        assertThat(strategy.supportedContentTypes()).containsExactly("application/pdf")
    }

    @Test
    @DisplayName("edited page: only that page is CHANGED, others UNCHANGED")
    fun editedPage() {
        val old = pdf("old.pdf", intro, body, outro)
        val new = pdf("new.pdf", intro, listOf("Revenue grew steadily", "Costs fell sharply", "Margins improved"), outro)
        val r = strategy.diff(file(old, 1), file(new, 2))
        assertThat(r.sections.map { it.kind }).containsExactly(
            SmartDiffKind.UNCHANGED, SmartDiffKind.CHANGED, SmartDiffKind.UNCHANGED,
        )
        assertThat(r.summary.changed).isEqualTo(1)
        assertThat(r.lines.single { it.kind == SmartDiffKind.CHANGED }.newText).isEqualTo("Costs fell sharply")
    }

    @Test
    @DisplayName("inserted page: one INSERTED section, later pages still UNCHANGED")
    fun insertedPage() {
        val old = pdf("old.pdf", intro, outro)
        val new = pdf("new.pdf", intro, body, outro)
        val r = strategy.diff(file(old, 1), file(new, 2))
        assertThat(r.sections.map { it.kind }).containsExactly(
            SmartDiffKind.UNCHANGED, SmartDiffKind.INSERTED, SmartDiffKind.UNCHANGED,
        )
        assertThat(r.summary.inserted).isEqualTo(3)
        assertThat(r.summary.changed).isZero()
        assertThat(r.summary.deleted).isZero()
    }

    @Test
    @DisplayName("removed page: one DELETED section, later pages still UNCHANGED")
    fun removedPage() {
        val old = pdf("old.pdf", intro, body, outro)
        val new = pdf("new.pdf", intro, outro)
        val r = strategy.diff(file(old, 1), file(new, 2))
        assertThat(r.sections.map { it.kind }).containsExactly(
            SmartDiffKind.UNCHANGED, SmartDiffKind.DELETED, SmartDiffKind.UNCHANGED,
        )
        assertThat(r.summary.deleted).isEqualTo(3)
        assertThat(r.summary.changed).isZero()
    }

    @Test
    @DisplayName("page inserted AND later page edited: alignment survives both")
    fun insertAndEdit() {
        val old = pdf("old.pdf", intro, body, outro)
        val new = pdf("new.pdf", intro, listOf("Appendix", "Extra material"), body,
            listOf("Conclusion", "Thank you for reading.", "Questions welcome!"))
        val r = strategy.diff(file(old, 1), file(new, 2))
        assertThat(r.sections.map { it.kind }).containsExactly(
            SmartDiffKind.UNCHANGED, SmartDiffKind.INSERTED, SmartDiffKind.UNCHANGED, SmartDiffKind.CHANGED,
        )
    }

    @Test
    @DisplayName("scanned PDF (no text layer) on both sides: explicit no-diffable-text note, no lines")
    fun scannedBoth() {
        val a = scanned("a.pdf", 2)
        val b = scanned("b.pdf", 2)
        val r = strategy.diff(file(a, 1), file(b, 2))
        assertThat(r.lines).isEmpty()
        assertThat(r.sections).isEmpty()
        assertThat(r.notes.first()).contains("No diffable text")
    }

    @Test
    @DisplayName("scanned old vs text new: no exception, everything inserted, with an explanatory note")
    fun scannedOneSide() {
        val a = scanned("a.pdf", 1)
        val b = pdf("b.pdf", intro)
        val r = strategy.diff(file(a, 1), file(b, 2))
        assertThat(r.summary.inserted).isEqualTo(intro.size)
        assertThat(r.notes.first()).contains("older PDF has no extractable text")
    }

    @Test
    @DisplayName("alignPages: heavily rewritten page between anchors pairs by position as CHANGED")
    fun rewrittenPagePairs() {
        fun page(i: Int, vararg l: String) = PdfSmartDiffStrategy.PageContent(i, l.toList())
        val old = listOf(page(1, "a", "b", "c"), page(2, "x", "y", "z"), page(3, "d", "e", "f"))
        val new = listOf(page(1, "a", "b", "c"), page(2, "p", "q", "r"), page(3, "d", "e", "f"))
        val al = strategy.alignPages(old, new)
        assertThat(al).hasSize(3).allSatisfy {
            assertThat(it).isInstanceOf(PdfSmartDiffStrategy.PageAlignment.Paired::class.java)
        }
    }

    // --- fixtures ---

    private fun pdf(name: String, vararg pages: List<String>): Path {
        val path = tmp.resolve(name)
        PDDocument().use { doc ->
            for (lines in pages) {
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.setLeading(16f)
                    cs.newLineAtOffset(50f, 700f)
                    for (l in lines) { cs.showText(l); cs.newLine() }
                    cs.endText()
                }
            }
            doc.save(path.toFile())
        }
        return path
    }

    /** Pages with only a vector rectangle: a stand-in for a scanned page with no text layer. */
    private fun scanned(name: String, pageCount: Int): Path {
        val path = tmp.resolve(name)
        PDDocument().use { doc ->
            repeat(pageCount) {
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.addRect(50f, 50f, 300f, 300f)
                    cs.fill()
                }
            }
            doc.save(path.toFile())
        }
        return path
    }

    private fun file(path: Path, id: Long) = FSFile().also {
        it.id = id
        it.uri = path.toString()
        it.label = path.fileName.toString()
        it.contentType = "application/pdf"
    }
}
