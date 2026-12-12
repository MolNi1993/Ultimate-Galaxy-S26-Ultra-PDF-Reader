package open.pdfreader.ultimate.core

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.OutputStream
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/** Anmerkungen dauerhaft in die Seiten einbetten (Flatten). */
object Flatten {
    /** Liefert die Anzahl eingebetteter Anmerkungen. Formularfelder, Links und Notiz-Fenster bleiben erhalten. */
    fun flatten(doc: PDDocument, selected: Set<com.tom_roush.pdfbox.cos.COSDictionary>? = null): Int {
        var n = 0
        for (page in doc.pages) {
            val annots = try { page.annotations } catch (_: Exception) { continue }
            if (annots.isEmpty()) continue
            val keep = ArrayList<PDAnnotation>()
            val draw = ArrayList<PDAnnotation>()
            for (a in annots) {
                if ((selected != null && a.cosObject !in selected) || a.subtype == "Redact" || a is PDAnnotationLink || a is PDAnnotationWidget || a is PDAnnotationPopup || a.isHidden || a.isNoView ||
                    a.normalAppearanceStream == null || a.rectangle == null) keep.add(a) else draw.add(a)
            }
            if (draw.isEmpty()) continue
            val embedded = mutableSetOf<com.tom_roush.pdfbox.cos.COSDictionary>()
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                for (a in draw) {
                    val ap = a.normalAppearanceStream
                    val r = a.rectangle
                    val bb = ap.bBox
                    if (bb == null) { keep.add(a); continue }
                    val m = ap.matrix
                    // BBox mit der Form-Matrix transformieren → auf /Rect abbilden (PDF 32000, 12.5.5)
                    val xs = FloatArray(4); val ys = FloatArray(4)
                    val corners = listOf(bb.lowerLeftX to bb.lowerLeftY, bb.upperRightX to bb.lowerLeftY, bb.upperRightX to bb.upperRightY, bb.lowerLeftX to bb.upperRightY)
                    for ((i, c) in corners.withIndex()) { val p = m.transformPoint(c.first, c.second); xs[i] = p.x; ys[i] = p.y }
                    val tx0 = xs.min(); val ty0 = ys.min(); val tx1 = xs.max(); val ty1 = ys.max()
                    if (tx1 - tx0 < 1e-3f || ty1 - ty0 < 1e-3f) { keep.add(a); continue }
                    val sx = r.width / (tx1 - tx0); val sy = r.height / (ty1 - ty0)
                    cs.saveGraphicsState()
                    cs.transform(Matrix(sx, 0f, 0f, sy, r.lowerLeftX - tx0 * sx, r.lowerLeftY - ty0 * sy))
                    cs.drawForm(ap)
                    cs.restoreGraphicsState()
                    embedded.add(a.cosObject)
                    n++
                }
            }
            page.annotations = if (selected == null) keep else keep.filterNot {
                it is PDAnnotationPopup && it.cosObject.getDictionaryObject(com.tom_roush.pdfbox.cos.COSName.PARENT) in embedded
            }
        }
        return n
    }
}

/** Darstellungskopie für die Seitenansicht: selbst gezeichnete Anmerkungen entfernt, Ebenen (OCG) ein/aus. */
object RenderCopy {
    val TEXT_MARKUP = setOf("Highlight", "Underline", "StrikeOut", "Squiggly")
    val STRIPPED = TEXT_MARKUP + PdfShapes.HANDLED + setOf("Popup")

    /** V33: [keepTextMarkup] – Textmarkierungen in der Kopie lassen (solange die App sie nicht selbst zeichnen kann). */
    fun make(src: File, out: File, layersOff: Set<String>, keepTextMarkup: Boolean = false, password: String? = null) {
        PDDocument.load(src, password ?: "", MemoryUsageSetting.setupMixed(64L * 1024 * 1024)).use { d ->
            d.isAllSecurityToBeRemoved = true
            for (page in d.pages) {
                val annots = try { page.annotations } catch (_: Exception) { continue }
                val keep = annots.filter { a ->
                    val st = a.subtype
                    when {
                        st == "Stamp" -> !PdfShapes.importsStamp(a.cosObject)       // eigene Stempel, Ausfüllzeichen, Xodo-Unterschriften zeichnet die App
                        st in PdfShapes.MEDIA_SUBTYPES -> !PdfShapes.ownMedia(a.cosObject)   // V38: eigene Links, Anhänge, Töne zeichnet die App
                        st == "Widget" -> Forms.widgetType(a.cosObject).let { it == null || it == "Push" || it == "Sig" }   // Formularfelder zeichnet die App
                        keepTextMarkup && st in TEXT_MARKUP -> true
                        else -> st !in STRIPPED
                    }
                }
                if (keep.size != annots.size) page.annotations = keep
            }
            // V17: übrige fremde Anmerkungen (Stempel, Dateianhänge …) in den Seiteninhalt der Darstellungskopie
            // einzeichnen – manche Darsteller (z. B. Android-PdfRenderer) zeigen Anmerkungen sonst nicht an.
            try { Flatten.flatten(d) } catch (_: Exception) {}
            val ocp = d.documentCatalog.ocProperties
            if (ocp != null) for (g in ocp.optionalContentGroups) {
                val name = g.name ?: continue
                ocp.setGroupEnabled(name, name !in layersOff)
            }
            d.save(out)
        }
    }

