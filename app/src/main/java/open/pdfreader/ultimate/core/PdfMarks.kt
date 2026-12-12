package open.pdfreader.ultimate.core

import android.graphics.Color
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.max

/**
 * Liest und schreibt Text-Markierungen als echte PDF-Anmerkungen (Highlight/Underline/StrikeOut) –
 * so wie Xodo sie anlegt: QuadPoints je Zeile, Farbe /C, Deckkraft /CA, Notiz /Contents = markierter Text,
 * eindeutige Kennung /NM und eigener Darstellungsstrom (/AP), damit jede PDF-App sie anzeigt.
 */
class PdfMarks(private val doc: PDDocument, private val rd: ReflowDoc, private val log: (String) -> Unit = {}) {

    /** Zu jeder Markierung die zugehörigen Anmerkungs-Wörterbücher (je Seite eins). */
    private val annots = HashMap<String, MutableList<Pair<Int, COSDictionary>>>()

    /** Anmerkungen, die keinem Text zugeordnet werden konnten (bleiben unverändert in der PDF). */
    var unmapped = 0
        private set
    /** Highlight-Anmerkungen ohne Textbezug (z. B. Bereichsmarkierungen auf Scans) – werden als Formen gelesen. */
    val unmappedHighlights = ArrayList<Pair<Int, COSDictionary>>()

