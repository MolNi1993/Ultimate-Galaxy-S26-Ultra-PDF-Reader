package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import open.pdfreader.ultimate.i18n.trp
import android.graphics.Color
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.PageMode
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Erstellt aus den Markierungen eine eigene PDF – im Format der Crawler-PDFs (A4, 18 pt, Titel 24 pt fett,
 * 1,5-facher Zeilenabstand, Ränder oben/unten 0,3 cm, rechts 0,5 cm, links 1,7 cm), nach Artikeln gegliedert
 * (Lesezeichen der Quelle), mit Link zum Artikel und farbigem Balken je Markierung.
 */
class Exporter(private val fonts: (String) -> InputStream) {

    data class Options(
        val byArticle: Boolean = true,
        val newPagePerArticle: Boolean = true,
        val colorBars: Boolean = true,
        val includeNotes: Boolean = true,
        val includePages: Boolean = false,
        /** null = alle Farben; sonst nur Markierungen mit diesen Farben (RGB ohne Alpha). */
        val colors: Set<Int>? = null,
        val types: Set<MarkType> = MarkType.entries.toSet(),
        val sourceName: String = "",
        val creator: String = open.pdfreader.ultimate.BuildConfig.APP_NAME,
    )

    data class Article(val title: String, val outlineTitle: String, val url: String?, val marks: List<Mark>)

    data class Result(val articles: Int, val marks: Int, val pages: Int)

    /** Markierungen nach Artikeln (Lesezeichen der Quelle, sonst Überschriften) gruppieren. */
    fun group(rd: ReflowDoc, marks: List<Mark>, byArticle: Boolean, fallbackTitle: String): List<Article> {
        val sorted = marks.sortedBy { it.start }
        if (!byArticle) return listOf(Article(fallbackTitle, fallbackTitle, null, sorted))
        data class B(val offset: Int, val outlineTitle: String)
        val minLevel = rd.outline.filter { it.offset >= 0 }.minOfOrNull { it.level }
        var bounds = rd.outline.filter { it.offset >= 0 && it.level == minLevel }.map { B(it.offset, it.title) }.sortedBy { it.offset }
        if (bounds.isEmpty()) {
            bounds = rd.paras.filter { it.kind == ParaKind.HEADING }.map { B(it.start, clean(rd.text.substring(it.start, it.end))) }
        }
        if (bounds.isEmpty()) return listOf(Article(fallbackTitle, fallbackTitle, null, sorted))
        val out = ArrayList<Article>()
        val before = sorted.filter { it.start < bounds.first().offset }
        if (before.isNotEmpty()) out.add(Article(fallbackTitle, fallbackTitle, null, before))
        for ((k, b) in bounds.withIndex()) {
            val endOff = bounds.getOrNull(k + 1)?.offset ?: Int.MAX_VALUE
            val ms = sorted.filter { it.start >= b.offset && it.start < endOff }
            if (ms.isEmpty()) continue
            val pi = rd.paraIndexAt(b.offset)
            val heading = rd.paras.subList(pi, minOf(rd.paras.size, pi + 2)).firstOrNull { it.kind == ParaKind.HEADING && it.start < endOff }
            val title = heading?.let { clean(rd.text.substring(it.start, it.end)) } ?: b.outlineTitle.replace(Regex("^\\d{1,3}\\.\\s+"), "")
            val url = rd.links.firstOrNull { it.start >= b.offset && it.start < endOff && rd.paraIndexAt(it.start) <= pi + 4 }?.url
                ?: rd.paras.subList(pi, minOf(rd.paras.size, pi + 4)).firstNotNullOfOrNull { p ->
                    URL.find(rd.text.substring(p.start, p.end))?.value
                }
            out.add(Article(title, b.outlineTitle.ifBlank { title }, url, ms))
        }
        return out
    }

