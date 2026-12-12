package open.pdfreader.ultimate.core

import android.graphics.Path
import android.graphics.PointF
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import kotlin.math.max
import kotlin.math.min

/** V15: Farbige bzw. umrandete Kästen einer Seite (Benutzerraum, y nach oben). fill/stroke = ARGB oder 0. */
data class PdfBoxShape(val page: Int, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val fill: Int, val stroke: Int) {
    val area get() = (x1 - x0) * (y1 - y0)
    fun contains(ax0: Float, ay0: Float, ax1: Float, ay1: Float, tol: Float = 2f) =
        ax0 >= x0 - tol && ax1 <= x1 + tol && ay0 >= y0 - tol && ay1 <= y1 + tol
}

/** V43 (B): waagrechte Linie einer Seite (Benutzerraum): von [x0] bis [x1] auf Höhe [y], Dicke [h]. */
data class PdfRule(val page: Int, val x0: Float, val x1: Float, val y: Float, val h: Float)

/**
 * Sammelt gefüllte/umrandete Pfade einer Seite (Hintergrundkästen von Textblöcken). Texte werden übersprungen.
 * Gefiltert werden Seitenhintergründe (fast ganze Seite), weiße Flächen ohne Rand, Linien und Kleinstflächen.
 */
class PageBoxCollector(private val pageIndex: Int, page: PDPage) : PDFGraphicsStreamEngine(page) {
    val boxes = ArrayList<PdfBoxShape>()
    /** V43: waagrechte Linien (Striche durch bzw. unter Text): einzelne Liniensegmente bzw. sehr flache Rechtecke. */
    val rules = ArrayList<PdfRule>()
    private val segs = ArrayList<FloatArray>()
    private val pageArea = page.cropBox.let { it.width * it.height }.coerceAtLeast(1f)
    private var x0 = Float.MAX_VALUE; private var y0 = Float.MAX_VALUE
    private var x1 = -Float.MAX_VALUE; private var y1 = -Float.MAX_VALUE
    private val cur = PointF()

