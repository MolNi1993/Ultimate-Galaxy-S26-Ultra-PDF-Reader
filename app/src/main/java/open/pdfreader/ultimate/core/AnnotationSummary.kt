package open.pdfreader.ultimate.core

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import java.io.InputStream
import java.io.OutputStream

internal object AnnotationSummary {
    data class Entry(val page: Int, val y: Float, val x: Float, val type: String, val text: String)

    /**
     * V22: Gestaltung des Anmerkungsexports.
     * [title] = Überschrift „Summary of Annotations“, [itemHeader] = Kopfzeile „#1 Highlight“ mit Linie je Anmerkung,
     * [byPage] = Unterteilung nach Seitenzahlen („Page 3“; ohne Unterteilung wird durchgehend nummeriert).
     */
    data class Options(val title: Boolean = true, val itemHeader: Boolean = true, val byPage: Boolean = true)

    fun collect(rd: ReflowDoc, marks: List<Mark>, shapes: List<Shape>, ids: Set<String>?): List<Entry> = buildList {
        for (m in marks) {
            if (ids != null && m.id !in ids) continue
            val q = Geometry.quads(rd, m.start, m.end).entries.firstOrNull()
            val point = q?.value?.firstOrNull()
            val kind = when (m.type) {
                MarkType.HIGHLIGHT -> "Highlight"
                MarkType.UNDERLINE -> "Underline"
                MarkType.STRIKEOUT -> "StrikeOut"
                MarkType.SQUIGGLY -> "Squiggly"
            }
            add(Entry(q?.key ?: rd.pageAt(m.start), -(point?.get(1) ?: 0f), point?.get(0) ?: 0f, kind,
                if (m.noteAuto) MarkText.of(rd, m) else m.note.ifBlank { MarkText.of(rd, m) }))
        }
        for (s in shapes) {
            if (ids != null && s.id !in ids) continue
            val box = s.bounds()
            add(Entry(s.page, -box[3], box[0], AnnotationFilter.kind(s), s.text.ifBlank { AnnotationFilter.kind(s) }))
        }
    }.sortedWith(compareBy({ it.page }, { it.y }, { it.x }))

    fun write(entries: List<Entry>, fonts: (String) -> InputStream, out: OutputStream, opt: Options = Options()): Int {
        require(entries.isNotEmpty())
        PDDocument().use { doc ->
            val font = fonts("LiberationSans-Regular.ttf").use { PDType0Font.load(doc, it) }
            val left = 45f
            val right = 567f
            val body = 11.29f
            var y = 0f
            var stream: PDPageContentStream? = null

            fun line(text: String, size: Float, at: Float = y) {
                stream!!.let { cs ->
                    cs.beginText()
                    cs.setFont(font, size)
                    cs.newLineAtOffset(left, at)
                    cs.showText(text)
                    cs.endText()
                }
            }

            // V22: kein „Summary continued on next page.“ mehr am Seitenende
            fun page() {
                stream?.close()
                val p = PDPage(PDRectangle.LETTER)
                doc.addPage(p)
                stream = PDPageContentStream(doc, p)
                y = 765f
            }

            fun ensure(height: Float) {
                if (y - height < 38f) page()
            }

            fun wrap(raw: String): List<String> {
                fun supported(c: Int) = String(Character.toChars(c)).let { t ->
                    if (runCatching { font.getStringWidth(t) }.isSuccess) t else "?"
                }
                return buildList {
                    for (paragraph in raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
                        val current = StringBuilder()
                        var width = 0f
                        for (word in paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
                            val normalized = word.codePoints().toArray().joinToString("") { supported(it) }
                            val w = font.getStringWidth(normalized) * body / 1000f
                            val gap = if (current.isEmpty()) 0f else font.getStringWidth(" ") * body / 1000f
                            if (width + gap + w > right - left && current.isNotEmpty()) {
                                add(current.toString()); current.clear(); width = 0f
                            }
                            if (w > right - left) {
                                for (cp in normalized.codePoints().toArray()) {
                                    val ch = String(Character.toChars(cp))
                                    val advance = font.getStringWidth(ch) * body / 1000f
                                    if (width + advance > right - left) { add(current.toString()); current.clear(); width = 0f }
                                    current.append(ch); width += advance
                                }
                            } else {
                                if (current.isNotEmpty()) { current.append(' '); width += gap }
                                current.append(normalized); width += w
                            }
                        }
                        add(current.toString())
                    }
                }
            }

            try {
                page()
                if (opt.title) {
                    line("Summary of Annotations", 22.58f)
                    y -= 51f
                }
                val groups = if (opt.byPage) entries.groupBy { it.page }.values else listOf(entries)
                for (group in groups) {
                    if (opt.byPage) {
                        ensure(72f)
                        line("Page ${group.first().page + 1}", 16.93f)
                        y -= 39f
                    }
                    for ((index, entry) in group.withIndex()) {
                        val content = wrap(entry.text)
                        if (opt.itemHeader) {
                            ensure(42f)
                            line("#${index + 1} ${wrap(entry.type).first()}", body)
                            stream!!.let {
                                it.setLineWidth(0.9f)
                                it.moveTo(left, y - 7f)
                                it.lineTo(right, y - 7f)
                                it.stroke()
                            }
                            y -= 21f
                        } else ensure(28f)
                        for (text in content) {
                            ensure(14f)
                            line(text, body)
                            y -= 13.55f
                        }
                        y -= 13f
                    }
                    if (opt.byPage) y -= 12f
                }
            } finally {
                stream?.close()
            }
            doc.documentInformation.title = "Summary of Annotations"
            doc.documentInformation.creator = open.pdfreader.ultimate.BuildConfig.APP_NAME
            doc.save(out)
            return doc.numberOfPages
        }
    }
}