    fun export(rd: ReflowDoc, allMarks: List<Mark>, opt: Options, out: OutputStream): Result {
        val marks = allMarks.filter { m ->
            m.type in opt.types && (opt.colors == null || (m.color and 0xFFFFFF) in opt.colors.map { it and 0xFFFFFF })
        }
        require(marks.isNotEmpty()) { tr("Keine Markierungen für den Export.") }
        val articles = group(rd, marks, opt.byArticle, opt.sourceName.ifBlank { trp("Markierungen") })
        PDDocument().use { pd ->
            val reg = PDType0Font.load(pd, fonts("LiberationSans-Regular.ttf"))
            val bold = PDType0Font.load(pd, fonts("LiberationSans-Bold.ttf"))
            val italic = PDType0Font.load(pd, fonts("LiberationSans-Italic.ttf"))
            val boldItalic = PDType0Font.load(pd, fonts("LiberationSans-BoldItalic.ttf"))
            val w = Writer(pd, reg, bold, italic, boldItalic)
            val outline = PDDocumentOutline()

            // Kopf
            val df = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY)
            w.paragraph(listOf(Tok(trp("Markierungen – {1}", opt.sourceName).trim().trimEnd('–', ' '), true, false)), TITLE, TITLE * 1.5f, 0f)
            val info = trp("Quelle: {1}.pdf · exportiert am {2} · {3} ", opt.sourceName, df.format(Date()), marks.size) +
                (if (marks.size == 1) trp("Markierung") else trp("Markierungen")) +
                (if (opt.byArticle && articles.size > 1) trp(" in {1} Artikeln", articles.size) else "")
            w.paragraph(listOf(Tok(info, false, false)), SMALL, SMALL * 1.5f, 14f, gray = true)

            for ((ai, art) in articles.withIndex()) {
                if (opt.byArticle) {
                    if (ai > 0 && opt.newPagePerArticle) w.newPage() else if (ai > 0) w.space(18f)
                    val (page, y) = w.paragraph(listOf(Tok(art.title, true, false)), TITLE, TITLE * 1.5f, 4f)
                    val item = PDOutlineItem()
                    item.title = art.outlineTitle
                    item.destination = PDPageXYZDestination().apply { this.page = page; top = y.toInt() + 2; left = 0 }
                    outline.addLast(item)
                    if (art.url != null) w.link(art.url, SMALL)
                    w.space(6f)
                }
                for (m in art.marks) {
                    val text = MarkText.of(rd, m)
                    if (opt.includePages) {
                        val pg = rd.pageAt(m.start) + 1
                        w.paragraph(listOf(Tok(trp("Seite {1}", pg), false, false)), SMALL, SMALL * 1.5f, 0f, gray = true)
                    }
                    val barColor = if (opt.colorBars) m.color else null
                    val paras = styledParagraphs(rd, m)
                    w.beginBar()
                    for ((k, toks) in paras.withIndex()) {
                        w.paragraph(toks, BODY, BODY * 1.5f, if (k < paras.size - 1) PARA_GAP else 0f)
                    }
                    if (opt.includeNotes && !m.noteAuto && m.note.isNotBlank() && MarkText.normalize(m.note) != MarkText.normalize(text)) {
                        w.space(2f)
                        w.paragraph(listOf(Tok(trp("Notiz: "), true, true), Tok(m.note.trim(), false, true)), NOTE, NOTE * 1.5f, 0f)
                    }
                    w.endBar(barColor)
                    w.space(PARA_GAP + 6f)
                }
            }
            w.finish()
            pd.documentCatalog.documentOutline = outline
            if (opt.byArticle && articles.isNotEmpty()) pd.documentCatalog.pageMode = PageMode.USE_OUTLINES
            pd.documentInformation.apply {
                title = tr("{1}_Markierungen", opt.sourceName)
                creator = opt.creator
                producer = "${opt.creator} / PdfBox"
                subject = tr("Markierungen aus {1}.pdf – {2} Stellen", opt.sourceName, marks.size)
                creationDate = Calendar.getInstance()
            }
            pd.save(out)
            return Result(articles.size, marks.size, pd.numberOfPages)
        }
    }

    private data class Tok(val text: String, val bold: Boolean, val italic: Boolean)

    /** Text der Markierung je Absatz mit Fett/Kursiv aus der Quelle. */
    private fun styledParagraphs(rd: ReflowDoc, m: Mark): List<List<Tok>> {
        val out = ArrayList<List<Tok>>()
        for ((si, s) in m.spans.sortedBy { it.start }.withIndex()) {
            var cur = ArrayList<Tok>()
            if (si > 0) cur.add(Tok("… ", false, false))
            var i = s.start
            while (i < s.end) {
                if (rd.text[i] == '\n') {
                    if (cur.isNotEmpty()) out.add(cur)
                    cur = ArrayList(); i++; continue
                }
                val pi = rd.paraIndexAt(i)
                val run = rd.paras[pi].runs.firstOrNull { i >= it.start && i < it.end }
                val b = run?.bold ?: false
                val it2 = run?.italic ?: false
                var j = i + 1
                val limit = minOf(s.end, run?.end ?: nextRunStart(rd, pi, i, s.end))
                while (j < limit && rd.text[j] != '\n') j++
                val t = rd.text.substring(i, j).replace(Regex("\\s+"), " ")
                if (t.isNotEmpty()) cur.add(Tok(t, b, it2))
                i = j
            }
            if (cur.isNotEmpty()) out.add(cur)
        }
        return out.map { toks -> toks.filter { it.text.isNotEmpty() } }.filter { it.isNotEmpty() }
    }

    private fun nextRunStart(rd: ReflowDoc, pi: Int, from: Int, end: Int): Int =
        rd.paras[pi].runs.map { it.start }.filter { it > from }.minOrNull()?.coerceAtMost(end) ?: end

    /** Einfacher Seitensetzer mit Zeilenumbruch, mehreren Schnitten, Farbbalken und Links. */
    private inner class Writer(
        val pd: PDDocument, val reg: PDFont, val bold: PDFont, val italic: PDFont, val boldItalic: PDFont,
    ) {
        var page: PDPage? = null
        var cs: PDPageContentStream? = null
        var y = 0f
        private var barStartPage: PDPage? = null
        private var barStartY = 0f
        private val bars = ArrayList<Triple<PDPage, Float, Float>>() // Seite, oben, unten (pt von unten)

        fun font(b: Boolean, i: Boolean) = when { b && i -> boldItalic; b -> bold; i -> italic; else -> reg }

        fun newPage() {
            cs?.close()
            val p = PDPage(PDRectangle.A4)
            pd.addPage(p)
            page = p
            cs = PDPageContentStream(pd, p)
            y = PAGE_H - MARGIN_TOP
        }

        fun ensure(h: Float) {
            if (page == null) newPage()
            if (y - h < MARGIN_BOTTOM) {
                splitBar()
                newPage()
                resumeBar()
            }
        }

        fun space(h: Float) {
            if (page == null) newPage()
            y -= h
            if (y < MARGIN_BOTTOM) { splitBar(); newPage(); resumeBar() }
        }

        private var barOpen = false
        fun beginBar() { if (page == null) newPage(); barOpen = true; barStartPage = page; barStartY = y }
        private fun splitBar() { if (barOpen) bars.add(Triple(barStartPage!!, barStartY, y)) }
        private fun resumeBar() { if (barOpen) { barStartPage = page; barStartY = y } }
        fun endBar(color: Int?) {
            if (barOpen) { bars.add(Triple(barStartPage!!, barStartY, y)) }
            barOpen = false
            val todo = ArrayList(bars); bars.clear()
            if (color == null) return
            for ((p, top, bottom) in todo) {
                if (top - bottom < 1f) continue
                val target = if (p === page) cs!! else PDPageContentStream(pd, p, PDPageContentStream.AppendMode.APPEND, true)
                target.setNonStrokingColor(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)
                target.addRect(MARGIN_LEFT - 14f, bottom + 4f, 5f, top - bottom - 4f)
                target.fill()
                target.setNonStrokingColor(0f, 0f, 0f)
                if (target !== cs) target.close()
            }
        }

        /** Absatz setzen; Rückgabe: Seite und y der ersten Zeile (Oberkante). */
        fun paragraph(toks: List<Tok>, size: Float, lineH: Float, after: Float, gray: Boolean = false): Pair<PDPage, Float> {
            val words = ArrayList<Tok>()
            for (t in toks) {
                val parts = Regex("\\S+\\s*|\\s+").findAll(sanitize(t.text, font(t.bold, t.italic))).map { it.value }
                for (p in parts) words.add(Tok(p, t.bold, t.italic))
            }
            val maxW = PAGE_W - MARGIN_LEFT - MARGIN_RIGHT
            val lines = ArrayList<List<Tok>>()
            var line = ArrayList<Tok>()
            var lw = 0f
            for (wd in words) {
                val ww = width(wd.text, wd.bold, wd.italic, size)
                val wTrim = width(wd.text.trimEnd(), wd.bold, wd.italic, size)
                if (line.isNotEmpty() && lw + wTrim > maxW) {
                    lines.add(line); line = ArrayList(); lw = 0f
                }
                if (line.isEmpty() && wd.text.isBlank()) continue
                if (wTrim > maxW) { // überlanges Wort (z. B. URL) hart umbrechen
                    var rest = wd.text
                    while (rest.isNotEmpty()) {
                        var n = rest.length
                        while (n > 1 && width(rest.substring(0, n), wd.bold, wd.italic, size) > maxW - lw) n--
                        line.add(Tok(rest.substring(0, n), wd.bold, wd.italic))
                        rest = rest.substring(n)
                        if (rest.isNotEmpty()) { lines.add(line); line = ArrayList(); lw = 0f } else lw += width(line.last().text, wd.bold, wd.italic, size)
                    }
                    continue
                }
                line.add(wd); lw += ww
            }
            if (line.isNotEmpty()) lines.add(line)
            var firstPage: PDPage? = null
            var firstY = 0f
            for (l in lines) {
                ensure(lineH)
                if (firstPage == null) { firstPage = page; firstY = y }
                val base = y - (lineH - size) / 2f - size * 0.8f
                val c = cs!!
                var x = MARGIN_LEFT
                c.beginText()
                if (gray) c.setNonStrokingColor(0.35f, 0.35f, 0.35f)
                c.newLineAtOffset(x, base)
                var lastFont: PDFont? = null
                for (t in l) {
                    val f = font(t.bold, t.italic)
                    if (f !== lastFont) { c.setFont(f, size); lastFont = f }
                    c.showText(t.text)
                    x += width(t.text, t.bold, t.italic, size)
                }
                c.endText()
                if (gray) c.setNonStrokingColor(0f, 0f, 0f)
                y -= lineH
            }
            if (firstPage == null) { ensure(0f); firstPage = page; firstY = y }
            if (after > 0f) space(after)
            return firstPage!! to firstY
        }

        fun link(url: String, size: Float) {
            val (p, top) = paragraph(listOf(Tok(url, false, false)), size, size * 1.5f, 0f)
            val lines = ((top - y) / (size * 1.5f)).toInt().coerceAtLeast(1)
            if (p === page) {
                val annot = PDAnnotationLink()
                annot.rectangle = PDRectangle(MARGIN_LEFT, y, PAGE_W - MARGIN_LEFT - MARGIN_RIGHT, size * 1.5f * lines)
                annot.borderStyle = PDBorderStyleDictionary().apply { width = 0f }
                annot.action = PDActionURI().apply { uri = url }
                p.annotations = p.annotations.also { it.add(annot) }
            }
        }

        fun width(s: String, b: Boolean, i: Boolean, size: Float): Float =
            try { font(b, i).getStringWidth(s) / 1000f * size } catch (_: Exception) { s.length * size * 0.5f }

        private val glyphCache = HashMap<Pair<PDFont, Char>, Boolean>()
        fun sanitize(s: String, f: PDFont): String {
            val sb = StringBuilder(s.length)
            for (ch in s) {
                val c = when (ch) { '­', '​', '﻿' -> continue; ' ', ' ', ' ', '\t', '\n' -> ' '; else -> ch }
                val ok = glyphCache.getOrPut(f to c) { try { f.encode(c.toString()); true } catch (_: Exception) { false } }
                sb.append(if (ok) c else '?')
            }
            return sb.toString()
        }

        fun finish() {
            if (page == null) newPage()
            cs?.close(); cs = null
        }
    }

    companion object {
        const val PAGE_W = 595.27563f
        const val PAGE_H = 841.8898f
        const val MARGIN_TOP = 8.503937f      // 0,3 cm
        const val MARGIN_BOTTOM = 8.503937f   // 0,3 cm
        const val MARGIN_RIGHT = 14.173228f   // 0,5 cm
        const val MARGIN_LEFT = 48.188976f    // 1,7 cm
        const val BODY = 18f
        const val TITLE = 24f
        const val SMALL = 8f
        const val NOTE = 14f
        const val PARA_GAP = 8f
        val URL = Regex("""https?://\S+""")

        fun clean(s: String) = s.replace(Regex("\\s+"), " ").trim()
    }
}