    private fun add(x: Float, y: Float) { x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y) }
    private fun reset() { x0 = Float.MAX_VALUE; y0 = Float.MAX_VALUE; x1 = -Float.MAX_VALUE; y1 = -Float.MAX_VALUE }

    override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {
        add(p0.x, p0.y); add(p1.x, p1.y); add(p2.x, p2.y); add(p3.x, p3.y); cur.set(p0.x, p0.y)
        val ry0 = min(min(p0.y, p1.y), min(p2.y, p3.y)); val ry1 = max(max(p0.y, p1.y), max(p2.y, p3.y))
        val rx0 = min(min(p0.x, p1.x), min(p2.x, p3.x)); val rx1 = max(max(p0.x, p1.x), max(p2.x, p3.x))
        if (ry1 - ry0 <= 3f && rx1 - rx0 >= 2.5f) segs.add(floatArrayOf(rx0, rx1, (ry0 + ry1) / 2f, ry1 - ry0, 1f))
    }
    override fun moveTo(x: Float, y: Float) { add(x, y); cur.set(x, y) }
    override fun lineTo(x: Float, y: Float) {
        if (abs(y - cur.y) < 0.4f && abs(x - cur.x) >= 2.5f) segs.add(floatArrayOf(min(x, cur.x), max(x, cur.x), (y + cur.y) / 2f, 0f, 0f))
        add(x, y); cur.set(x, y)
    }
    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { add(x3, y3); add((x1 + x2) / 2f, (y1 + y2) / 2f); cur.set(x3, y3) }
    override fun getCurrentPoint(): PointF = PointF(cur.x, cur.y)
    override fun closePath() {}
    override fun endPath() { segs.clear(); reset() }
    override fun strokePath() = finish(fill = false, stroke = true)
    override fun fillPath(windingRule: Path.FillType) = finish(fill = true, stroke = false)
    override fun fillAndStrokePath(windingRule: Path.FillType) = finish(fill = true, stroke = true)
    override fun shadingFill(shadingName: COSName) {}
    override fun drawImage(pdImage: PDImage) {}
    override fun clip(windingRule: Path.FillType) {}
    /** Text interessiert hier nicht (spart das Laden der Glyphen). */
    override fun showText(string: ByteArray) {}

    private fun rgb(fillColor: Boolean): Int = try {
        val gs = graphicsState
        val c = if (fillColor) gs.nonStrokingColor else gs.strokingColor
        val alpha = if (fillColor) gs.nonStrokeAlphaConstant else gs.alphaConstant
        if (c.isPattern || alpha < 0.2) 0 else c.toRGB() or 0xFF000000.toInt()
    } catch (_: Throwable) { 0 }

    private fun finish(fill: Boolean, stroke: Boolean) {
        // V43: Linien – gestrichene Segmente (Strichstärke bis 3 pt) bzw. gefüllte flache Rechtecke; nicht weiß
        if (segs.isNotEmpty()) {
            val lw = (graphicsState.lineWidth * scale()).let { if (it <= 0f) 0.5f else it }
            val visible = (stroke && rgb(false).let { it != 0 && !nearWhite(it) }) || (fill && rgb(true).let { it != 0 && !nearWhite(it) })
            if (visible) for (sg in segs) {
                val isRect = sg[4] == 1f
                if (isRect && !fill) continue
                if (!isRect && (!stroke || lw > 3f)) continue
                rules.add(PdfRule(pageIndex, sg[0], sg[1], sg[2], if (isRect) sg[3] else lw))
            }
            segs.clear()
        }
        if (x0 > x1 || y0 > y1) { reset(); return }
        val w = x1 - x0; val h = y1 - y0
        var f = if (fill) rgb(true) else 0
        var s = if (stroke) rgb(false) else 0
        if (f != 0 && nearWhite(f)) f = 0
        if (s != 0 && (nearWhite(s) || (graphicsState.lineWidth * scale()) < 0.2f)) s = 0
        val ok = (f != 0 || s != 0) && w >= 30f && h >= 10f && w * h <= 0.6f * pageArea
        if (ok) {
            val b = PdfBoxShape(pageIndex, x0, y0, x1, y1, f, s)
            val dup = boxes.indexOfFirst { abs(it.x0 - b.x0) < 1f && abs(it.y0 - b.y0) < 1f && abs(it.x1 - b.x1) < 1f && abs(it.y1 - b.y1) < 1f }
            if (dup >= 0) {
                val o = boxes[dup]
                boxes[dup] = o.copy(fill = if (b.fill != 0) b.fill else o.fill, stroke = if (b.stroke != 0) b.stroke else o.stroke)
            } else boxes.add(b)
        }
        reset()
    }

    private fun scale(): Float = try { graphicsState.currentTransformationMatrix.scalingFactorX } catch (_: Throwable) { 1f }
    private fun abs(v: Float) = kotlin.math.abs(v)

    companion object {
        fun nearWhite(c: Int) = ((c shr 16) and 255) > 246 && ((c shr 8) and 255) > 246 && (c and 255) > 246

        fun collect(doc: com.tom_roush.pdfbox.pdmodel.PDDocument, log: (String) -> Unit = {}): Map<Int, List<PdfBoxShape>> = collectAll(doc, log).first

        /** V43: Kästen und waagrechte Linien je Seite. */
        fun collectAll(doc: com.tom_roush.pdfbox.pdmodel.PDDocument, log: (String) -> Unit = {}): Pair<Map<Int, List<PdfBoxShape>>, Map<Int, List<PdfRule>>> {
            val out = HashMap<Int, List<PdfBoxShape>>()
            val lines = HashMap<Int, List<PdfRule>>()
            for ((i, p) in doc.pages.withIndex()) {
                try {
                    val c = PageBoxCollector(i, p); c.processPage(p)
                    if (c.boxes.isNotEmpty()) out[i] = c.boxes
                    if (c.rules.isNotEmpty()) lines[i] = c.rules
                } catch (e: Throwable) { log("Kästen S.${i + 1}: $e") }
            }
            return out to lines
        }
    }
}