    fun read(): List<Mark> {
        annots.clear()
        unmapped = 0
        unmappedHighlights.clear()
        val byPage = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until rd.length) if (rd.charPage[i] >= 0 && !rd.text[i].isWhitespace()) byPage.getOrPut(rd.charPage[i]) { ArrayList() }.add(i)
        data class Part(val page: Int, val dict: COSDictionary, val type: MarkType, val spans: List<Span>, val ann: PDAnnotation)
        val parts = LinkedHashMap<String, MutableList<Part>>()
        for (pi in 0 until doc.numberOfPages) {
            val page = doc.getPage(pi)
            val list = try { page.annotations } catch (e: Exception) { log("Anmerkungen Seite ${pi + 1} unlesbar: $e"); continue }
            for ((ai, a) in list.withIndex()) {
                val type = MarkType.of(a.subtype) ?: continue
                val qp = (a as? PDAnnotationTextMarkup)?.quadPoints
                    ?: (a.cosObject.getDictionaryObject(COSName.getPDFName("QuadPoints")) as? COSArray)?.toFloatArray()
                val quads = ArrayList<FloatArray>()
                if (qp != null) for (k in 0 until qp.size / 8) quads.add(qp.copyOfRange(k * 8, k * 8 + 8))
                if (quads.isEmpty()) a.rectangle?.let { r ->
                    quads.add(floatArrayOf(r.lowerLeftX, r.upperRightY, r.upperRightX, r.upperRightY, r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.lowerLeftY))
                }
                val chars = byPage[pi].orEmpty()
                val hit = ArrayList<Int>()
                for (i in chars) {
                    val (cx, cy) = Geometry.center(rd, i)
                    if (quads.any { Geometry.inQuad(cx, cy, it, 1.5f) }) hit.add(i)
                }
                val spans = spansFromHits(hit, chars)
                val group = a.cosObject.getString(KEY_GROUP)
                var id = group ?: a.annotationName?.takeIf { it.isNotBlank() } ?: "pdf-${pi}-${ai}"
                // gleiche /NM bei verschiedenen Anmerkungen (z. B. kopierte Seiten) nicht zusammenlegen
                if (group == null && parts.containsKey(id)) id = "$id~${pi + 1}.${ai}"
                if (spans.isEmpty()) {
                    unmapped++
                    if (type == MarkType.HIGHLIGHT && a.cosObject.getString(KEY_GROUP) == null) unmappedHighlights.add(pi to a.cosObject)
                    continue
                }
                parts.getOrPut(id) { ArrayList() }.add(Part(pi, a.cosObject, type, spans, a))
            }
        }
        val marks = ArrayList<Mark>()
        for ((id, ps) in parts) {
            val first = ps.first()
            val a = first.ann
            val spans = MarkText.bridge(rd.text, MarkText.union(ps.flatMap { it.spans }))
            val noteRaw = ps.firstNotNullOfOrNull { it.ann.contents?.takeIf { c -> c.isNotBlank() } } ?: ""
            val markText = MarkText.of(rd, spans)
            val auto = noteRaw.isBlank() || MarkText.normalize(noteRaw) == MarkText.normalize(markText) ||
                ps.size > 1 && ps.all { MarkText.normalize(it.ann.contents ?: "") == MarkText.normalize(MarkText.of(rd, it.spans)) }
            val color = colorOf(a.color)
            val opacity = (a as? com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup)?.constantOpacity ?: 1f
            val author = (a as? com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup)?.titlePopup ?: ""
            val created = a.cosObject.getDate(COSName.CREATION_DATE)?.timeInMillis
            val modified = a.cosObject.getDate(COSName.M)?.timeInMillis
            marks.add(Mark(id, first.type, color, opacity.coerceIn(0.05f, 1f), spans, if (auto) "" else noteRaw, auto, author,
                created ?: modified ?: 0L, modified ?: created ?: 0L))
            annots[id] = ps.map { it.page to it.dict }.toMutableList()
        }
        log("PDF-Markierungen gelesen: ${marks.size} (ohne Textbezug: $unmapped)")
        return marks.sortedBy { it.start }
    }

    /** Treffer (Zeichenindizes) zu zusammenhängenden Bereichen; Lücken nur aus Leerraum werden überbrückt. */
    private fun spansFromHits(hit: List<Int>, pageChars: List<Int>): List<Span> {
        if (hit.isEmpty()) return emptyList()
        val hitSet = hit.toHashSet()
        val out = ArrayList<Span>()
        var s = -1; var e = -1
        for (i in pageChars) {
            if (i in hitSet) {
                if (s < 0) s = i
                e = i + 1
            } else if (s >= 0) {
                out.add(Span(s, e)); s = -1
            }
        }
        if (s >= 0) out.add(Span(s, e))
        // nur Zeichen derselben Seite wurden geprüft; Bereiche über Absatzgrenzen bleiben verbunden
        return MarkText.union(out)
    }

    fun hasAnnotations(id: String) = annots.containsKey(id)

    fun dictsOf(id: String): List<COSDictionary> = annots[id].orEmpty().map { it.second }

    fun dictOf(id: String): COSDictionary? = annots[id]?.firstOrNull()?.second

    /**
     * Änderungen in das Dokument übernehmen: gelöschte Markierungen entfernen, geänderte/neue neu anlegen.
     * Rückgabe: Anzahl geschriebener Anmerkungen.
     */
    fun apply(changed: Collection<Mark>, deletedIds: Collection<String>, copyTextToNote: Boolean): Int {
        val now = Calendar.getInstance()
        for (id in deletedIds) remove(id)
        var count = 0
        for (m in changed) {
            val old = annots[m.id]
            val oldDict = old?.firstOrNull()?.second
            remove(m.id)
            val perPage = LinkedHashMap<Int, MutableList<FloatArray>>()
            val pageSpans = LinkedHashMap<Int, MutableList<Span>>()
            for (s in m.spans) {
                for ((p, qs) in Geometry.quads(rd, s.start, s.end)) perPage.getOrPut(p) { ArrayList() }.addAll(qs)
                // Teilbereiche je Seite (für die Notiz bei seitenübergreifenden Markierungen)
                var i = s.start
                while (i < s.end) {
                    val p = rd.charPage[i]
                    if (p < 0) { i++; continue }
                    var j = i
                    while (j < s.end && (rd.charPage[j] == p || rd.charPage[j] < 0)) j++
                    pageSpans.getOrPut(p) { ArrayList() }.add(Span(i, j))
                    i = j
                }
            }
            val list = ArrayList<Pair<Int, COSDictionary>>()
            val multi = perPage.size > 1
            for ((idx, entry) in perPage.entries.withIndex()) {
                val (pi, quads) = entry
                val page = doc.getPage(pi)
                val ann = PDAnnotationTextMarkup(m.type.subtype)
                val b = Geometry.bounds(quads)
                val rect = PDRectangle(b[0] - 1f, b[1] - 1f, (b[2] - b[0]) + 2f, (b[3] - b[1]) + 2f)
                ann.rectangle = rect
                ann.quadPoints = quads.flatMap { it.asList() }.toFloatArray()
                ann.color = PDColor(rgb(m.color), PDDeviceRGB.INSTANCE)
                ann.constantOpacity = m.opacity
                ann.cosObject.setFloat(COSName.getPDFName("ca"), m.opacity)
                val note = when {
                    !m.noteAuto -> if (idx == 0) m.note else ""
                    !copyTextToNote -> ""
                    multi -> MarkText.of(rd, pageSpans[pi].orEmpty())
                    else -> MarkText.of(rd, m)
                }
                if (note.isNotEmpty()) ann.contents = note
                ann.annotationName = if (idx == 0) m.id else "${m.id}-p${pi + 1}"
                if (multi) ann.cosObject.setString(KEY_GROUP, m.id)
                ann.cosObject.setDate(COSName.CREATION_DATE, oldDict?.getDate(COSName.CREATION_DATE) ?: cal(m.created, now))
                ann.setModifiedDate(cal(m.modified, now))
                if (m.author.isNotBlank()) ann.titlePopup = m.author
                ann.isPrinted = true
                ann.page = page
                ann.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appearance(m, quads, rect)) }
                val annotsList = page.annotations
                annotsList.add(ann)
                page.annotations = annotsList
                list.add(pi to ann.cosObject)
                count++
            }
            annots[m.id] = list
        }
        return count
    }

    private fun remove(id: String) {
        val list = annots.remove(id) ?: return
        for ((pi, dict) in list) {
            val page = doc.getPage(pi)
            val current = page.annotations
            val keep = current.filter { a ->
                a.cosObject !== dict && !(a is PDAnnotationPopup && a.cosObject.getDictionaryObject(COSName.PARENT) === dict)
            }
            if (keep.size != current.size) page.annotations = keep
        }
    }

    private fun appearance(m: Mark, quads: List<FloatArray>, rect: PDRectangle): PDAppearanceStream {
        val ap = PDAppearanceStream(doc)
        ap.setBBox(rect)
        ap.setResources(PDResources())
        PDPageContentStream(doc, ap).use { cs ->
            val gs = PDExtendedGraphicsState()
            gs.strokingAlphaConstant = m.opacity
            gs.nonStrokingAlphaConstant = m.opacity
            if (m.type == MarkType.HIGHLIGHT) gs.blendMode = BlendMode.MULTIPLY
            cs.setGraphicsStateParameters(gs)
            val c = rgb(m.color)
            cs.setNonStrokingColor(c[0], c[1], c[2])
            cs.setStrokingColor(c[0], c[1], c[2])
            for (q in quads) {
                when (m.type) {
                    MarkType.HIGHLIGHT -> {
                        cs.moveTo(q[0], q[1]); cs.lineTo(q[2], q[3]); cs.lineTo(q[6], q[7]); cs.lineTo(q[4], q[5]); cs.closePath()
                    }
                    else -> {
                        // Linie parallel zur Grundlinie: unterstreichen knapp unter der Grundlinie, durchstreichen in der Mitte
                        val t = if (m.type == MarkType.STRIKEOUT) 0.42f else 0.13f
                        val h = kotlin.math.hypot(q[0] - q[4], q[1] - q[5])
                        cs.setLineWidth(max(0.6f, h * 0.065f))
                        val sx = q[4] + (q[0] - q[4]) * t; val sy = q[5] + (q[1] - q[5]) * t
                        val ex = q[6] + (q[2] - q[6]) * t; val ey = q[7] + (q[3] - q[7]) * t
                        if (m.type == MarkType.SQUIGGLY) {
                            // Wellenlinie
                            val len = kotlin.math.hypot(ex - sx, ey - sy)
                            val ux = (ex - sx) / len; val uy = (ey - sy) / len
                            val nx = (q[0] - q[4]) / h; val ny = (q[1] - q[5]) / h
                            val step = max(1.5f, h * 0.12f); val amp = step * 0.6f
                            var d = 0f; var up = true
                            cs.moveTo(sx, sy)
                            while (d < len) {
                                d = kotlin.math.min(len, d + step)
                                val o = if (up) amp else 0f
                                cs.lineTo(sx + ux * d + nx * o, sy + uy * d + ny * o); up = !up
                            }
                        } else {
                            cs.moveTo(sx, sy)
                            cs.lineTo(ex, ey)
                        }
                        cs.stroke()
                    }
                }
            }
            if (m.type == MarkType.HIGHLIGHT) cs.fill()
        }
        return ap
    }

    companion object {
        /** Gruppenkennung für seitenübergreifende Markierungen (wird von anderen Apps ignoriert). */
        val KEY_GROUP: COSName = COSName.getPDFName("LesemarkerID")

        fun rgb(color: Int) = floatArrayOf(Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)

        fun colorOf(c: PDColor?): Int {
            val comps = try { c?.components } catch (_: Exception) { null } ?: return DEFAULT_YELLOW
            fun ch(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
            return when (comps.size) {
                1 -> Color.rgb(ch(comps[0]), ch(comps[0]), ch(comps[0]))
                3 -> Color.rgb(ch(comps[0]), ch(comps[1]), ch(comps[2]))
                4 -> {
                    val k = comps[3]
                    Color.rgb(ch((1 - comps[0]) * (1 - k)), ch((1 - comps[1]) * (1 - k)), ch((1 - comps[2]) * (1 - k)))
                }
                else -> DEFAULT_YELLOW
            }
        }

        val DEFAULT_YELLOW = Color.rgb(255, 255, 0)

        private fun cal(ms: Long, fallback: Calendar): Calendar =
            if (ms <= 0) fallback else Calendar.getInstance(TimeZone.getDefault()).apply { timeInMillis = ms }

    }
}
