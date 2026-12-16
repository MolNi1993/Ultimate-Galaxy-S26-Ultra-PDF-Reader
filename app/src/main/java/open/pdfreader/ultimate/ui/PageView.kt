package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import open.pdfreader.ultimate.core.AnnotationFilter
import open.pdfreader.ultimate.core.Geo
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.PageBox
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DocSession
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Seitenansicht: gerenderte PDF-Seiten mit Einzel-/Doppelseiten, kontinuierlich oder seitenweise, vertikal oder
 * horizontal, rechts-nach-links, Zoom, Anpassen an Breite/Höhe. Anmerkungen werden darüber gezeichnet und mit
 * Stift/Finger erstellt, ausgewählt, verschoben und in der Größe geändert.
 */
class PageView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    interface Host {
        fun session(): DocSession?
        /** Werkzeug für diese Berührung (null = blättern/zoomen). */
        fun toolFor(pen: Boolean, button: Boolean): Tool?
        fun style(t: Tool): ToolStyle
        fun snapAngles(): Boolean
        fun palmRejection(): Boolean
        fun tapTurn(): Boolean
        fun onTapContent(page: Int, ux: Float, uy: Float, offset: Int, pen: Boolean)
        fun onLongPressText(page: Int, offset: Int)
        fun onTextTool(tool: Tool, anchor: Int, focus: Int, tap: Boolean, pen: Boolean)
        /** V20: Text-Werkzeug auf weißer, textfreier Fläche angetippt – Markieren beenden, nichts Neues markieren. */
        fun onTextBlank(pen: Boolean) {}
        fun onSmartArea(page: Int, rect: FloatArray, tool: Tool)
        fun onInk(page: Int, stroke: FloatArray, tool: Tool, pressure: FloatArray? = null)
        fun onShapeCreated(s: Shape, tool: Tool)
        fun onShapeEdited(before: Shape, after: Shape)
        fun onMarkResize(markId: String, anchor: Int, focus: Int)
        fun onTextSelection(span: Span?)
        fun onErase(page: Int, ux: Float, uy: Float, tol: Float, final: Boolean)
        fun onPageChanged(page: Int)
        fun onMultiSelect(ids: Set<String>, tap: Boolean) {}
        fun onUserScroll()
        fun onViewMoved()
        fun log(msg: String)
        /** V4: Bild/Stempel/Unterschrift/Unterschriftsfeld platzieren (rect = aufgezogen, sonst null). */
        fun onPlace(tool: Tool, page: Int, rect: FloatArray?, at: FloatArray) {}
        /** V39: langer Druck auf Link oder Formularfeld – auswählen (true = übernommen, dann kann gleich verschoben werden). */
        fun onLongPressObject(page: Int, ux: Float, uy: Float): Boolean = false
        /** V39 (Punkt 7): Ausschnitt-Werkzeug – 0 Rechteck, 1 frei, 2 Bilder. */
        fun snapshotMode(): Int = 0
        fun onSnapshot(rect: RectF, lasso: FloatArray?) {}
        fun onSnapshotTap(x: Float, y: Float) {}
        /** V17: Punkte eines Polygons/einer Polylinie geändert (Xodo-Leiste „FERTIG“). */
        fun onPolyChanged() {}
        /** V33: Text gebraucht, aber die Lesemodus-Fassung ist noch nicht vorbereitet. */
        fun onNeedText() {}
        /**
         * V40 (Punkt 5): Formularfeld beim Verschieben an einer Textzeile ausrichten – (neues Rechteck, Hilfslinie
         * [x0, y, x1] im Benutzerraum) oder null.
         */
        fun snapFieldRect(page: Int, rect: FloatArray): Pair<FloatArray, FloatArray>? = null
    }

    data class Cfg(
        val spread: Int = 1,          // 1 Einzel, 2 Doppel, 3 Doppel mit Titelseite
        val continuous: Boolean = true,
        val horizontal: Boolean = false,
        val rtl: Boolean = false,
        val fit: Int = 0,             // 0 Breite, 1 Höhe, 2 ganze Seite
        val keepZoom: Boolean = false,
    )

    var host: Host? = null
    var cfg = Cfg()
        set(v) { val p = currentPage; field = v; relayout(); goToPage(p, false) }
    val queue = PageRenderQueue { invalidate() }
    private val draw = ShapeDraw(ctx)
    private var boxes: List<PageBox> = emptyList()
    private val d = resources.displayMetrics.density

    // Layout
    private var units: List<IntArray> = emptyList()
    private val pageRect = HashMap<Int, RectF>()
    private var s = 1f                  // Layout-px je pt
    private var contentW = 0f
    private var contentH = 0f
    var zoom = 1f
        private set
    private var sx = 0f                 // Scroll (Bildschirm-px)
    private var sy = 0f
    private var unitIndex = 0           // seitenweise: aktuelle Einheit
    var currentPage = 0
        private set
    private val gap get() = 2f * d
    private val margin get() = if (fullscreen) 0f else 6f * d
    var fullscreen = false
        set(value) {
            if (value == field) return
            field = value
            if (isLaidOut && isShown) { if (holdingScreen()) resizeKeepingScreen(width, height) else resizeAroundPageAnchor(width, height) }
        }

    /**
     * V15 (wie Xodo): Beim Umschalten des Vollbilds bleibt der Inhalt an seiner Stelle auf dem Bildschirm – gleiche Größe,
     * gleiche Lage; es wird nur oben/unten mehr bzw. weniger sichtbar. Bis zu diesem Zeitpunkt (uptimeMillis) werden
     * Größen- und Lageänderungen der Ansicht entsprechend ausgeglichen (Leisten, Systemleisten, Einblend-Animation).
     */
    var holdScreenUntil = 0L
    private fun holdingScreen() = hasScreenLoc && android.os.SystemClock.uptimeMillis() < holdScreenUntil
    private val screenLoc = IntArray(2)
    private var hasScreenLoc = false
    private fun rememberScreenLoc() { getLocationOnScreen(screenLoc); hasScreenLoc = isLaidOut && width > 0 }

    /** Inhalt bleibt auf dem Bildschirm stehen: gleicher Gesamtmaßstab, Verschiebung um die Lageänderung der Ansicht. */
    private fun resizeKeepingScreen(ow: Int, oh: Int) {
        val page = currentPage
        val now = IntArray(2); getLocationOnScreen(now)
        val dx = (now[0] - screenLoc[0]).toFloat(); val dy = (now[1] - screenLoc[1]).toFloat()
        val ax = ow / 2f; val ay = oh / 2f
        if (screenRect(page) == null) { resizeAroundPageAnchor(ow, oh); return }
        val anchor = toUser(page, ax, ay)
        val oldS = s
        relayout()
        // Gleiche Breite (Hochformat: nur Leisten oben/unten) → gleiche Größe wie vorher, nichts springt.
        // Ändert sich die Breite (Querformat mit seitlichen Systemleisten), wird wie bisher neu eingepasst – der Punkt
        // in der Bildmitte bleibt dabei an seiner Stelle.
        if (ow == width && s > 0f && oldS > 0f) zoom = (zoom * oldS / s).coerceIn(0.5f, 8f).let { if (kotlin.math.abs(it - 1f) < 0.003f) 1f else it }
        val m = userToScreen(page) ?: run { goToPage(page, false); return }
        scroller.forceFinished(true)
        m.mapPoints(anchor)
        sx += anchor[0] - (ax - dx)
        sy += anchor[1] - (ay - dy)
        clamp()
        screenLoc[0] = now[0]; screenLoc[1] = now[1]
        updateCurrentPage()
        invalidate()
        scheduleDetail()
        host?.onViewMoved()
    }

    // Auswahl/Markierungen (vom Host gesetzt)
    var multiIds: Set<String> = emptySet()
        set(value) { field = value; invalidate() }
    private var marquee: RectF? = null
    /** V17: Lasso-Umrandung (Bildschirmkoordinaten). */
    private val lasso = ArrayList<Float>()

    var selShapeId: String? = null
        set(v) { field = v; invalidate() }
    var selMarkId: String? = null
        set(v) { field = v; invalidate() }
    var textSel: Span? = null
        set(v) { field = v; invalidate() }
    var searchHits: List<Span> = emptyList()
        set(v) { field = v; invalidate() }
    var currentHit: Span? = null
        set(v) { field = v; invalidate() }
    var speakSpan: Span? = null
        set(v) { field = v; invalidate() }
    private var markQuads: Map<Int, List<Pair<Mark, List<FloatArray>>>> = emptyMap()

    fun setDocument(b: List<PageBox>, r: Rasterizer?) {
        shownBase.clear()
        boxes = b
        queue.setRasterizer(r)
        relayout()
        invalidateMarks()
    }

    fun setRasterizer(r: Rasterizer?) { shownBase.clear(); queue.setRasterizer(r); invalidate() }

    fun invalidateMarks() {
        val ses = host?.session() ?: run { markQuads = emptyMap(); invalidate(); return }
        val map = HashMap<Int, MutableList<Pair<Mark, List<FloatArray>>>>()
        val filter = ses.annotationFilter
        for (m in ses.marks) {
            if (!filter.inDocument(m.type.label(), m.color)) continue
            val per = HashMap<Int, MutableList<FloatArray>>()
            for (sp in m.spans) for ((p, q) in Geometry.quads(ses.rd, sp.start, sp.end)) per.getOrPut(p) { ArrayList() }.addAll(q)
            for ((p, q) in per) map.getOrPut(p) { ArrayList() }.add(m to q)
        }
        markQuads = map
        invalidate()
    }

    // ------------------------------------------------------------------ Layout

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (ow > 0 && oh > 0 && holdingScreen()) resizeKeepingScreen(ow, oh) else resizeAroundPageAnchor(ow, oh) }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!holdingScreen()) { rememberScreenLoc(); return }
        // nur Lageänderung ohne Größenänderung (z. B. Leiste oben weg, unten dazu): ebenfalls ausgleichen
        if (holdingScreen()) {
            val now = IntArray(2); getLocationOnScreen(now)
            if (now[0] != screenLoc[0] || now[1] != screenLoc[1]) {
                sx += now[0] - screenLoc[0]; sy += now[1] - screenLoc[1]
                screenLoc[0] = now[0]; screenLoc[1] = now[1]
                clamp(); updateCurrentPage(); invalidate(); host?.onViewMoved()
            }
        }
    }

    private fun resizeAroundPageAnchor(ow: Int, oh: Int) {
        val page = currentPage
        val oldRect = screenRect(page)
        val anchor = oldRect?.takeIf { ow > 0 && oh > 0 }?.let {
            val x = (ow / 2f).coerceIn(it.left, it.right)
            val y = 0f.coerceIn(it.top, it.bottom)
            toUser(page, x, y)
        }
        relayout()
        val matrix = userToScreen(page)
        if (oldRect == null || anchor == null || matrix == null) {
            goToPage(page, false)
            return
        }
        scroller.forceFinished(true)
        matrix.mapPoints(anchor)
        sx += anchor[0] - (ow / 2f).coerceIn(oldRect.left, oldRect.right).coerceAtMost(width.toFloat())
        sy += anchor[1] - 0f.coerceIn(oldRect.top, oldRect.bottom).coerceAtMost(height.toFloat())
        clamp()
        queue.clearDetails()
        updateCurrentPage()
        scheduleDetail()
        host?.onViewMoved()
    }

    private fun buildUnits(): List<IntArray> {
        val n = boxes.size
        val out = ArrayList<IntArray>()
        var i = 0
        when (cfg.spread) {
            2 -> while (i < n) { out.add(if (i + 1 < n) intArrayOf(i, i + 1) else intArrayOf(i)); i += 2 }
            3 -> { if (n > 0) out.add(intArrayOf(0)); i = 1; while (i < n) { out.add(if (i + 1 < n) intArrayOf(i, i + 1) else intArrayOf(i)); i += 2 } }
            else -> for (k in 0 until n) out.add(intArrayOf(k))
        }
        return if (cfg.rtl) out.map { it.reversedArray() } else out
    }

    private fun unitW(u: IntArray) = u.sumOf { boxes[it].dispW.toDouble() }.toFloat() + gap / max(s, 1e-3f) * (u.size - 1) * 0f + 6f * (u.size - 1)
    private fun unitH(u: IntArray) = u.maxOf { boxes[it].dispH }

    fun relayout() {
        pageRect.clear()
        if (boxes.isEmpty() || width == 0 || height == 0) return
        units = buildUnits()
        val maxW = units.maxOf { unitW(it) }
        val maxH = units.maxOf { unitH(it) }
        val sw = (width - 2 * margin) / maxW
        val sh = (height - 2 * margin) / maxH
        s = when (cfg.fit) { 1 -> sh; 2 -> min(sw, sh); else -> sw }
        if (cfg.horizontal && cfg.fit == 0 && cfg.continuous) s = min(sw, sh * 3f)
        val visible = if (cfg.continuous) units.indices.toList() else listOf(unitIndex.coerceIn(0, units.size - 1))
        if (!cfg.continuous) unitIndex = unitIndex.coerceIn(0, max(0, units.size - 1))
        if (!cfg.horizontal || !cfg.continuous) {
            var y = margin
            val cw = max(width.toFloat(), maxW * s + 2 * margin)
            for (ui in visible) {
                val u = units[ui]
                val uw = unitW(u) * s; val uh = unitH(u) * s
                var x = (cw - uw) / 2f
                val oy = if (!cfg.continuous) max(margin, (height - uh) / 2f) else y
                for (p in u) {
                    val b = boxes[p]
                    val ph = b.dispH * s
                    pageRect[p] = RectF(x, oy + (uh - ph) / 2f, x + b.dispW * s, oy + (uh - ph) / 2f + ph)
                    x += b.dispW * s + 6f * s
                }
                y = oy + uh + gap
            }
            contentW = cw
            contentH = if (cfg.continuous) y - gap + margin else max(height.toFloat(), (pageRect.values.maxOfOrNull { it.bottom } ?: 0f) + margin)
        } else {
            val ch = max(height.toFloat(), maxH * s + 2 * margin)
            val order = if (cfg.rtl) visible.reversed() else visible
            var x = margin
            for (ui in order) {
                val u = units[ui]
                val uh = unitH(u) * s
                val y0 = (ch - uh) / 2f
                for (p in u) {
                    val b = boxes[p]
                    val ph = b.dispH * s
                    pageRect[p] = RectF(x, y0 + (uh - ph) / 2f, x + b.dispW * s, y0 + (uh - ph) / 2f + ph)
                    x += b.dispW * s + 6f * s
                }
                x += gap - 6f * s
            }
            contentW = x - gap + margin + 6f * s
            contentH = ch
        }
        clamp()
        invalidate()
    }

    private fun clamp() {
        val cw = contentW * zoom; val ch = contentH * zoom
        sx = if (cw <= width) (cw - width) / 2f else sx.coerceIn(0f, cw - width)
        sy = if (ch <= height) (ch - height) / 2f else sy.coerceIn(0f, ch - height)
    }

    /** Matrix Benutzerraum → Bildschirm für eine Seite (null = nicht ausgelegt). */
    fun userToScreen(p: Int): Matrix? {
        val r = pageRect[p] ?: return null
        val b = boxes[p]
        val src = floatArrayOf(b.llx, b.lly, b.urx, b.lly, b.llx, b.ury)
        val dst = FloatArray(6)
        for (k in 0 until 3) {
            val dp = b.toDisplay(src[2 * k], src[2 * k + 1])
            dst[2 * k] = (r.left + dp[0] * s) * zoom - sx
            dst[2 * k + 1] = (r.top + dp[1] * s) * zoom - sy
        }
        return Matrix().apply { setPolyToPoly(src, 0, dst, 0, 3) }
    }

    fun screenRect(p: Int): RectF? = pageRect[p]?.let { RectF(it.left * zoom - sx, it.top * zoom - sy, it.right * zoom - sx, it.bottom * zoom - sy) }

    /** Seite und Benutzerkoordinaten unter einem Bildschirmpunkt. */
    fun hitPage(x: Float, y: Float, nearest: Boolean = false): Triple<Int, Float, Float>? {
        var best = -1; var bestD = Float.MAX_VALUE
        for ((p, _) in pageRect) {
            val r = screenRect(p) ?: continue
            val dd = if (r.contains(x, y)) 0f else hypot(max(0f, max(r.left - x, x - r.right)), max(0f, max(r.top - y, y - r.bottom)))
            if (dd < bestD) { bestD = dd; best = p }
        }
        if (best < 0 || (!nearest && bestD > 0f)) return null
        val inv = Matrix(); userToScreen(best)?.invert(inv) ?: return null
        val pt = floatArrayOf(x, y); inv.mapPoints(pt)
        return Triple(best, pt[0], pt[1])
    }

    private fun userScale(p: Int) = s * zoom

    // ------------------------------------------------------------------ Navigation

    val pageCount get() = boxes.size

    fun goToPage(p: Int, animate: Boolean = false) {
        if (boxes.isEmpty()) return
        if (!animate) scroller.forceFinished(true)
        val page = p.coerceIn(0, boxes.size - 1)
        if (!cfg.continuous) {
            val ui = units.indexOfFirst { page in it }.coerceAtLeast(0)
            if (ui != unitIndex || pageRect[page] == null) {
                unitIndex = ui
                if (!cfg.keepZoom) zoom = 1f
                relayout()
            }
            sy = 0f; sx = 0f; clamp()
        } else {
            val r = pageRect[page] ?: return
            if (!cfg.keepZoom && page != currentPage) zoom = 1f
            if (cfg.horizontal) sx = r.left * zoom - margin else sy = r.top * zoom - margin
            clamp()
        }
        queue.clearDetails()
        updateCurrentPage()
        invalidate(); scheduleDetail()
        host?.onViewMoved()
    }

    fun nextPage(dir: Int) {
        if (!cfg.continuous) {
            val ni = (unitIndex + dir).coerceIn(0, units.size - 1)
            if (ni != unitIndex) goToPage(units[ni].first())
        } else goToPage(currentPage + dir * (if (cfg.spread == 1) 1 else 2))
    }

    private fun updateCurrentPage() {
        var best = currentPage; var bestA = -1f
        val view = RectF(0f, 0f, width.toFloat(), height.toFloat())
        for ((p, _) in pageRect) {
            val r = screenRect(p) ?: continue
            val i = RectF()
            if (i.setIntersect(r, view)) { val a = i.width() * i.height(); if (a > bestA + 1f || (abs(a - bestA) <= 1f && p < best)) { bestA = a; best = p } }
        }
        if (best != currentPage) { currentPage = best; host?.onPageChanged(best) }
    }

    /** V18: Ansicht senkrecht verschieben (z. B. damit eine Anmerkung über dem Stil-Blatt sichtbar bleibt). */
    fun panBy(dy: Float) {
        if (dy == 0f) return
        scroller.forceFinished(true)
        sy += dy
        clamp(); updateCurrentPage(); queue.clearDetails(); invalidate(); scheduleDetail(); host?.onViewMoved()
    }

    fun scrollToUser(page: Int, ux: Float, uy: Float) {
        scroller.forceFinished(true)
        if (!cfg.continuous && units.getOrNull(unitIndex)?.contains(page) != true) goToPage(page)
        val m = userToScreen(page) ?: return
        val pt = floatArrayOf(ux, uy); m.mapPoints(pt)
        if (pt[1] < height * 0.15f || pt[1] > height * 0.8f) sy += pt[1] - height * 0.3f
        if (pt[0] < 0 || pt[0] > width) sx += pt[0] - width * 0.4f
        clamp(); updateCurrentPage(); queue.clearDetails(); invalidate(); scheduleDetail(); host?.onViewMoved()
    }

    private fun zoomTo(nz: Float, fx: Float, fy: Float) {
        val z = nz.coerceIn(0.5f, 8f)
        sx = (sx + fx) * z / zoom - fx
        sy = (sy + fy) * z / zoom - fy
        zoom = z
        clamp(); updateCurrentPage(); invalidate(); host?.onViewMoved()
    }

    fun zoomBy(f: Float) { zoomTo(zoom * f, width / 2f, height / 2f); scheduleDetail() }
    fun resetZoom() { zoomTo(1f, width / 2f, height / 2f); scheduleDetail() }

    private val scroller = OverScroller(ctx)
    private var flingX = false
    private var flingY = false
    private var overdragX = 0f
    private var overdragY = 0f
    private var pageTurned = false
    private var pinched = false
    private var navigationTapBlocked = false

    private val scaleDet = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(det: ScaleGestureDetector): Boolean { pinched = true; return true }
        override fun onScale(det: ScaleGestureDetector): Boolean { zoomTo(zoom * det.scaleFactor, det.focusX, det.focusY); queue.clearDetails(); return true }
        override fun onScaleEnd(det: ScaleGestureDetector) { scheduleDetail() }
    })

    private val gest = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); overdragX = 0f; overdragY = 0f; pageTurned = false; pinched = false; return true }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaleDet.isInProgress) return true
            host?.onUserScroll()
            val bx = sx; val by = sy
            sx += dx; sy += dy; clamp()
            if (!cfg.continuous) {
                overdragX += dx - (sx - bx)
                overdragY += dy - (sy - by)
            }
            updateCurrentPage(); invalidate(); host?.onViewMoved()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (!cfg.continuous && !pinched) {
                val dx = e2.x - downX
                val dy = e2.y - downY
                if (abs(dy) > abs(dx) && abs(vy) > 600f && abs(dy) > 14f * d) {
                    val room = if (dy < 0) contentH * zoom - height - sy else sy
                    if (room < 1f) { turnPaged(if (dy < 0) 1 else -1); return true }
                }
                if (abs(dx) > abs(dy) && contentW * zoom <= width + 1f) return true
            }
            val maxX = (contentW * zoom - width).toInt().coerceAtLeast(0)
            val maxY = (contentH * zoom - height).toInt().coerceAtLeast(0)
            val startX = sx.toInt().coerceIn(0, maxX)
            val startY = sy.toInt().coerceIn(0, maxY)
            flingX = maxX > 0 && vx != 0f
            flingY = maxY > 0 && vy != 0f
            if (!flingX && !flingY) return true
            scroller.fling(startX, startY, if (flingX) -vx.toInt() else 0,
                if (flingY) -vy.toInt() else 0, 0, maxX, 0, maxY)
            removeCallbacks(detailRunnable)
            postInvalidateOnAnimation()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomTo(if (zoom > 1.3f) 1f else 2.5f, e.x, e.y); scheduleDetail(); return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val h = host ?: return false
            if (navigationTapBlocked) return true
            if (!cfg.continuous && h.tapTurn() && zoom <= 1.05f) {
                val zone = width * 0.18f
                if (e.x < zone) { turn(if (cfg.rtl) 1 else -1); return true }
                if (e.x > width - zone) { turn(if (cfg.rtl) -1 else 1); return true }
            }
            tapAt(e.x, e.y, false)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (scaleDet.isInProgress) return
            val (p, ux, uy) = hitPage(e.x, e.y) ?: return
            // V39 (Videos 1b, 2): Link bzw. Formularfeld lange drücken = auswählen; Weiterziehen verschiebt es gleich
            if (g == G.NAV && host?.onLongPressObject(p, ux, uy) == true) {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (beginMove(e.x, e.y)) { g = G.EDIT_MOVE; longPressMove = true; moved = false; downX = e.x; downY = e.y; parent?.requestDisallowInterceptTouchEvent(true) }
                invalidate()
                return
            }
            if (host?.session()?.reflowReady == false) { host?.onNeedText(); return }
            val off = charOffsetAt(p, ux, uy, strict = true)
            if (off >= 0) { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); host?.onLongPressText(p, off) }
        }
    })

    private fun turn(dir: Int) {
        val d2 = if (cfg.rtl && cfg.horizontal) -dir else dir
        nextPage(d2)
        host?.onUserScroll()
    }

    private fun tapAt(x: Float, y: Float, pen: Boolean) {
        val (p, ux, uy) = hitPage(x, y) ?: run { host?.onTapContent(-1, 0f, 0f, -1, pen); return }
        host?.onTapContent(p, ux, uy, charOffsetAt(p, ux, uy, strict = true), pen)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            if (flingX) sx = scroller.currX.toFloat()
            if (flingY) sy = scroller.currY.toFloat()
            clamp()
            updateCurrentPage(); host?.onViewMoved()
            if (scroller.isFinished) {
                invalidate()
                scheduleDetail()
            } else postInvalidateOnAnimation()
        }
    }

    // ------------------------------------------------------------------ Text-Trefferprüfung

    /** Zeichen-Offset (Grenze) an einer Stelle der Seite; strict = nur, wenn wirklich Text getroffen ist. */
    fun charOffsetAt(page: Int, ux: Float, uy: Float, strict: Boolean = false): Int {
        val ses = host?.session() ?: return -1
        val rd = ses.rd
        val chars = ses.charsByPage.getOrNull(page) ?: return -1
        if (chars.isEmpty()) return -1
        var best = -1; var bestScore = Float.MAX_VALUE; var bestT = 0f; var inside = false
        for (i in chars) {
            val g = rd.geoms[rd.charGeom[i]]
            val ox = ux - rd.charX[i]; val oy = uy - rd.charY[i]
            val t = ox * g.dx + oy * g.dy
            val n = ox * g.ux + oy * g.uy
            val w = rd.charW[i]
            val dt = if (t < 0) -t else if (t > w) t - w else 0f
            val dn = if (n < g.desc) g.desc - n else if (n > g.asc) n - g.asc else 0f
            val score = dt + dn * 3f
            if (score < bestScore) { bestScore = score; best = i; bestT = t; inside = dt == 0f && dn == 0f }
            if (score == 0f) break
        }
        if (best < 0) return -1
        if (strict && !inside && bestScore > 6f) return -1
        return if (bestT > rd.charW[best] / 2f) best + 1 else best
    }

    /**
     * V20: Liegt der Punkt (Benutzerkoordinaten) auf Text? Kleine Toleranz für die Stiftspitze
     * (ca. 8 dp waagerecht, 5 dp senkrecht); Abstände zwischen Absätzen und Ränder zählen als weiße Fläche.
     */
    fun onText(page: Int, ux: Float, uy: Float): Boolean {
        val ses = host?.session() ?: return false
        val rd = ses.rd
        val chars = ses.charsByPage.getOrNull(page) ?: return false
        val k = userScale(page).coerceAtLeast(1e-3f)
        val tolT = 8f * d / k; val tolN = 5f * d / k
        for (i in chars) {
            if (rd.text.getOrNull(i)?.isWhitespace() != false) continue
            val g = rd.geoms[rd.charGeom[i]]
            val ox = ux - rd.charX[i]; val oy = uy - rd.charY[i]
            val t = ox * g.dx + oy * g.dy
            val n = ox * g.ux + oy * g.uy
            val w = rd.charW[i]
            val dt = if (t < 0) -t else if (t > w) t - w else 0f
            val dn = if (n < g.desc) g.desc - n else if (n > g.asc) n - g.asc else 0f
            if (dt <= tolT && dn <= tolN) return true
        }
        return false
    }

    // ------------------------------------------------------------------ Eingabe

    private enum class G { NONE, NAV, TOOL, MARK_PAN, HANDLE, EDIT_MOVE, IGNORE }
    private var g = G.NONE
    private var tool: Tool? = null
    private var penDown = false
    private var lastPenUp = 0L
    private var downX = 0f; private var downY = 0f
    private var lastPanY = 0f
    private var penPanAllowed = false
    private var moved = false
    private var tPage = -1
    private val ink = ArrayList<Float>()
    /** V16: Stiftdruck je Punkt (Xodo „Druck“). */
    private val inkPr = ArrayList<Float>()
    private var curPressure = 0.5f
    private fun isInk(t: Tool) = t == Tool.PEN || t == Tool.MARKER || t == Tool.SMART_PEN
    /** V16: Radierer als Kreis (Durchmesser = Strich in pt, wie Xodo). */
    private var eraserAt: FloatArray? = null
    private val eraserPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** V16: Radieren mit der S-Pen-Taste löscht wie bisher alles (Markierungen, Formen); „Nur Tinte“/Pixel gelten für das Werkzeug. */
    var erasingWithButton = false
        private set
    private fun eraserRadius(page: Int): Float = max((host?.style(Tool.ERASER)?.width ?: 10f) / 2f, 4f / userScale(page).coerceAtLeast(0.01f))
    private var dragStart: FloatArray? = null
    private var dragNow: FloatArray? = null
    private var textAnchor = -1
    private var textFocus = -1
    private var textPreview: Triple<Span, MarkType?, Int>? = null
    /** V20: Stift/Finger setzte mit einem Text-Werkzeug auf Text (nicht auf weiße Fläche) auf. */
    private var textDownOnText = true
    private val poly = ArrayList<Float>()
    private var polyPage = -1
    private var polyTool: Tool? = null
    private var lastPolyTap = 0L
    private var hover: FloatArray? = null
    // Bearbeiten
    private var handleKind = -1        // 0..7 Rahmen, 100/101 Linienenden, 200+ Eckpunkte, 300/301 Textanfasser
    private var editOrig: Shape? = null
    private var editNow: Shape? = null
    private var grabDx = 0f; private var grabDy = 0f
    private var fixedOffset = -1
    private var handleSpan: Span? = null
    val editingMarkRange get() = handleKind >= 300

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val h = host ?: return false
        val a = ev.actionMasked
        if (a == MotionEvent.ACTION_DOWN && touchGate?.invoke(ev) == true) { g = G.IGNORE; return true }
        if (a == MotionEvent.ACTION_DOWN) {
            navigationTapBlocked = !scroller.isFinished || ev.buttonState != 0 ||
                ev.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER
            scroller.forceFinished(true)
            val tt = ev.getToolType(0)
            val pen = tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER
            val button = ev.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0 || tt == MotionEvent.TOOL_TYPE_ERASER
            val stylusActive = penDown || (lastPenUp > 0L && SystemClock.uptimeMillis() - lastPenUp < 300)
            downX = ev.x; downY = ev.y; moved = false
            penPanAllowed = false
            tool = h.toolFor(pen, button)
            erasingWithButton = pen && button && tool == Tool.ERASER
            g = when {
                !pen && h.palmRejection() && stylusActive -> G.IGNORE
                pen && button && tool == Tool.ERASER -> G.TOOL
                pen && button && tool == null -> G.NAV
                tool == Tool.MULTI || tool == Tool.LASSO || tool?.isSnapshot == true -> G.TOOL
                beginHandle(ev.x, ev.y) -> G.HANDLE
                beginMove(ev.x, ev.y) -> G.EDIT_MOVE
                tool != null && tool != Tool.SELECT -> G.TOOL
                else -> G.NAV
            }
            penPanAllowed = pen && !button && tool?.isText == true && g == G.TOOL && visibleMarkRect() != null
            if (pen && g != G.NAV && g != G.IGNORE) penDown = true
            h.log(tr("Seitenansicht: {1}{2} → {3}{4}", if (pen) tr("Stift") else tr("Finger"), if (button) "+Taste" else "", g.name.lowercase(), if (g == G.TOOL) " (${tool?.label})" else ""))
            curPressure = if (pen) ev.pressure.coerceIn(0f, 1f) else 0.5f
            if (g == G.TOOL) toolDown(ev.x, ev.y)
            if (g == G.HANDLE || g == G.EDIT_MOVE || g == G.TOOL) parent?.requestDisallowInterceptTouchEvent(true)
        }
        when (g) {
            G.IGNORE -> {}
            G.NAV -> { scaleDet.onTouchEvent(ev); gest.onTouchEvent(ev); if (a == MotionEvent.ACTION_UP) pagedRelease(ev.x, ev.y) }
            G.TOOL -> when (a) {
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (!moved && hypot(dx, dy) > 5 * d) {
                        moved = true
                        if (penPanAllowed && isVerticalPenSwipe(dx, dy)) {
                            toolCancel()
                            g = G.MARK_PAN
                            lastPanY = downY
                            h.log(tr("Stift: mit ausgewählter Markierung scrollen (Seitenansicht)"))
                            panWithPen(ev.y)
                        }
                    }
                    if (g == G.TOOL) {
                        // V16: Zwischenpunkte (mit Druck) mitnehmen – glattere Striche
                        if (tool?.let { isInk(it) } == true) for (hi in 0 until ev.historySize) { curPressure = if (ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) ev.getHistoricalPressure(hi).coerceIn(0f, 1f) else 0.5f; toolMove(ev.getHistoricalX(hi), ev.getHistoricalY(hi)) }
                        curPressure = if (ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) ev.pressure.coerceIn(0f, 1f) else 0.5f
                        toolMove(ev.x, ev.y)
                    }
                }
                MotionEvent.ACTION_UP -> toolUp(ev.x, ev.y, ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS)
                MotionEvent.ACTION_CANCEL -> toolCancel()
                MotionEvent.ACTION_POINTER_DOWN -> if (ev.getToolType(ev.actionIndex) == MotionEvent.TOOL_TYPE_FINGER && ev.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
                    // zweiter Finger beim Fingerzeichnen → abbrechen und navigieren
                    toolCancel(); g = G.NAV
                }
            }
            G.MARK_PAN -> when (a) {
                MotionEvent.ACTION_MOVE -> panWithPen(ev.y)
                MotionEvent.ACTION_UP -> { panWithPen(ev.y); scheduleDetail() }
                MotionEvent.ACTION_CANCEL -> scheduleDetail()
                MotionEvent.ACTION_POINTER_UP -> if (ev.actionIndex == 0) {
                    panWithPen(ev.y)
                    scheduleDetail()
                    penDown = false
                    lastPenUp = SystemClock.uptimeMillis()
                    g = G.IGNORE
                }
            }
            G.HANDLE -> when (a) {
                // V40 (Video 12): erst ab 3 dp Bewegung – ein Antippen am Rand ändert nichts
                MotionEvent.ACTION_MOVE -> if (moved || hypot(ev.x - downX, ev.y - downY) > 3 * d) { moved = true; handleMove(ev.x, ev.y) }
                MotionEvent.ACTION_UP -> handleUp(true)
                MotionEvent.ACTION_CANCEL -> handleUp(false)
            }
            G.EDIT_MOVE -> when (a) {
                MotionEvent.ACTION_MOVE -> { if (hypot(ev.x - downX, ev.y - downY) > 4 * d) moved = true; if (moved) moveMove(ev.x, ev.y) }
                MotionEvent.ACTION_UP -> { if (moved) handleUp(true) else { editOrig = null; editNow = null; if (!longPressMove) tapAt(ev.x, ev.y, ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) else invalidate() } }
                MotionEvent.ACTION_CANCEL -> handleUp(false)
            }
            G.NONE -> {}
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
            longPressMove = false
            if (penDown) { penDown = false; lastPenUp = SystemClock.uptimeMillis() }
            g = G.NONE
        }
        return true
    }

    private var longPressMove = false

    /** V39: Vorschau-Rahmen je Seite (Benutzerraum). */
    var overlayRects: List<Pair<Int, FloatArray>> = emptyList()
        set(v) { field = v; invalidate() }
    private val overlayStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Xo.ACCENT; style = Paint.Style.STROKE; strokeWidth = 2f * d
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f) }
    private val overlayFill = Paint().apply { color = 0x2223A6E0; style = Paint.Style.FILL }

    private fun panWithPen(y: Float) {
        val delta = lastPanY - y
        lastPanY = y
        val before = sy
        sy += delta
        clamp()
        if (before == sy) return
        updateCurrentPage()
        invalidate()
        host?.onViewMoved()
    }

    override fun onHoverEvent(ev: MotionEvent): Boolean {
        if (polyPage >= 0) { hover = floatArrayOf(ev.x, ev.y); invalidate() }
        // V39 (Punkt 3): S-Pen schwebt über einem Link – Ziel klein und leicht durchsichtig anzeigen
        val label = when (ev.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> linkLabelAt(ev.x, ev.y)
            else -> null
        }
        if (label?.first != linkHover?.first || (label != null && (abs(label.second[0] - (linkHover?.second?.get(0) ?: 0f)) > 2 || abs(label.second[1] - (linkHover?.second?.get(1) ?: 0f)) > 2))) {
            linkHover = label; invalidate()
        }
        return super.onHoverEvent(ev)
    }

    /** V39: (Vorschautext, Bildschirmpunkt) des Links unter dem Stift. */
    var linkHover: Pair<String, FloatArray>? = null
        private set

    fun linkLabelAt(x: Float, y: Float): Pair<String, FloatArray>? {
        val ses = host?.session() ?: return null
        val (p, ux, uy) = hitPage(x, y) ?: return null
        val tol = 4f / max(0.05f, userScale(p))
        val sh = ses.shapes.filter { it.page == p && (it.kind == ShapeKind.TEXT_LINK || it.kind == ShapeKind.LINK) }
            .map { it to it.distance(ux, uy) }.filter { it.second <= tol }.minByOrNull { it.second }?.first
        val text = if (sh != null) LinkColors.preview(sh.data) else {
            // Links der PDF selbst (Lesemodus-Text kennt sie)
            val off = charOffsetAt(p, ux, uy, strict = true)
            ses.rd.links.firstOrNull { off >= 0 && off in it.start until it.end }?.url?.let { LinkColors.shorten(it) }
        } ?: return null
        return text to floatArrayOf(x, y)
    }

    private val hoverText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 12f * d }
    private val hoverBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 33, 33, 33) }

    private fun drawLinkHover(c: Canvas) {
        val (t, pt) = linkHover ?: return
        val w = hoverText.measureText(t) + 12 * d
        val h = 20 * d
        var left = pt[0] + 14 * d; var top = pt[1] - h - 14 * d
        if (left + w > width - 4 * d) left = width - 4 * d - w
        if (left < 4 * d) left = 4 * d
        if (top < 4 * d) top = pt[1] + 18 * d
        c.drawRoundRect(left, top, left + w, top + h, 6 * d, 6 * d, hoverBg)
        c.drawText(t, left + 6 * d, top + h - 6 * d, hoverText)
    }

    private fun pagedRelease(x: Float, y: Float) {
        if (cfg.continuous) return
        if (!pageTurned && !pinched) {
            val dx = x - downX
            val dy = y - downY
            if (abs(dx) >= abs(dy) * 1.12f && abs(dx) > max(24f * d, width * 0.09f)) {
                if (contentW * zoom <= width + 1f || abs(overdragX) > 24f * d) {
                    turnPaged(if (dx < 0) -1 else 1)
                }
            } else if (abs(overdragY) > height * 0.15f) {
                turnPaged(if (overdragY > 0) 1 else -1)
            }
        }
        scheduleDetail()
    }

    private fun turnPaged(direction: Int) {
        pageTurned = true
        nextPage(direction)
        host?.onUserScroll()
    }

    private fun toUser(page: Int, x: Float, y: Float): FloatArray {
        val inv = Matrix(); userToScreen(page)?.invert(inv)
        val p = floatArrayOf(x, y); inv.mapPoints(p); return p
    }

    private fun toolDown(x: Float, y: Float) {
        val t = tool ?: return
        if (t == Tool.MULTI || (t.isSnapshot && host?.snapshotMode() == 0)) { marquee = RectF(x, y, x, y); invalidate(); return }
        if (t == Tool.LASSO || (t.isSnapshot && host?.snapshotMode() == 1)) { lasso.clear(); lasso.add(x); lasso.add(y); invalidate(); return }
        if (t.isSnapshot) return
        val hit = hitPage(x, y, nearest = t.isText) ?: run {
            if (t != Tool.REDACT && !t.isPoly) { g = G.NAV; tool = null }
            return
        }
        tPage = hit.first
        val ux = hit.second; val uy = hit.third
        if (t.followsText && host?.session()?.reflowReady == false) {
            // V33: Textwerkzeuge brauchen die Zuordnung zum Text – erst vorbereiten (läuft im Hintergrund)
            g = G.NAV; tool = null
            host?.onNeedText()
            return
        }
        when {
            t.followsText -> {
                val hasText = host?.session()?.charsByPage?.getOrNull(tPage)?.isNotEmpty() == true
                if (t == Tool.SMART && !hasText) { dragStart = floatArrayOf(ux, uy); dragNow = floatArrayOf(ux, uy); textAnchor = -2 }
                else {
                    textAnchor = charOffsetAt(tPage, ux, uy, strict = t == Tool.REDACT)
                    textFocus = textAnchor
                    textDownOnText = t == Tool.REDACT || onText(tPage, ux, uy)
                }
            }
            isInk(t) -> { ink.clear(); inkPr.clear(); ink.add(ux); ink.add(uy); inkPr.add(curPressure) }
            t == Tool.ERASER -> host?.onErase(tPage, ux, uy, eraserRadius(tPage), false)
            t.isPoly -> {}
            else -> { dragStart = floatArrayOf(ux, uy); dragNow = floatArrayOf(ux, uy) }
        }
        invalidate()
    }

    private fun toolMove(x: Float, y: Float) {
        val t = tool ?: return
        if (t.isSnapshot && host?.snapshotMode() == 2) return
        if (t == Tool.MULTI || (t.isSnapshot && host?.snapshotMode() == 0)) {
            marquee = RectF(min(x, downX), min(y, downY), max(x, downX), max(y, downY))
            invalidate()
            return
        }
        if (t == Tool.LASSO || t.isSnapshot) {
            val n = lasso.size
            if (n < 2 || hypot(x - lasso[n - 2], y - lasso[n - 1]) > 3 * d) { lasso.add(x); lasso.add(y); invalidate() }
            return
        }
        val p = tPage.takeIf { it >= 0 } ?: return
        val u = toUser(p, x, y)
        when {
            t.followsText && textAnchor != -2 -> {
                if (textAnchor < 0) return
                val hp = hitPage(x, y, nearest = true)
                // V20: beginnt der Zug auf weißer Fläche, erst markieren, wenn er Text erreicht
                if (!textDownOnText && (hp == null || !onText(hp.first, hp.second, hp.third))) {
                    if (textPreview != null) { textPreview = null; invalidate() }
                    return
                }
                val f = if (hp != null) charOffsetAt(hp.first, hp.second, hp.third) else -1
                if (f >= 0 && f != textFocus) {
                    textFocus = f
                    val session = host?.session()
                    val span = if (t == Tool.REDACT) session?.redactionSpan(textAnchor, f) else session?.snapped(textAnchor, f)
                    val style = host?.style(t)
                    // V49 (Punkt 3): Funktionsmarker zeigen die Auswahlfarbe
                    textPreview = if (span != null && t.isFunc) Triple(span, MarkType.HIGHLIGHT, FuncMarkers.PREVIEW)
                        else if (span != null && style != null) Triple(span, t.markType, style.color) else null
                    invalidate()
                }
            }
            isInk(t) -> {
                val n = ink.size
                if (n < 2 || hypot(u[0] - ink[n - 2], u[1] - ink[n - 1]) > 0.6f) { ink.add(u[0]); ink.add(u[1]); inkPr.add(curPressure); invalidate() }
            }
            t == Tool.ERASER -> { eraserAt = floatArrayOf(x, y); host?.onErase(p, u[0], u[1], eraserRadius(p), false) }
            t.isPoly -> { hover = floatArrayOf(x, y); invalidate() }
            else -> {
                var nu = u
                if ((t == Tool.LINE || t == Tool.ARROW || t == Tool.MEASURE_DIST) && host?.snapAngles() == true) dragStart?.let { st -> nu = Geo.snapAngle(st[0], st[1], u[0], u[1]) }
                dragNow = nu; invalidate()
            }
        }
    }

    private fun toolUp(x: Float, y: Float, pen: Boolean) {
        val t = tool ?: return
        val h = host ?: return
        // V39 (Punkt 7): Ausschnitt als JPEG; V49 (Punkt 15): auch PNG und PDF
        if (t.isSnapshot) {
            val mode = h.snapshotMode()
            val box = marquee; val pts = lasso.toFloatArray()
            marquee = null; lasso.clear(); invalidate()
            when {
                mode == 2 || !moved -> h.onSnapshotTap(x, y)
                mode == 0 && box != null && box.width() > 8 * d && box.height() > 8 * d -> h.onSnapshot(RectF(box), null)
                mode == 1 && pts.size >= 6 -> {
                    var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                    for (k in pts.indices step 2) { x0 = min(x0, pts[k]); x1 = max(x1, pts[k]); y0 = min(y0, pts[k + 1]); y1 = max(y1, pts[k + 1]) }
                    if (x1 - x0 > 8 * d && y1 - y0 > 8 * d) h.onSnapshot(RectF(x0, y0, x1, y1), pts)
                }
            }
            return
        }
        if (t == Tool.MULTI) {
            val tap = !moved
            val region = if (tap) RectF(x - 5f * d, y - 5f * d, x + 5f * d, y + 5f * d)
                else RectF(min(x, downX), min(y, downY), max(x, downX), max(y, downY))
            val hits = annotationRects().filter { RectF.intersects(region, it.second) }.map { it.first }.distinct()
            h.onMultiSelect(if (tap) hits.takeLast(1).toSet() else hits.toSet(), tap)
            toolCancel()
            return
        }
        if (t == Tool.LASSO) {
            // V17 Lasso (Xodo): Anmerkungen, deren Mitte in der Umrandung liegt (Antippen: oberste unter dem Finger)
            val tap = !moved || lasso.size < 6
            val hits = if (tap) annotationRects().filter { it.second.contains(x, y) || RectF.intersects(RectF(x - 5f * d, y - 5f * d, x + 5f * d, y + 5f * d), it.second) }.map { it.first }.distinct().takeLast(1)
                else annotationRects().filter { r -> open.pdfreader.ultimate.core.Geometry.inPolygon(lasso.toFloatArray(), r.second.centerX(), r.second.centerY()) }.map { it.first }.distinct()
            h.onMultiSelect(hits.toSet(), tap)
            toolCancel()
            return
        }
        val p = tPage
        val st = h.style(t)
        val now = System.currentTimeMillis()
        if (p < 0 && !t.isPoly) { toolCancel(); return }
        when {
            t.isText && textAnchor == -2 -> {
                val a = dragStart; val b = dragNow
                if (a != null && b != null) smartBand(p, a[0], a[1], b[0], b[1])?.let { h.onSmartArea(p, it, t) }
            }
            t.followsText -> {
                if (moved) toolMove(x, y)
                // V20 (Video 5b): Tippen bzw. Ziehen nur über weiße, textfreie Fläche beendet das Markieren –
                // es wird kein weit entfernter Text gesucht und markiert
                val blank = !textDownOnText && (!moved || hitPage(x, y, nearest = true)?.let { !onText(it.first, it.second, it.third) } != false)
                if (blank) { textPreview = null; h.onTextBlank(pen) }
                else if (textAnchor >= 0) h.onTextTool(t, textAnchor, textFocus, !moved, pen)
            }
            isInk(t) -> if (ink.size >= 2) h.onInk(p, ink.toFloatArray(), t, inkPr.toFloatArray())
            t == Tool.ERASER -> { eraserAt = null; val u = toUser(p, x, y); h.onErase(p, u[0], u[1], eraserRadius(p), true) }
            t.isPoly -> {
                val hp = hitPage(x, y) ?: run { toolCancel(); return }
                if (polyPage >= 0 && hp.first != polyPage) { toolCancel(); return }
                val u = floatArrayOf(hp.second, hp.third)
                val tnow = SystemClock.uptimeMillis()
                val closeToFirst = poly.size >= 6 && hypot(u[0] - poly[0], u[1] - poly[1]) * userScale(hp.first) < 22 * d
                val dbl = poly.size >= 4 && tnow - lastPolyTap < 350 && hypot(u[0] - poly[poly.size - 2], u[1] - poly[poly.size - 1]) * userScale(hp.first) < 24 * d
                lastPolyTap = tnow
                if (closeToFirst || dbl) finishPolygon()
                else { polyPage = hp.first; polyTool = t; poly.add(u[0]); poly.add(u[1]); polyRedo.clear(); h.onPolyChanged() }
            }
            t == Tool.IMAGE || t == Tool.STAMP || t == Tool.SIGNATURE || t.isFormField || t.fillMark != null || t == Tool.COMB || t == Tool.DATE || t == Tool.ATTACH || t == Tool.SOUND || t == Tool.AUDIO_BTN || t.isMediaInsert -> {
                val a = dragStart ?: return
                val b = dragNow ?: a
                val small = hypot((b[0] - a[0]) * userScale(p), (b[1] - a[1]) * userScale(p)) < 12 * d
                h.onPlace(t, p, if (small) null else Shape.normRect(a[0], a[1], b[0], b[1]), a)
            }
            else -> {
                val a = dragStart ?: return
                val b = dragNow ?: a
                val small = hypot((b[0] - a[0]) * userScale(p), (b[1] - a[1]) * userScale(p)) < 12 * d
                val shape = dragShape(t, p, a, b, small)
                if (shape != null) h.onShapeCreated(shape, t)
            }
        }
        toolCancel(keepPoly = t.isPoly)
    }

    /**
     * Form aus einem Zug von [a] nach [b] (Benutzerkoordinaten) – auch für V23 „Werkzeug auf die Textauswahl anwenden“.
     * [small] = nur angetippt (Notiz, Textfeld, Einfügezeichen bekommen Standardgröße, Rahmen entfallen).
     */
    fun dragShape(t: Tool, p: Int, a: FloatArray, b0: FloatArray, small: Boolean = false): Shape? {
        val h = host ?: return null
        val st = h.style(t)
        val now = System.currentTimeMillis()
        var b = b0
        val kind = t.shape ?: return null
        return when (kind) {
                    ShapeKind.NOTE -> Shape(newId(), kind, p, listOf(floatArrayOf(a[0], a[1] - 22f, a[0] + 22f, a[1])), st.color, opacity = st.opacity, created = now, modified = now)
                    ShapeKind.CARET -> {
                        val off = charOffsetAt(p, a[0], a[1])
                        val pos = caretPos(p, off) ?: floatArrayOf(a[0], a[1] - 4f, 10f)
                        Shape(newId(), kind, p, listOf(floatArrayOf(pos[0] - pos[2] * 0.35f, pos[1] - pos[2] * 0.25f, pos[0] + pos[2] * 0.35f, pos[1] + pos[2] * 0.45f)), st.color, opacity = 1f, created = now, modified = now)
                    }
                    ShapeKind.FREETEXT -> if (t == Tool.CALLOUT) calloutShape(newId(), p, a, if (small) null else b, st, now) else {
                        if (small) b = floatArrayOf(a[0] + 180f, a[1] - 48f)
                        Shape(newId(), kind, p, listOf(Shape.normRect(a[0], a[1], b[0], b[1])), st.color, st.fill, st.opacity, st.width,
                            font = st.font, fontSize = st.fontSize, textColor = st.textColor, created = now, modified = now)
                    }
                    ShapeKind.LINE, ShapeKind.ARROW -> if (small) null else Shape(newId(), kind, p, listOf(floatArrayOf(a[0], a[1], b[0], b[1])), st.color, null, st.opacity, max(0.3f, st.width), created = now, modified = now)
                    ShapeKind.CLOUD -> if (small) null else { val r = Shape.normRect(a[0], a[1], b[0], b[1])
                        Shape(newId(), kind, p, listOf(floatArrayOf(r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3])), st.color, st.fill, st.opacity, max(0.3f, st.width), created = now, modified = now) }
                    else -> if (small) null else Shape(newId(), kind, p, listOf(Shape.normRect(a[0], a[1], b[0], b[1])), st.color, st.fill, st.opacity, max(0.3f, st.width), created = now, modified = now)
        }
    }

    /**
     * V16 Legende (Xodo): Ziehen von der Pfeilspitze (a) zum Kasten (b); Antippen setzt den Kasten rechts oberhalb.
     * Der Knick liegt neben der dem Pfeil zugewandten Kastenseite.
     */
    private fun calloutShape(id: String, p: Int, a: FloatArray, b0: FloatArray?, st: ToolStyle, now: Long, preview: Boolean = false): Shape {
        val bw = 150f; val bh = max(st.fontSize * 2.4f, 30f)
        val b = b0 ?: floatArrayOf(a[0] + 50f, a[1] - 50f)
        val right = b[0] >= a[0]
        val x0 = if (right) b[0] else b[0] - bw
        val box = floatArrayOf(x0, b[1] - bh / 2f, x0 + bw, b[1] + bh / 2f)
        val knee = floatArrayOf(if (right) box[0] - 18f else box[2] + 18f, b[1])
        val data = open.pdfreader.ultimate.core.ShapeData.withCallout("", floatArrayOf(a[0], a[1], knee[0], knee[1]))
        return Shape(id, ShapeKind.FREETEXT, p, listOf(box), st.color, st.fill, st.opacity, st.width, text = if (preview) "" else "",
            font = st.font, fontSize = st.fontSize, textColor = st.textColor, created = now, modified = now, data = data)
    }

    private fun toolCancel(keepPoly: Boolean = false) {
        marquee = null; lasso.clear()
        ink.clear(); inkPr.clear(); eraserAt = null; dragStart = null; dragNow = null; textAnchor = -1; textFocus = -1; textPreview = null
        if (!keepPoly) { poly.clear(); polyPage = -1; polyTool = null; hover = null }
        tPage = -1
        invalidate()
    }

    val polygonActive get() = polyPage >= 0 && poly.size >= 4

    fun finishPolygon() {
        val t = polyTool ?: return
        val h = host ?: return
        if (poly.size >= 4) {
            val st = h.style(t); val now = System.currentTimeMillis()
            h.onShapeCreated(Shape(newId(), t.shape!!, polyPage, listOf(poly.toFloatArray()), st.color, if (t == Tool.POLYGON || t == Tool.CLOUD) st.fill else null, st.opacity, max(0.3f, st.width), created = now, modified = now), t)
        }
        poly.clear(); polyRedo.clear(); polyPage = -1; polyTool = null; hover = null; invalidate()
    }

    fun cancelPolygon() { poly.clear(); polyRedo.clear(); polyPage = -1; polyTool = null; hover = null; invalidate() }

    // V17 (Xodo „FERTIG“-Leiste): Punkte zurücknehmen und wiederherstellen
    private val polyRedo = ArrayList<Float>()
    val polyPoints get() = if (polyPage >= 0) poly.size / 2 else 0
    val canPolyRedo get() = polyRedo.size >= 2 && polyPage >= 0
    fun polyUndo() {
        if (poly.size < 2) return
        val y = poly.removeAt(poly.size - 1); val x = poly.removeAt(poly.size - 1)
        polyRedo.add(x); polyRedo.add(y)
        if (poly.isEmpty()) hover = null
        invalidate(); host?.onPolyChanged()
    }
    fun polyRedoPoint() {
        if (polyRedo.size < 2 || polyPage < 0) return
        val y = polyRedo.removeAt(polyRedo.size - 1); val x = polyRedo.removeAt(polyRedo.size - 1)
        poly.add(x); poly.add(y); invalidate(); host?.onPolyChanged()
    }

    /** Einfügeposition: (x, Grundlinie, Höhe) im Benutzerraum. */
    /** V4: gerade bearbeitetes Formularfeld (hervorgehoben). */
    var activeField: String? = null
        set(v) { field = v; invalidate() }

    fun caretPos(p: Int, off: Int): FloatArray? {
        val ses = host?.session() ?: return null
        val rd = ses.rd
        if (off < 0) return null
        val i = if (off < rd.length && rd.charPage[off] == p) off else if (off > 0 && rd.charPage[off - 1] == p) off - 1 else return null
        val g = rd.geoms[rd.charGeom[i]]
        val x = if (i == off) rd.charX[i] else rd.charX[i] + rd.charW[i] * g.dx
        return floatArrayOf(x, rd.charY[i], (g.asc - g.desc) * 0.75f)
    }

    // ------------------------------------------------------------------ Bearbeiten (Anfasser, Verschieben)

    private fun selectedShape(): Shape? = host?.session()?.shape(selShapeId) ?: fieldSel?.takeIf { it.id == selShapeId }

    /**
     * V39 (Video 2): ausgewähltes Formularfeld als Träger-Form (nur Rechteck, nicht gespeichert) – so gelten Griffe,
     * Verschieben und Größe ändern wie bei Anmerkungen. Kennung „field:<Name>“.
     */
    var fieldSel: Shape? = null
        set(v) { field = v; invalidate() }
    fun isFieldCarrier(sh: Shape?) = sh != null && sh.id.startsWith(FIELD_PREFIX)

    /** Anfasser der Auswahl in Bildschirmkoordinaten: (art, x, y). */
    private fun handlePoints(): List<Triple<Int, Float, Float>> {
        val out = ArrayList<Triple<Int, Float, Float>>()
        val sh = editNow ?: selectedShape()
        if (sh != null) {
            val m = userToScreen(sh.page) ?: return out
            when {
                sh.kind == ShapeKind.LINE || sh.kind == ShapeKind.ARROW -> {
                    val p = sh.pts[0].copyOf(); m.mapPoints(p)
                    out.add(Triple(100, p[0], p[1])); out.add(Triple(101, p[2], p[3]))
                }
                sh.kind.vertexBased -> {
                    val p = sh.pts[0].copyOf(); m.mapPoints(p)
                    for (k in 0 until p.size / 2) out.add(Triple(200 + k, p[2 * k], p[2 * k + 1]))
                }
                // V38: Büroklammer und Lautsprecher haben feste Symbolgröße (wie Xodo) – nur verschieben, keine Griffe
                sh.kind == ShapeKind.NOTE || sh.kind == ShapeKind.CARET || sh.kind == ShapeKind.REDACT ||
                    sh.kind == ShapeKind.ATTACH || sh.kind == ShapeKind.SOUND || sh.kind == ShapeKind.TEXT_LINK -> {}
                else -> {
                    val r = screenBounds(sh, m)
                    val xs = floatArrayOf(r.left, r.centerX(), r.right); val ys = floatArrayOf(r.top, r.centerY(), r.bottom)
                    var k = 0
                    for (yi in 0..2) for (xi in 0..2) { if (xi == 1 && yi == 1) continue; out.add(Triple(k++, xs[xi], ys[yi])) }
                    // V16 Legende: Pfeilspitze und Knick verschiebbar
                    open.pdfreader.ultimate.core.ShapeData.callout(sh)?.let { cl -> val q = cl.copyOf(4); m.mapPoints(q); out.add(Triple(150, q[0], q[1])); out.add(Triple(151, q[2], q[3])) }
                }
            }
            return out
        }
        val sp = handleSpan ?: markOrSelSpan() ?: return out
        textHandlePos(sp.start, false)?.let { out.add(Triple(300, it[0], it[1])) }
        textHandlePos(sp.end, true)?.let { out.add(Triple(301, it[0], it[1])) }
        return out
    }

    private fun markOrSelSpan(): Span? {
        textSel?.let { return it }
        val m = host?.session()?.marks?.firstOrNull { it.id == selMarkId } ?: return null
        return Span(m.start, m.end)
    }

    /** Position (Bildschirm) eines Textanfassers: unter dem Zeichen. */
    private fun textHandlePos(off: Int, end: Boolean): FloatArray? {
        val ses = host?.session() ?: return null
        val rd = ses.rd
        val i = if (end) off - 1 else off
        if (i < 0 || i >= rd.length || rd.charPage[i] < 0) {
            // eingefügtes Zeichen: nächstes echtes suchen
            var k = i
            while (k in 0 until rd.length && rd.charPage[k] < 0) k += if (end) -1 else 1
            if (k !in 0 until rd.length) return null
            return textHandlePos(if (end) k + 1 else k, end)
        }
        val p = rd.charPage[i]
        val m = userToScreen(p) ?: return null
        val g = rd.geoms[rd.charGeom[i]]
        val t = if (end) rd.charW[i] else 0f
        val pt = floatArrayOf(rd.charX[i] + g.dx * t + g.ux * g.desc, rd.charY[i] + g.dy * t + g.uy * g.desc)
        m.mapPoints(pt)
        return pt
    }

    private fun screenBounds(sh: Shape, m: Matrix): RectF {
        val b = sh.bounds()
        val r = RectF(b[0], b[1], b[2], b[3]); m.mapRect(r)
        if (sh.kind == ShapeKind.NOTE) r.set(r.left, r.top, r.left + max(r.width(), 28f), r.top + max(r.height(), 28f))
        return r
    }

    /** V40: Formen mit Rechteck-Griffen (Rand ziehen ändert die Größe). */
    private fun edgeResizable(sh: Shape) = !(sh.kind == ShapeKind.LINE || sh.kind == ShapeKind.ARROW || sh.kind.vertexBased ||
        sh.kind == ShapeKind.NOTE || sh.kind == ShapeKind.CARET || sh.kind == ShapeKind.REDACT || sh.kind == ShapeKind.ATTACH ||
        sh.kind == ShapeKind.SOUND || sh.kind == ShapeKind.TEXT_LINK || sh.kind == ShapeKind.INK)

    /**
     * V40 (Videos 1, 12): Griff aus der Lage am Rahmen – an einem der vier Ränder (bis 16 dp außen, wenige dp innen)
     * ändert die Größe, an einer Ecke beide Seiten; die Mitte bleibt zum Verschieben. Kein Zielen auf winzige Punkte.
     */
    private fun edgeHandle(x: Float, y: Float): Int? {
        val sh = selectedShape() ?: return null
        if (!edgeResizable(sh)) return null
        val m = userToScreen(sh.page) ?: return null
        val r = screenBounds(sh, m)
        val out = 16 * d
        if (x < r.left - out || x > r.right + out || y < r.top - out || y > r.bottom + out) return null
        val inX = min(9 * d, r.width() * 0.22f); val inY = min(9 * d, r.height() * 0.22f)
        val l = x < r.left + inX; val rt = x > r.right - inX
        val t = y < r.top + inY; val b = y > r.bottom - inY
        return when {
            t && l -> 0; t && rt -> 2; b && l -> 5; b && rt -> 7
            t -> 1; b -> 6; l -> 3; rt -> 4
            else -> null
        }
    }

    private fun beginHandle(x: Float, y: Float): Boolean {
        val hs = handlePoints()
        val tol = 26 * d
        val hit0 = hs.minByOrNull { hypot(it.second - x, it.third - y + if (it.first >= 300) -14 * d else 0f) }
        // V40: Ränder vor Punkten (außer Linienenden, Eckpunkten, Legenden-Punkten und Textanfassern in Reichweite)
        val special = hit0 != null && hit0.first >= 100 && hypot(hit0.second - x, hit0.third - y + if (hit0.first >= 300) -14 * d else 0f) <= tol
        if (!special) edgeHandle(x, y)?.let { k ->
            val sh = selectedShape() ?: return@let
            val m = userToScreen(sh.page) ?: return@let
            val r = screenBounds(sh, m)
            val xs = floatArrayOf(r.left, r.centerX(), r.right); val ys = floatArrayOf(r.top, r.centerY(), r.bottom)
            val (xi, yi) = when (k) { 0 -> 0 to 0; 1 -> 1 to 0; 2 -> 2 to 0; 3 -> 0 to 1; 4 -> 2 to 1; 5 -> 0 to 2; 6 -> 1 to 2; else -> 2 to 2 }
            handleKind = k
            grabDx = xs[xi] - x; grabDy = ys[yi] - y
            editOrig = sh; editNow = sh
            return true
        }
        val hit = hit0 ?: return false
        val dy = if (hit.first >= 300) 14 * d else 0f
        val dist = hypot(hit.second - x, hit.third + dy - y)
        if (dist > tol) return false
        if (hit.first < 100 && selectedShape()?.let { edgeResizable(it) } == true) return false
        // kleine Formen: im Inneren und nicht direkt auf einem Anfasser = verschieben statt Größe ändern
        if (hit.first < 300) {
            val sh = selectedShape(); val m = sh?.let { userToScreen(it.page) }
            val r = if (sh != null && m != null) screenBounds(sh, m) else null
            // V39 (Video 1a): bei schmalen Formen (Link um ein Wort) liegt die Mitte nah an den Griffen oben/unten –
            // innen gilt Griff nur, wenn er deutlich näher liegt als die Mitte
            if (r != null && r.contains(x, y) && (dist > 10 * d || dist >= 0.5f * hypot(r.centerX() - x, r.centerY() - y))) return false
        }
        handleKind = hit.first
        grabDx = hit.second - x; grabDy = hit.third - y
        if (handleKind >= 300) {
            val sp = markOrSelSpan() ?: return false
            fixedOffset = if (handleKind == 300) sp.end else sp.start
            handleSpan = sp
        } else {
            editOrig = selectedShape() ?: return false
            editNow = editOrig
        }
        return true
    }

    private fun beginMove(x: Float, y: Float): Boolean {
        val sh = selectedShape() ?: return false
        if (sh.kind == ShapeKind.REDACT || sh.kind == ShapeKind.TEXT_LINK) return false
        val m = userToScreen(sh.page) ?: return false
        val r = screenBounds(sh, m); r.inset(-12 * d, -12 * d)
        if (!r.contains(x, y)) return false
        editOrig = sh; editNow = sh
        val u = toUser(sh.page, x, y); grabDx = u[0]; grabDy = u[1]
        handleKind = -1
        return true
    }

    private fun moveMove(x: Float, y: Float) {
        val o = editOrig ?: return
        val u = toUser(o.page, x, y)
        var n = o.translate(u[0] - grabDx, u[1] - grabDy)
        snapGuide = null
        // V40 (Punkt 5): Formularfeld rastet zwischen zwei Textteilen derselben Zeile ein
        if (isFieldCarrier(o)) host?.snapFieldRect(o.page, n.bounds())?.let { (r, guide) -> n = n.copy(pts = listOf(r)); snapGuide = guide }
        editNow = n
        invalidate(); host?.onViewMoved()
    }
    /** V40: Hilfslinie der Ausrichtung [x0, y, x1] (Benutzerraum der Seite von [editNow]). */
    private var snapGuide: FloatArray? = null
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(233, 30, 99); strokeWidth = 1f * resources.displayMetrics.density
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f * resources.displayMetrics.density, 3f * resources.displayMetrics.density), 0f) }

    private fun handleMove(x: Float, y: Float) {
        val tx = x + grabDx; val ty = y + grabDy
        if (handleKind >= 300) {
            val hp = hitPage(tx, ty - 14 * d, nearest = true) ?: return
            val off = charOffsetAt(hp.first, hp.second, hp.third)
            val ses = host?.session() ?: return
            val sp = ses.snapped(fixedOffset, off) ?: return
            handleSpan = sp
            val m = ses.marks.firstOrNull { it.id == selMarkId }
            textPreview = if (m != null && textSel == null) Triple(sp, m.type, m.color) else null
            invalidate(); return
        }
        val o = editOrig ?: return
        val u = toUser(o.page, tx, ty)
        editNow = when {
            handleKind == 100 || handleKind == 101 -> {
                val p = o.pts[0].copyOf()
                val i = if (handleKind == 100) 0 else 2
                var nx = u[0]; var ny = u[1]
                if (host?.snapAngles() == true) { val other = if (i == 0) 2 else 0; val sn = Geo.snapAngle(p[other], p[other + 1], nx, ny); nx = sn[0]; ny = sn[1] }
                p[i] = nx; p[i + 1] = ny
                o.copy(pts = listOf(p))
            }
            handleKind == 150 || handleKind == 151 -> {
                val cl = open.pdfreader.ultimate.core.ShapeData.callout(o)?.copyOf() ?: return
                val i = if (handleKind == 150) 0 else 2
                cl[i] = u[0]; cl[i + 1] = u[1]
                o.copy(data = open.pdfreader.ultimate.core.ShapeData.withCallout(o.data, cl))
            }
            handleKind >= 200 -> { val p = o.pts[0].copyOf(); val k = handleKind - 200; p[2 * k] = u[0]; p[2 * k + 1] = u[1]; o.copy(pts = listOf(p)) }
            else -> {
                val b = o.bounds()
                // Griffe: 0 oben links, 1 oben Mitte, 2 oben rechts, 3 links, 4 rechts, 5 unten links, 6 unten Mitte, 7 unten rechts
                // (Bildschirm oben = größeres y im Benutzerraum bei unrotierten Seiten – über die Matrix umgerechnet)
                val m = userToScreen(o.page) ?: return
                val r = screenBounds(o, m)
                val nr = RectF(r)
                when (handleKind) { 0, 3, 5 -> nr.left = min(tx, r.right - 8); 2, 4, 7 -> nr.right = max(tx, r.left + 8) }
                when (handleKind) { 0, 1, 2 -> nr.top = min(ty, r.bottom - 8); 5, 6, 7 -> nr.bottom = max(ty, r.top + 8) }
                // Bilder, Stempel, Unterschriften: an den Ecken Seitenverhältnis beibehalten
                if (o.kind.keepAspect && handleKind in intArrayOf(0, 2, 5, 7) && r.height() > 1f) {
                    val ratio = r.width() / r.height()
                    val nh = max(nr.height(), nr.width() / ratio); val nw = nh * ratio
                    if (handleKind == 0 || handleKind == 5) nr.left = nr.right - nw else nr.right = nr.left + nw
                    if (handleKind == 0 || handleKind == 2) nr.top = nr.bottom - nh else nr.bottom = nr.top + nh
                }
                val inv = Matrix(); m.invert(inv)
                val q = floatArrayOf(nr.left, nr.top, nr.right, nr.bottom); inv.mapPoints(q)
                o.mapBounds(b, Shape.normRect(q[0], q[1], q[2], q[3]))
            }
        }
        invalidate(); host?.onViewMoved()
    }

    private fun handleUp(commit: Boolean) {
        val h = host
        if (handleKind >= 300) {
            val sp = handleSpan
            textPreview = null; handleSpan = null
            if (commit && sp != null && h != null) {
                if (textSel != null) h.onTextSelection(sp) else selMarkId?.let { h.onMarkResize(it, sp.start, sp.end) }
            }
        } else {
            val o = editOrig; val n = editNow
            editOrig = null; editNow = null; snapGuide = null
            if (commit && o != null && n != null && o != n) h?.onShapeEdited(o, n)
        }
        handleKind = -1
        invalidate(); h?.onViewMoved()
    }

    /** V34: Bildschirmrechteck einer Form (Spoiler-Karte). */
    fun shapeScreenRect(sh: Shape): RectF? = userToScreen(sh.page)?.let { screenBounds(sh, it) }

    /** V38: Formularfeld, dessen Text gerade ein Eingabefeld darüber zeigt. */
    var hiddenFieldText: String?
        get() = draw.hiddenFieldText
        set(v) { draw.hiddenFieldText = v; invalidate() }
    /** V40: Audio-Button, der gerade abspielt (■). */
    var playingButton: String?
        get() = draw.playingButton
        set(v) { draw.playingButton = v; invalidate() }

    /** V36: Form, die gerade direkt auf der Seite bearbeitet wird (Eingabefeld liegt darüber) – nicht zeichnen. */
    var hiddenShapeId: String? = null
        set(v) { field = v; invalidate() }
    /** V36: fängt Berührungen ab (z. B. „woanders tippen speichert den Text“); true = Geste verbraucht. */
    var touchGate: ((MotionEvent) -> Boolean)? = null

    /** Bildschirmrechteck der Auswahl (für die Aktionsleiste). */
    fun selectionRect(): RectF? {
        val sh = editNow ?: selectedShape()
        if (sh != null) return userToScreen(sh.page)?.let { screenBounds(sh, it) }
        val sp = markOrSelSpan() ?: return null
        val a = textHandlePos(sp.start, false) ?: return null
        val b = textHandlePos(sp.end, true) ?: return null
        return RectF(min(a[0], b[0]), min(a[1], b[1]) - 30 * d, max(a[0], b[0]), max(a[1], b[1]))
    }

    /** Sichtbare Zeilenstücke der ausgewählten Markierung, auch wenn beide Griffe außerhalb liegen. */
    fun visibleMarkRect(): RectF? {
        val id = selMarkId ?: return null
        val viewport = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val visible = RectF()
        val line = RectF()
        for ((page, marks) in markQuads) {
            val clip = screenRect(page) ?: continue
            if (!clip.intersect(viewport)) continue
            val quads = marks.firstOrNull { it.first.id == id }?.second ?: continue
            val matrix = userToScreen(page) ?: continue
            val points = FloatArray(8)
            for (quad in quads) {
                matrix.mapPoints(points, quad)
                val bounds = Geometry.bounds(listOf(points))
                line.set(bounds[0], bounds[1], bounds[2], bounds[3])
                if (line.intersect(clip)) visible.union(line)
            }
        }
        return visible.takeUnless { it.isEmpty }
    }

    // ------------------------------------------------------------------ Intelligenter Textmarker (Scans)

    /** Zeilenband im Seitenbild um einen Strich; Rückgabe als Rechteck im Benutzerraum. */
    fun smartBand(page: Int, ax: Float, ay: Float, bx: Float, by: Float): FloatArray? {
        val b = boxes.getOrNull(page) ?: return null
        val w = baseWidth(page)
        val bmp = queue.base(page, w) ?: return Shape.normRect(ax, ay - 6f, bx, by + 6f)
        val k = bmp.width / b.dispW
        val p0 = b.toDisplay(ax, ay); val p1 = b.toDisplay(bx, by)
        val x0 = (min(p0[0], p1[0]) * k).toInt().coerceIn(0, bmp.width - 1)
        val x1 = (max(p0[0], p1[0]) * k).toInt().coerceIn(0, bmp.width - 1)
        val v0 = min(p0[1], p1[1]) * k; val v1 = max(p0[1], p1[1]) * k
        val win = (b.dispH * 0.025f * k).coerceAtLeast(6f)
        val top = (v0 - win * 1.5f).toInt().coerceIn(0, bmp.height - 1)
        val bot = (v1 + win * 1.5f).toInt().coerceIn(0, bmp.height - 1)
        if (x1 - x0 < 3 || bot <= top) return null
        val dark = FloatArray(bot - top + 1)
        val row = IntArray(x1 - x0 + 1)
        for (y in top..bot) {
            bmp.getPixels(row, 0, row.size, x0, y, row.size, 1)
            var n = 0
            for (i in row.indices step 2) { val c = row[i]; val l = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100; if (l < 140) n++ }
            dark[y - top] = n / (row.size / 2f)
        }
        // dunkelste Zeile nahe dem Strich, dann Band ausdehnen
        val c0 = ((v0 - top) - win).toInt().coerceIn(0, dark.size - 1); val c1 = ((v1 - top) + win).toInt().coerceIn(0, dark.size - 1)
        var peak = c0
        for (i in c0..c1) if (dark[i] > dark[peak]) peak = i
        if (dark[peak] < 0.02f) return null
        val thr = max(0.01f, dark[peak] * 0.12f)
        var a = peak; while (a > 0 && dark[a - 1] > thr) a--
        var z = peak; while (z < dark.size - 1 && dark[z + 1] > thr) z++
        // mehrere Zeilen: bis zum Ende des Strichs weiter
        if (v1 - v0 > win) { while (z < dark.size - 1 && (z + top) < v1 + win * 0.5f) z++ }
        val pad = 1.5f * k
        val u0 = b.toUser(x0 / k, (a + top - pad) / k); val u1 = b.toUser(x1 / k, (z + top + pad) / k)
        return Shape.normRect(u0[0], u0[1], u1[0], u1[1])
    }

    // ------------------------------------------------------------------ Zeichnen

    // V5: dunkler Hintergrund zwischen den Seiten wie in der Vorlage
    private val bg = Paint().apply { color = Xo.PAGE_BG }
    private val white = Paint().apply { color = Color.WHITE }
    private val shadow = Paint().apply { color = Color.argb(90, 0, 0, 0) }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** V5: Farbmodus der Seitenansicht (Hell / Dunkel / Sepia). */
    var pageTheme: String = "light"
        set(v) {
            field = v
            val m = when (v) {
                "dark" -> android.graphics.ColorMatrix(floatArrayOf(-0.87f, 0f, 0f, 0f, 240f, 0f, -0.87f, 0f, 0f, 240f, 0f, 0f, -0.87f, 0f, 240f, 0f, 0f, 0f, 1f, 0f))
                "sepia" -> android.graphics.ColorMatrix(floatArrayOf(0.95f, 0f, 0f, 0f, 0f, 0f, 0.87f, 0f, 0f, 0f, 0f, 0f, 0.70f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
                else -> null
            }
            bmpPaint.colorFilter = m?.let { android.graphics.ColorMatrixColorFilter(it) }
            white.color = when (v) { "dark" -> Color.rgb(17, 17, 17); "sepia" -> Color.rgb(242, 222, 179); else -> Color.WHITE }
            invalidate()
        }
    private val hPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Selection.HANDLE_COLOR }
    private val hRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 1f * d }
    private val selBox = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Selection.HANDLE_COLOR; strokeWidth = 1f * d; pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f * d, 3f * d), 0f) }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 120, 120, 120); textAlign = Paint.Align.CENTER }
    private val path = Path()

    /** V13: Bild, das für eine sichtbare Seite zuletzt gezeigt wurde (bleibt gehalten, auch wenn der Speicher es verdrängt). */
    private val shownBase = HashMap<Int, android.graphics.Bitmap>()

    fun baseWidth(p: Int): Int = ((pageRect[p]?.width() ?: (boxes[p].dispW * s)) * 1.0f).toInt().coerceIn(64, 2048)

    override fun onDraw(c: Canvas) {
        if (!holdingScreen()) rememberScreenLoc()
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
        val ses = host?.session()
        val view = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val details = queue.details
        numPaint.textSize = 16 * d
        val nearby = ArrayList<Int>()
        val farther = ArrayList<Int>()
        val visibleNow = HashSet<Int>()
        for ((p, _) in pageRect) {
            val r = screenRect(p) ?: continue
            if (!RectF.intersects(r, view)) {
                // V13: scharf nur ±1 Bildschirm vorausladen (passt sicher in den Speicher), Vorschauen ±3 Bildschirme
                if (r.top < height * 2 && r.bottom > -height.toFloat() && r.left < width * 2 && r.right > -width.toFloat()) nearby.add(p)
                else if (r.top < height * 4 && r.bottom > -3f * height && r.left < width * 4 && r.right > -3f * width) farther.add(p)
                continue
            }
            visibleNow.add(p)
            c.drawRect(r.left + 2, r.top + 3, r.right + 2, r.bottom + 3, shadow)
            c.drawRect(r, white)
            val bw = baseWidth(p)
            val exact = queue.base(p, bw)
            if (exact == null) {
                queue.requestBase(p, bw, boxes[p].dispW, boxes[p].dispH, visible = true)
                queue.requestPreview(p, boxes[p].dispW, boxes[p].dispH, front = true)   // läuft vor dem scharfen Bild
            }
            // V13: nie eine weiße Seite zeigen – lieber das zuletzt gezeigte Bild oder die Vorschau, bis das scharfe fertig ist
            val base = exact ?: queue.cachedBase(p) ?: shownBase[p] ?: queue.preview(p)
            if (base != null) shownBase[p] = base
            if (base == null) {
                c.drawText(tr("Seite {1}", p + 1), r.centerX(), r.centerY(), numPaint)
                continue
            }
            val m = userToScreen(p) ?: continue
            // Beim Multiplizieren bleiben Grundbild und Markierungen in derselben Ebene,
            // auch wenn beim Scrollen nur ein Ausschnitt der Seite im sichtbaren Bereich liegt.
            val layer = if (c.isHardwareAccelerated && (!markQuads[p].isNullOrEmpty() || ses?.shapes?.any { it.page == p && it.kind == ShapeKind.TEXT_LINK } == true)) {
                c.saveLayer(max(r.left, view.left), max(r.top, view.top), min(r.right, view.right), min(r.bottom, view.bottom), null)
            } else c.save()
            c.clipRect(r)
            c.drawBitmap(base, null, r, bmpPaint)
            for (dt in details) if (dt.page == p && abs(dt.zoom - zoom) < 1e-3f) c.drawBitmap(dt.bmp, dt.left - sx, dt.top - sy, bmpPaint)
            // V4: Formularfelder
            val movingField = editNow?.takeIf { isFieldCarrier(it) }
            if (ses != null && ses.fields.isNotEmpty()) for (f in ses.fields) for (w in f.widgets) if (w.page == p) {
                val ww = if (movingField != null && movingField.id == FIELD_PREFIX + f.name && fieldSel?.let { fs -> fs.page == w.page && sameRect(fs.pts[0], w.rect) } == true)
                    w.copy(rect = movingField.bounds()) else w
                draw.drawField(c, f, ww, ses.fieldValue(f), m, userScale(p), f.name == activeField)
            }
            // Markierungen
            for ((mk, q) in markQuads[p].orEmpty()) {
                if (handleKind >= 300 && mk.id == selMarkId) continue
                draw.drawMarkup(c, q, mk.type, mk.color, mk.opacity, m, emphasize = false, glow = mk.id == selMarkId)
            }
            // Formen
            val annotationFilter = ses?.annotationFilter
            if (ses != null) for (sh in ses.shapes) {
                if (annotationFilter?.inDocument(AnnotationFilter.kind(sh), sh.color) == false) continue
                if (sh.page != p) continue
                if (editNow != null && sh.id == editNow?.id) continue
                if (sh.id == hiddenShapeId) continue
                draw.draw(c, sh, m, userScale(p))
            }
            editNow?.let { if (it.page == p && !isFieldCarrier(it)) draw.draw(c, it, m, userScale(p)) }
            // V39: Vorschau-Rahmen (erkannte Formularfelder, Bilder im Ausschnitt-Werkzeug)
            for ((op, r) in overlayRects) if (op == p) {
                val q = floatArrayOf(r[0], r[1], r[2], r[3]); m.mapPoints(q)
                val rr = RectF(min(q[0], q[2]), min(q[1], q[3]), max(q[0], q[2]), max(q[1], q[3]))
                c.drawRect(rr, overlayFill); c.drawRect(rr, overlayStroke)
            }
            // Treffer, Vorlesen, Auswahl, Vorschau
            if (ses != null) {
                for (h in searchHits) drawSpan(c, ses, h, p, m) { q -> draw.drawHit(c, q, m, h == currentHit) }
                speakSpan?.let { sp -> drawSpan(c, ses, sp, p, m) { q -> draw.drawHit(c, q, m, true) } }
                (handleSpan?.takeIf { textSel != null } ?: textSel)?.let { sp -> drawSpan(c, ses, sp, p, m) { q -> draw.drawSelection(c, q, m) } }
                textPreview?.let { (sp, type, col) -> drawSpan(c, ses, sp, p, m) { q ->
                    if (type == null) draw.drawSelection(c, q, m) else draw.drawMarkup(c, q, type, col, 0.8f, m)
                } }
            }
            c.restoreToCount(layer)
            drawToolPreview(c, p, m)
        }
        shownBase.keys.retainAll(visibleNow)
        for (p in nearby) { queue.requestPreview(p, boxes[p].dispW, boxes[p].dispH, front = false); queue.requestBase(p, baseWidth(p), boxes[p].dispW, boxes[p].dispH) }
        for (p in farther) queue.requestPreview(p, boxes[p].dispW, boxes[p].dispH, front = false)
        drawSelectionDecor(c)
        drawLinkHover(c)
        if (lasso.size >= 4) {
            val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Xo.ACCENT; style = Paint.Style.STROKE; strokeWidth = 1.6f * d; pathEffect = android.graphics.DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f) }
            val lf = Paint().apply { color = 0x2823A6E0; style = Paint.Style.FILL }
            val lpath = Path(); lpath.moveTo(lasso[0], lasso[1]); for (k in 2 until lasso.size - 1 step 2) lpath.lineTo(lasso[k], lasso[k + 1]); lpath.close()
            c.drawPath(lpath, lf); c.drawPath(lpath, lp)
        }
        if (multiIds.isNotEmpty() || marquee != null) {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Xo.ACCENT; style = Paint.Style.STROKE; strokeWidth = 1.4f * d }
            for ((id, bounds) in annotationRects()) if (id in multiIds) c.drawRect(bounds, stroke)
            marquee?.let { box ->
                val fill = Paint().apply { color = 0x3823A6E0; style = Paint.Style.FILL }
                c.drawRect(box, fill)
                c.drawRect(box, stroke)
            }
        }
    }

    private fun sameRect(a: FloatArray, b: FloatArray): Boolean {
        fun n(r: FloatArray) = floatArrayOf(min(r[0], r[2]), min(r[1], r[3]), max(r[0], r[2]), max(r[1], r[3]))
        val x = n(a); val y = n(b)
        return (0..3).all { abs(x[it] - y[it]) < 0.5f }
    }

    private fun annotationRects(): List<Pair<String, RectF>> {
        val session = host?.session() ?: return emptyList()
        val filter = session.annotationFilter
        val shapes = session.shapes.filter { filter.inDocument(AnnotationFilter.kind(it), it.color) }.groupBy { it.page }
        val viewport = RectF(0f, 0f, width.toFloat(), height.toFloat())
        return buildList {
            for (page in pageRect.keys) {
                val rect = screenRect(page) ?: continue
                if (!RectF.intersects(rect, viewport)) continue
                val matrix = userToScreen(page) ?: continue
                for ((mark, quads) in markQuads[page].orEmpty()) for (quad in quads) {
                    val bounds = RectF(minOf(quad[0], quad[2], quad[4], quad[6]), minOf(quad[1], quad[3], quad[5], quad[7]),
                        maxOf(quad[0], quad[2], quad[4], quad[6]), maxOf(quad[1], quad[3], quad[5], quad[7]))
                    matrix.mapRect(bounds)
                    add(mark.id to bounds)
                }
                for (shape in shapes[page].orEmpty()) {
                    val b = shape.outerBounds()
                    val bounds = RectF(b[0], b[1], b[2], b[3])
                    matrix.mapRect(bounds)
                    add(shape.id to bounds)
                }
            }
        }
    }

    fun multiSelectionRect(): RectF? {
        val range = RectF()
        for ((id, rect) in annotationRects()) if (id in multiIds) range.union(rect)
        return range.takeUnless { it.isEmpty }
    }

    private inline fun drawSpan(c: Canvas, ses: DocSession, sp: Span, p: Int, m: Matrix, f: (List<FloatArray>) -> Unit) {
        val q = Geometry.quads(ses.rd, sp.start, sp.end)[p] ?: return
        f(q)
    }

    private fun drawToolPreview(c: Canvas, p: Int, m: Matrix) {
        val t = tool
        eraserAt?.let { e -> if (t == Tool.ERASER && p == tPage) {
            val r = eraserRadius(p) * userScale(p)
            eraserPaint.style = Paint.Style.FILL; eraserPaint.color = 0x33FFFFFF; c.drawCircle(e[0], e[1], r, eraserPaint)
            eraserPaint.style = Paint.Style.STROKE; eraserPaint.strokeWidth = 1.5f * d; eraserPaint.color = 0xFF808080.toInt(); c.drawCircle(e[0], e[1], r, eraserPaint)
        } }
        val st = t?.let { host?.style(it) }
        if (p == tPage && t != null && st != null) {
            val now = 0L
            when {
                isInk(t) && ink.size >= 2 ->
                    draw.draw(c, Shape("_", ShapeKind.INK, p, listOf(ink.toFloatArray()), st.color, null, st.opacity, st.width, highlighter = t == Tool.MARKER,
                        data = if (st.pressure) open.pdfreader.ultimate.core.ShapeData.withPressure("", listOf(inkPr.toFloatArray())) else ""), m, userScale(p))
                t == Tool.SMART && textAnchor == -2 -> { val a = dragStart; val b = dragNow
                    if (a != null && b != null) draw.draw(c, Shape("_", ShapeKind.AREA, p, listOf(Shape.normRect(a[0], a[1] - 5, b[0], b[1] + 5)), st.color, opacity = 0.5f, width = 0f), m, userScale(p)) }
                else -> {
                    val a = dragStart; val b = dragNow
                    if (a != null && b != null && t.shape != null && t.fillMark == null && t != Tool.COMB && t != Tool.DATE) {
                        val k = t.shape
                        val pts = when (k) {
                            ShapeKind.LINE, ShapeKind.ARROW -> floatArrayOf(a[0], a[1], b[0], b[1])
                            ShapeKind.CLOUD -> { val r = Shape.normRect(a[0], a[1], b[0], b[1]); floatArrayOf(r[0], r[1], r[2], r[1], r[2], r[3], r[0], r[3]) }
                            else -> Shape.normRect(a[0], a[1], b[0], b[1])
                        }
                        if (t == Tool.CALLOUT) draw.draw(c, calloutShape("_", p, a, b, st, 0L, preview = true), m, userScale(p))
                        else if (k != ShapeKind.NOTE && k != ShapeKind.CARET) {
                            // V17: Strichstil, Wolkenrand und Linienenden schon beim Aufziehen zeigen
                            val data = if (t.measure != null) "" else open.pdfreader.ultimate.core.ShapeData.with("", "dash" to (if (st.dash == 1) 1 else null),
                                "cloud" to (if (st.dash == 2 && (k == ShapeKind.RECT || k == ShapeKind.ELLIPSE)) 1 else null),
                                "ls" to st.lineStart.takeIf { it != "None" && (k == ShapeKind.LINE || k == ShapeKind.ARROW) },
                                "le" to (if (k == ShapeKind.LINE || k == ShapeKind.ARROW) st.lineEnd else null))
                            draw.draw(c, Shape("_", k, p, listOf(pts), st.color, st.fill, st.opacity, max(0.3f, st.width), font = st.font, fontSize = st.fontSize, textColor = st.textColor, created = now, data = data), m, userScale(p))
                        }
                    }
                }
            }
        }
        if (p == polyPage && poly.size >= 2) {
            val pt = poly.toFloatArray().copyOf(); m.mapPoints(pt)
            val pc = host?.style(polyTool ?: Tool.POLYGON)?.color ?: Color.RED
            selBox.color = pc
            path.reset(); path.moveTo(pt[0], pt[1]); for (k in 2 until pt.size - 1 step 2) path.lineTo(pt[k], pt[k + 1])
            hover?.let { path.lineTo(it[0], it[1]) }
            c.drawPath(path, selBox)
            for (k in 0 until pt.size / 2) c.drawCircle(pt[2 * k], pt[2 * k + 1], HANDLE_R * d, hPaint)
            selBox.color = Selection.HANDLE_COLOR
        }
    }

    private fun drawSelectionDecor(c: Canvas) {
        val sh = editNow ?: selectedShape()
        if (sh != null) {
            if (sh.kind == ShapeKind.REDACT) return
            val m = userToScreen(sh.page) ?: return
            // V40 (Punkte 4, 11): winzige Griffe direkt auf dem Rahmen; beim Ziehen nur der Rahmen (man sieht, wo es hinkommt)
            val r = screenBounds(sh, m); r.inset(-1 * d, -1 * d)
            c.drawRect(r, selBox)
            snapGuide?.takeIf { editNow != null }?.let { g -> val q = floatArrayOf(g[0], g[1], g[2], g[1]); m.mapPoints(q); c.drawLine(q[0], q[1], q[2], q[3], guidePaint) }
            // V40 (Video 1): bei kleinen Formen (Kontrollkästchen) nur winzige Eckpunkte – das Kästchen bleibt sichtbar
            val small = r.width() < 44 * d || r.height() < 44 * d
            if (editNow == null) for ((k, x, y) in handlePoints()) {
                if (small && k in 0..7 && k != 0 && k != 2 && k != 5 && k != 7) continue
                val rad = (if (small && k < 100) 1.7f else HANDLE_R) * d
                c.drawCircle(x, y, rad, hPaint); c.drawCircle(x, y, rad, hRing)
            }
            return
        }
        val r = 11 * d
        for ((k, x, y) in handlePoints()) {
            val cy = y + r
            val cx = if (k == 300) x - r else x + r
            path.reset(); path.addCircle(cx, cy, r, Path.Direction.CW)
            if (k == 300) path.addRect(cx, cy - r, cx + r, cy, Path.Direction.CW) else path.addRect(cx - r, cy - r, cx, cy, Path.Direction.CW)
            c.drawPath(path, hPaint)
        }
    }

    // ------------------------------------------------------------------ Detailbilder

    private val detailRunnable = Runnable { requestDetail() }
    fun scheduleDetail() { removeCallbacks(detailRunnable); postDelayed(detailRunnable, 140) }

    private fun requestDetail() {
        if (zoom < 1.15f) { queue.clearDetails(); return }
        val jobs = ArrayList<PageRenderQueue.DetailJob>()
        val view = RectF(0f, 0f, width.toFloat(), height.toFloat())
        for ((p, lr) in pageRect) {
            val r = screenRect(p) ?: continue
            val i = RectF()
            if (!i.setIntersect(r, view)) continue
            val w = i.width().toInt(); val h = i.height().toInt()
            if (w < 2 || h < 2) continue
            val k = s * zoom
            val m = Matrix().apply { setScale(k, k); postTranslate(r.left - i.left, r.top - i.top) }
            jobs.add(PageRenderQueue.DetailJob(p, zoom, i.left + sx, i.top + sy, w, h, m))
            if (lr.width() < 0) break
        }
        queue.requestDetails(jobs)
    }

    // ------------------------------------------------------------------ Zustand

    fun state(): IntArray = intArrayOf(currentPage, (zoom * 1000).toInt(), sx.toInt(), sy.toInt())

    fun restore(st: IntArray?) {
        if (st == null || st.size < 4) return
        post {
            zoom = st[1] / 1000f
            if (!cfg.continuous) { unitIndex = units.indexOfFirst { st[0] in it }.coerceAtLeast(0); relayout() }
            sx = st[2].toFloat(); sy = st[3].toFloat(); clamp(); updateCurrentPage(); invalidate(); scheduleDetail()
        }
    }

    companion object {
        fun newId(): String = java.util.UUID.randomUUID().toString()
        const val FIELD_PREFIX = "field:"
        /** V40: Halbmesser der Griffpunkte in dp (winzig; der Greifbereich bleibt groß). */
        const val HANDLE_R = 2.6f
    }
}
