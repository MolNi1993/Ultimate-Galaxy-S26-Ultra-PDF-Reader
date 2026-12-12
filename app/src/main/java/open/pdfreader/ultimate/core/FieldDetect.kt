package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Path
import android.graphics.PointF
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * V39 (Video 6, „Formularfelder erkennen“): schlägt in einer nicht ausfüllbaren PDF Formularfelder vor – offline,
 * nur aus der Zeichnung der Seite:
 * - Schreiblinien (gezeichnete waagrechte Linien ohne Text darauf) → Textfeld über der Linie,
 * - Unterstriche „____“ und Punktreihen „……“ im Text → Textfeld,
 * - leere Rahmen (≥ 40 pt breit) → Textfeld (hohe Rahmen mehrzeilig),
 * - kleine quadratische Rahmen und Kästchenzeichen (☐ □) → Kontrollkästchen.
 * Der Name kommt aus der Beschriftung links (bzw. bei Kästchen rechts) oder darüber.
 */
object FieldDetect {

    data class Found(val page: Int, val rect: FloatArray, val kind: FieldKind, val name: String, val why: String, val multiline: Boolean = false) {
        val w get() = rect[2] - rect[0]
        val h get() = rect[3] - rect[1]
    }

    /** Gezeichnete Linien und Rahmen einer Seite (Benutzerraum). */
    class Collector(page: PDPage) : PDFGraphicsStreamEngine(page) {
        val hLines = ArrayList<FloatArray>()      // x0, y, x1
        val rects = ArrayList<FloatArray>()       // x0, y0, x1, y1 (umrandet)
        val filledSquares = ArrayList<FloatArray>()
        private val subs = ArrayList<ArrayList<PointF>>()
        private val cur = PointF()