    /** Ebenen der PDF: Name → standardmäßig sichtbar. */
    fun layers(doc: PDDocument): List<Pair<String, Boolean>> {
        val ocp = doc.documentCatalog.ocProperties ?: return emptyList()
        return ocp.optionalContentGroups.mapNotNull { g -> g.name?.let { it to ocp.isGroupEnabled(g) } }
    }
}

/** Volltextsuche im Lesemodus-Text (ohne Groß-/Kleinschreibung und Akzente). */
object Search {
    data class Hit(val start: Int, val end: Int, val page: Int, val before: String, val match: String, val after: String)

    class Index(text: String) {
        val norm: String
        /** Position im Originaltext je Zeichen des normalisierten Textes. */
        val map: IntArray

        init {
            val sb = StringBuilder(text.length)
            val m = ArrayList<Int>(text.length)
            for ((i, ch) in text.withIndex()) {
                val n = fold(ch)
                for (c in n) { sb.append(c); m.add(i) }
            }
            norm = sb.toString(); map = m.toIntArray()
        }
    }

    fun fold(ch: Char): String {
        return when (ch) {
            '\n', ' ' -> " "
            'ß' -> "ss"
            '„', '“', '”', '»', '«' -> "\""
            '‘', '’', '‚' -> "'"
            '–', '—', '‐' -> "-"
            else -> Normalizer.normalize(ch.toString(), Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.lowercase()
        }
    }

    fun find(rd: ReflowDoc, idx: Index, query: String, limit: Int = 2000): List<Hit> {
        val q = query.trim().map { fold(it) }.joinToString("").replace(Regex("\\s+"), " ")
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Hit>()
        var from = 0
        while (out.size < limit) {
            val i = idx.norm.indexOf(q, from)
            if (i < 0) break
            val s = idx.map[i]
            val e = idx.map[min(idx.map.size - 1, i + q.length - 1)] + 1
            val b0 = max(0, s - 40); val a1 = min(rd.length, e + 60)
            out.add(Hit(s, e, rd.pageAt(s), rd.text.substring(b0, s).replace('\n', ' ').let { if (b0 > 0) "…$it" else it },
                rd.text.substring(s, e).replace('\n', ' '), rd.text.substring(e, a1).replace('\n', ' ') + if (a1 < rd.length) "…" else ""))
            from = i + max(1, q.length)
        }
        return out
    }
}

object TextUnits {
    /** Satzgrenzen um den Bereich (für „Satz markieren“). */
    fun sentence(text: String, s: Int, e: Int): Span {
        var a = s.coerceIn(0, text.length); var b = e.coerceIn(0, text.length)
        while (a > 0) {
            val c = text[a - 1]
            if (c == '\n') break
            if ((c == '.' || c == '!' || c == '?' || c == '…') && a < text.length && text[a].isWhitespace() && !abbrev(text, a - 1)) break
            a--
        }
        while (b < text.length) {
            val c = text[b]
            if (c == '\n') break
            b++
            if ((c == '.' || c == '!' || c == '?' || c == '…') && (b >= text.length || text[b].isWhitespace()) && !abbrev(text, b - 1)) {
                while (b < text.length && text[b] in "“”\"»’')") b++
                break
            }
        }
        while (a < b && text[a].isWhitespace()) a++
        return Span(a, b)
    }

    /** Abkürzungen und Ordnungszahlen („Luc I.“, „11. November“, „z. B.“) nicht als Satzende werten. */
    private fun abbrev(text: String, dot: Int): Boolean {
        if (text[dot] != '.') return false
        var k = dot - 1
        while (k >= 0 && text[k].isLetterOrDigit()) k--
        val word = text.substring(k + 1, dot)
        if (word.isEmpty()) return false
        if (word.all { it.isDigit() }) return true
        if (word.length == 1) return true
        if (word.lowercase() in setOf("z", "bzw", "usw", "ca", "dr", "nr", "vgl", "ggf", "inkl", "evtl", "u", "o", "mio", "mrd", "jh", "st", "str", "prof", "hl")) return true
        if (word.all { it.isUpperCase() } && word.length <= 3) return true
        return false
    }

    /** Absatzgrenzen. */
    fun paragraph(rd: ReflowDoc, s: Int, e: Int): Span {
        val a = rd.paras[rd.paraIndexAt(s)].start
        val b = rd.paras[rd.paraIndexAt(max(s, e - 1))].end
        return Span(a, b)
    }
}

@Suppress("unused")
private fun unusedOut(o: OutputStream) = o