        private fun sub(): ArrayList<PointF> { if (subs.isEmpty()) subs.add(ArrayList()); return subs.last() }
        override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
            subs.add(arrayListOf(PointF(p0.x, p0.y), PointF(p1.x, p1.y), PointF(p2.x, p2.y), PointF(p3.x, p3.y), PointF(p0.x, p0.y)))
            subs.add(ArrayList()); cur.set(p0.x, p0.y)
        }
        override fun moveTo(x: Float, y: Float) { subs.add(arrayListOf(PointF(x, y))); cur.set(x, y) }
        override fun lineTo(x: Float, y: Float) { sub().add(PointF(x, y)); cur.set(x, y) }
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            // Kurven: nur als Markierung (kein gerades Stück) – zwei Punkte abseits
            sub().add(PointF(Float.NaN, Float.NaN)); sub().add(PointF(x3, y3)); cur.set(x3, y3)
        }
        override fun getCurrentPoint(): PointF = PointF(cur.x, cur.y)
        override fun closePath() { val s = sub(); if (s.size > 1) s.add(PointF(s[0].x, s[0].y)) }
        override fun endPath() { subs.clear() }
        override fun strokePath() = finish(stroke = true, fill = false)
        override fun fillPath(windingRule: Path.FillType) = finish(stroke = false, fill = true)
        override fun fillAndStrokePath(windingRule: Path.FillType) = finish(stroke = true, fill = true)
        override fun shadingFill(shadingName: COSName) {}
        override fun drawImage(pdImage: PDImage) {}
        override fun clip(windingRule: Path.FillType) {}
        override fun showText(string: ByteArray) {}

        private fun light(): Boolean = try {
            val c = graphicsState.nonStrokingColor.toRGB()
            ((c shr 16) and 255) > 200 && ((c shr 8) and 255) > 200 && (c and 255) > 200
        } catch (_: Throwable) { false }

        private fun finish(stroke: Boolean, fill: Boolean) {
            val lightFill = fill && light()
            for (s in subs) {
                if (s.size < 2 || s.any { it.x.isNaN() }) continue
                var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                for (p in s) { x0 = min(x0, p.x); y0 = min(y0, p.y); x1 = max(x1, p.x); y1 = max(y1, p.y) }
                val w = x1 - x0; val h = y1 - y0
                val closedRect = s.size >= 4 && abs(s.first().x - s.last().x) < 0.5f && abs(s.first().y - s.last().y) < 0.5f &&
                    s.zipWithNext().all { (a, b) -> abs(a.x - b.x) < 0.6f || abs(a.y - b.y) < 0.6f }
                when {
                    // dünne gefüllte Fläche = Linie
                    fill && !lightFill && h <= 2.5f && w >= 30f -> hLines.add(floatArrayOf(x0, (y0 + y1) / 2f, x1))
                    closedRect && (stroke || lightFill) && w >= 5f && h >= 5f -> rects.add(floatArrayOf(x0, y0, x1, y1))
                    closedRect && fill && w in 5f..22f && h in 5f..22f -> filledSquares.add(floatArrayOf(x0, y0, x1, y1))
                    stroke -> for ((a, b) in s.zipWithNext()) if (abs(a.y - b.y) < 0.8f && abs(a.x - b.x) >= 30f)
                        hLines.add(floatArrayOf(min(a.x, b.x), (a.y + b.y) / 2f, max(a.x, b.x)))
                }
            }
            subs.clear()
        }
    }

    /** Zeichen einer Seite mit Hüllrechteck. */
    private class Ch(val c: Char, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val base: Float, val idx: Int) {
        val cx get() = (x0 + x1) / 2f
        val cy get() = (y0 + y1) / 2f
    }

    private fun chars(rd: ReflowDoc, page: Int): List<Ch> {
        val out = ArrayList<Ch>()
        for (i in 0 until rd.length) {
            if (rd.charPage[i] != page) continue
            val ch = rd.text[i]
            if (ch.isWhitespace()) continue
            val g = rd.geoms[rd.charGeom[i]]
            val x = rd.charX[i]; val y = rd.charY[i]; val w = rd.charW[i]
            val xs = floatArrayOf(x + g.ux * g.desc, x + g.dx * w + g.ux * g.desc, x + g.ux * g.asc, x + g.dx * w + g.ux * g.asc)
            val ys = floatArrayOf(y + g.uy * g.desc, y + g.dy * w + g.uy * g.desc, y + g.uy * g.asc, y + g.dy * w + g.uy * g.asc)
            out.add(Ch(ch, xs.min(), ys.min(), xs.max(), ys.max(), y, i))
        }
        return out
    }

    private val BOX_CHARS = setOf('☐', '□', '▢', '❏', '❑', '❒', '◻', '⬜', '○', '◯')

    fun detect(doc: PDDocument, rd: ReflowDoc?, existing: List<FormField>, log: (String) -> Unit = {}): List<Found> {
        val out = ArrayList<Found>()
        for ((pi, page) in doc.pages.withIndex()) {
            val col = Collector(page)
            try { col.processPage(page) } catch (e: Throwable) { log("Erkennen S.${pi + 1}: $e"); continue }
            val box = page.cropBox
            val pw = box.width
            val cs = if (rd != null && pi < rd.pageCount) chars(rd, pi) else emptyList()
            val found = ArrayList<Found>()
            fun textIn(x0: Float, y0: Float, x1: Float, y1: Float) = cs.any { it.c != '_' && it.c != '.' && it.c != '…' && it.cx > x0 && it.cx < x1 && it.cy > y0 && it.cy < y1 }

            // 1) Kästchen: kleine quadratische Rahmen und Kästchenzeichen
            for (r in col.rects) {
                val w = r[2] - r[0]; val h = r[3] - r[1]
                if (w in 6f..22f && h in 6f..22f && abs(w - h) <= 0.3f * max(w, h) && !textIn(r[0], r[1], r[2], r[3]))
                    found.add(Found(pi, r, FieldKind.CHECK, "", tr("Kästchen")))
            }
            for (c in cs) if (c.c in BOX_CHARS) {
                val s = max(c.x1 - c.x0, c.y1 - c.y0).coerceIn(7f, 18f)
                found.add(Found(pi, floatArrayOf(c.cx - s / 2, c.cy - s / 2, c.cx + s / 2, c.cy + s / 2), FieldKind.CHECK, "", tr("Kästchenzeichen")))
            }
            // 2) leere Rahmen → Textfeld
            for (r in col.rects) {
                val w = r[2] - r[0]; val h = r[3] - r[1]
                if (w >= 40f && h in 12f..90f && w < pw * 0.95f && !textIn(r[0] + 1, r[1] + 1, r[2] - 1, r[3] - 1)) {
                    val inner = floatArrayOf(r[0] + 1.5f, r[1] + 1.5f, r[2] - 1.5f, r[3] - 1.5f)
                    found.add(Found(pi, inner, FieldKind.TEXT, "", tr("Rahmen"), multiline = h > 32f))
                }
            }
            // 3) Schreiblinien ohne Text darauf
            val lines = mergeLines(col.hLines)
            for (l in lines) {
                val w = l[2] - l[0]
                if (w < 36f || w > pw * 0.8f) continue
                // Linie gehört zu einem Rahmen (Ober-/Unterkante) → schon behandelt
                if (col.rects.any { r -> r[2] - r[0] > 20f && (abs(r[1] - l[1]) < 1.5f || abs(r[3] - l[1]) < 1.5f) && l[0] >= r[0] - 2 && l[2] <= r[2] + 2 }) continue
                if (textIn(l[0] + 2, l[1] - 2, l[2] - 2, l[1] + 13f)) continue
                // Höhe: bis zum nächsten Text bzw. zur nächsten Linie darüber, höchstens 18 pt
                var top = l[1] + 18f
                for (c in cs) if (c.cx > l[0] && c.cx < l[2] && c.y0 > l[1] + 2 && c.y0 < top) top = c.y0 - 1
                for (o in lines) if (o !== l && o[1] > l[1] + 4 && o[1] < top && o[0] < l[2] && o[2] > l[0]) top = o[1] - 1
                if (top - l[1] < 8f) continue
                found.add(Found(pi, floatArrayOf(l[0], l[1] + 1f, l[2], top), FieldKind.TEXT, "", tr("Linie")))
            }
            // 4) Unterstriche und Punktreihen im Text
            var k = 0
            while (k < cs.size) {
                val c = cs[k]
                if (c.c == '_' || c.c == '.' || c.c == '…') {
                    var j = k
                    while (j + 1 < cs.size && cs[j + 1].c == c.c && abs(cs[j + 1].base - c.base) < 1f && cs[j + 1].x0 - cs[j].x1 < 3f) j++
                    val n = j - k + 1
                    val need = if (c.c == '_') 3 else if (c.c == '…') 2 else 5
                    if (n >= need) {
                        val x0 = cs[k].x0; val x1 = cs[j].x1
                        if (x1 - x0 >= 24f) {
                            val hgt = max(12f, (c.y1 - c.y0) * 1.1f)
                            found.add(Found(pi, floatArrayOf(x0, c.base - 1f, x1, c.base - 1f + hgt), FieldKind.TEXT, "", if (c.c == '_') tr("Unterstriche") else tr("Punktreihe")))
                        }
                    }
                    k = j + 1
                } else k++
            }
            // doppelte und vorhandene Felder entfernen
            val taken = existing.flatMap { f -> f.widgets.filter { it.page == pi }.map { it.rect } }
            val unique = ArrayList<Found>()
            for (f in found.sortedByDescending { if (it.why == tr("Rahmen")) 3 else if (it.kind == FieldKind.CHECK) 2 else 1 }) {
                if (taken.any { overlap(it, f.rect) > 0.4f }) continue
                if (unique.any { overlap(it.rect, f.rect) > 0.4f }) continue
                unique.add(f)
            }
            // Namen aus der Beschriftung
            for (f in unique.sortedWith(compareByDescending<Found> { it.rect[3] }.thenBy { it.rect[0] })) out.add(f.copy(name = label(cs, f)))
        }
        log("Formularfelder erkannt: ${out.size} (${out.count { it.kind == FieldKind.TEXT }} Text, ${out.count { it.kind == FieldKind.CHECK }} Kästchen)")
        return out
    }

    /** Waagrechte Stücke auf gleicher Höhe, die sich berühren, zu einer Linie verbinden. */
    private fun mergeLines(ls: List<FloatArray>): List<FloatArray> {
        val sorted = ls.sortedWith(compareBy<FloatArray> { it[1] }.thenBy { it[0] })
        val out = ArrayList<FloatArray>()
        for (l in sorted) {
            val last = out.lastOrNull()
            if (last != null && abs(last[1] - l[1]) < 1f && l[0] <= last[2] + 1.5f) last[2] = max(last[2], l[2])
            else if (last != null && abs(last[1] - l[1]) < 1f && abs(last[0] - l[0]) < 1f && abs(last[2] - l[2]) < 1f) continue
            else out.add(l.copyOf())
        }
        return out
    }

    private fun overlap(a: FloatArray, b: FloatArray): Float {
        val ax0 = min(a[0], a[2]); val ax1 = max(a[0], a[2]); val ay0 = min(a[1], a[3]); val ay1 = max(a[1], a[3])
        val ix = max(0f, min(ax1, b[2]) - max(ax0, b[0])); val iy = max(0f, min(ay1, b[3]) - max(ay0, b[1]))
        val inter = ix * iy
        val small = min((ax1 - ax0) * (ay1 - ay0), (b[2] - b[0]) * (b[3] - b[1])).coerceAtLeast(1f)
        return inter / small
    }

    /** Beschriftung: Text links auf gleicher Höhe (Kästchen: rechts), sonst darüber; „:“ am Ende entfällt. */
    private fun label(cs: List<Ch>, f: Found): String {
        val r = f.rect
        val cy = (r[1] + r[3]) / 2f
        val tol = max(6f, (r[3] - r[1]) * 0.7f)
        fun run(sel: List<Ch>, fromRight: Boolean): String {
            if (sel.isEmpty()) return ""
            val ordered = if (fromRight) sel.sortedByDescending { it.x1 } else sel.sortedBy { it.x0 }
            val picked = ArrayList<Ch>()
            for (c in ordered) {
                val prev = picked.lastOrNull()
                if (prev != null) {
                    val gap = if (fromRight) prev.x0 - c.x1 else c.x0 - prev.x1
                    if (gap > 14f) break
                }
                picked.add(c)
                if (picked.size > 60) break
            }
            val chars = picked.sortedBy { it.x0 }
            val sb = StringBuilder()
            for ((i, c) in chars.withIndex()) {
                if (i > 0 && c.x0 - chars[i - 1].x1 > 1.8f) sb.append(' ')
                sb.append(c.c)
            }
            return sb.toString()
        }
        val sameLine = cs.filter { abs(it.cy - cy) < tol && it.c != '_' && it.c != '.' && it.c !in BOX_CHARS }
        var t = if (f.kind == FieldKind.CHECK) run(sameLine.filter { it.x0 >= r[2] - 1 && it.x0 - r[2] < 160f }, false)
            else run(sameLine.filter { it.x1 <= r[0] + 1 && r[0] - it.x1 < 200f }, true)
        if (t.isBlank() && f.kind == FieldKind.TEXT) {
            val above = cs.filter { it.y0 > r[3] - 1 && it.y0 - r[3] < 16f && it.x0 >= r[0] - 4 && it.x0 < r[2] }
            val firstLine = above.minByOrNull { it.y0 }?.let { fl -> above.filter { abs(it.cy - fl.cy) < 3f } }.orEmpty()
            t = run(firstLine, false)
        }
        t = t.trim().trimEnd(':', '*', ' ', '.').trim()
        if (t.length > 40) t = t.take(40).trim()
        return t.ifBlank { if (f.kind == FieldKind.CHECK) tr("Kästchen") else tr("Feld") }.replace('.', ' ')
    }
}
