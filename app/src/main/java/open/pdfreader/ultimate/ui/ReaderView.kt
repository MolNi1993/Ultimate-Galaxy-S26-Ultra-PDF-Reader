package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lesemodus-Liste mit Stift-Logik wie Xodo „Stift als Stift“:
 * - S-Pen (ohne Taste) zieht über den Text → markiert sofort (Vorschau während des Ziehens, am Rand automatisch scrollen)
 * - S-Pen antippen → Markierung/Link unter dem Stift öffnen
 * - S-Pen mit gedrückter Taste → Radierer (Markierungen löschen) oder Scrollen (einstellbar)
 * - Finger scrollt und zoomt (zwei Finger); Finger lange drücken und ziehen → markiert ebenfalls
 * - Handflächen: Fingerberührungen, während der Stift aufliegt, werden ignoriert
 * - Anfasser-Modus (V2): Anfang/Ende der gewählten Markierung mit Stift oder Finger ziehen → Bereich wächst/schrumpft
 * - Bei gewählter Markierung kann der Stift mit einem vertikalen Wisch neben den Griffen scrollen
 */
class ReaderView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : RecyclerView(ctx, attrs) {

    interface Host {
        val penHighlights: Boolean
        val penErases: Boolean get() = false
        val selectingRedaction: Boolean get() = false
        /** V49: Finger überstreicht Text (Funktionsmarker bei „Mit dem Finger zeichnen“). */
        val fingerSelectsText: Boolean get() = false
        val fingerLongPress: Boolean
        val penButtonAction: String
        /** V23: Stift setzt auf (Taste gedrückt?) – vor dem Zug. */
        fun onPenDown(button: Boolean) {}
        /** V23: Tipp mit Tastenaktion; true = erledigt. */
        fun penTap(offset: Int): Boolean = false
        /** V23: „Text auswählen“ per kurzem Tastendruck vorgemerkt. */
        val penSelectArmed: Boolean get() = false
        val palmRejection: Boolean
        fun previewRange(anchor: Int, focus: Int)
        fun clearPreview()
        fun commitRange(anchor: Int, focus: Int, source: String)
        fun eraseAt(offset: Int, final: Boolean)
        fun tapAt(offset: Int, view: MarkTextView?, localOffset: Int, pen: Boolean)
        /** V20: Stift tippt auf weiße, textfreie Fläche – Markieren beenden, nichts markieren. */
        fun tapBlank(pen: Boolean) {}
        fun onPinch(factor: Float, end: Boolean)
        fun log(msg: String)
        /** Sichtbare Anfasser der gewählten Markierung (leer = keine Auswahl). */
        fun handles(): List<Handle> = emptyList()
        fun onHandleDown(which: Int) {}
        fun onHandleDrag(which: Int, offset: Int, tx: Float, ty: Float) {}
        fun onHandleUp(which: Int, offset: Int) {}
        /** Lange drücken mit dem Finger: true = Text auswählen statt markieren. */
        fun longPressSelects(): Boolean = false
        fun onLongPressSelect(offset: Int) {}
        fun hasSelectedMark(): Boolean = false
        /** V49 (Punkt 4): Ausschnitt im Lesemodus – 0 Rechteck, 1 frei, sonst aus (-1). */
        fun readSnapshotMode(): Int = -1
        fun onReadSnapshot(rect: android.graphics.RectF, lasso: FloatArray?) {}
    }

    /** Anfasser: which 0 = Anfang, 1 = Ende; (cx, cy) Mittelpunkt des Tropfens, (tx, ty) Textpunkt, auf den er zeigt. */
    data class Handle(val which: Int, val cx: Float, val cy: Float, val tx: Float, val ty: Float)

    private enum class Owner { NONE, PEN, PEN_SCROLL, FINGER, FINGER_DRAW, IGNORE, HANDLE, SNAP }
    private enum class PenMode { PENDING, DRAW, ERASE, SCROLL }

    var host: Host? = null
    /** V42: Antippen eines Bildes im Lesemodus (true = erledigt). */
    var imageHit: ((Float, Float) -> Boolean)? = null
    private var owner = Owner.NONE
    private var penMode = PenMode.PENDING
    private var penErase = false
    private var penPanAllowed = false
    private var penPointerId = -1
    private var penDown = false
    private var lastPenUp = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var anchor = -1
    private var focus = -1
    private var moves = 0
    private var scaling = false
    private var superCancelled = false
    private val density = resources.displayMetrics.density
    private val penSlop = 6f * density
    private val handleRadius = 30f * density
    private val handleRadiusFinger = 20f * density
    /** Berührung hat eine laufende Scrollbewegung angehalten → kein Antippen. */
    private var tapBlocked = false
    private var handleWhich = -1
    private var handleDownX = 0f
    private var handleDownY = 0f
    private var handleMoved = false
    private var handlePen = false
    private var grabDx = 0f
    private var grabDy = 0f

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { scaling = true; return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean { host?.onPinch(detector.scaleFactor, false); return true }
        override fun onScaleEnd(detector: ScaleGestureDetector) { host?.onPinch(1f, true) }
    }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (scaling || tapBlocked) return false
            if (imageHit?.invoke(e.x, e.y) == true) return true
            val (v, local) = hit(e.x, e.y)
            host?.tapAt(v?.let { it.paraStart + local } ?: -1, v, local, false)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val h = host ?: return
            if (scaling || tapBlocked || owner != Owner.FINGER) return
            val a = offsetAt(e.x, e.y)
            if (a < 0) return
            if (h.longPressSelects()) {
                owner = Owner.IGNORE
                cancelSuper(e)
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                h.onLongPressSelect(a)
                return
            }
            if (!h.fingerLongPress) return
            owner = Owner.FINGER_DRAW
            anchor = a; focus = a
            lastX = e.x; lastY = e.y
            cancelSuper(e)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            h.log(tr("Finger: lange gedrückt bei Offset {1} – markieren", a))
            h.previewRange(anchor, focus)
        }
    })

    /** V15: Vollbild umschalten wie Xodo – der Text bleibt an seiner Stelle auf dem Bildschirm (siehe PageView.holdScreenUntil). */
    var holdScreenUntil = 0L
    private val screenLoc = IntArray(2)
    private var hasScreenLoc = false
    private fun holdingScreen() = hasScreenLoc && android.os.SystemClock.uptimeMillis() < holdScreenUntil

    override fun dispatchDraw(c: android.graphics.Canvas) {
        if (!holdingScreen()) { getLocationOnScreen(screenLoc); hasScreenLoc = isLaidOut && width > 0 }
        super.dispatchDraw(c)
        // V49 (Punkt 4): Rahmen bzw. Umriss des Ausschnitts
        if (snapPts.size >= 4) {
            val path = android.graphics.Path()
            if (snapRect) { val r = snapBox(); path.addRect(r, android.graphics.Path.Direction.CW) }
            else { path.moveTo(snapPts[0], snapPts[1]); var k = 2; while (k + 1 < snapPts.size) { path.lineTo(snapPts[k], snapPts[k + 1]); k += 2 }; path.close() }
            c.drawPath(path, snapFill); c.drawPath(path, snapLine)
        }
    }

    // ---------------------------------------------------------------- V49 (Punkt 4): Ausschnitt im Lesemodus
    private val snapPts = ArrayList<Float>()
    private var snapRect = true
    private val snapLine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; strokeWidth = 2f * resources.displayMetrics.density; color = 0xFF23A6E0.toInt()
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f * resources.displayMetrics.density, 5f * resources.displayMetrics.density), 0f)
    }
    private val snapFill = android.graphics.Paint().apply { style = android.graphics.Paint.Style.FILL; color = 0x2223A6E0 }
    private fun snapBox() = android.graphics.RectF(minOf(snapPts[0], snapPts[snapPts.size - 2]), minOf(snapPts[1], snapPts[snapPts.size - 1]),
        maxOf(snapPts[0], snapPts[snapPts.size - 2]), maxOf(snapPts[1], snapPts[snapPts.size - 1]))

    private fun handleSnap(ev: MotionEvent) {
        val h = host ?: return
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopScroll(); parent?.requestDisallowInterceptTouchEvent(true)
                snapRect = h.readSnapshotMode() != 1
                snapPts.clear(); snapPts.add(ev.x); snapPts.add(ev.y); snapPts.add(ev.x); snapPts.add(ev.y); invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (snapRect) { snapPts[snapPts.size - 2] = ev.x; snapPts[snapPts.size - 1] = ev.y }
                else if (hypot(ev.x - snapPts[snapPts.size - 2], ev.y - snapPts[snapPts.size - 1]) > 3 * density) { snapPts.add(ev.x); snapPts.add(ev.y) }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val box = if (snapRect) snapBox() else {
                    var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
                    var k = 0; while (k + 1 < snapPts.size) { x0 = minOf(x0, snapPts[k]); x1 = maxOf(x1, snapPts[k]); y0 = minOf(y0, snapPts[k + 1]); y1 = maxOf(y1, snapPts[k + 1]); k += 2 }
                    android.graphics.RectF(x0, y0, x1, y1)
                }
                val lasso = if (snapRect) null else snapPts.toFloatArray()
                snapPts.clear(); invalidate()
                owner = Owner.NONE
                if (box.width() > 8 * density && box.height() > 8 * density) h.onReadSnapshot(box, lasso) else h.onReadSnapshot(android.graphics.RectF(), null)
            }
            MotionEvent.ACTION_CANCEL -> { snapPts.clear(); invalidate(); owner = Owner.NONE }
        }
    }

    /**
     * V37 (Video 1a): Ein Mess-Durchgang ohne feste Größe (UNSPECIFIED/AT_MOST) lässt RecyclerView die Absätze
     * probehalber mit unbegrenzter Breite anlegen – jeder Absatz einzeilig. Am Dokumentende reichten die Absätze dann
     * nicht mehr bis zum unteren Rand, die Liste schob ihren Anker mehrere Absätze nach oben, und der Text sprang
     * (z. B. beim Umschalten des Vollbilds). Die Liste füllt immer ihre Fläche aus; solche Durchgänge übernehmen daher
     * nur die bisherige Größe, ohne die Absätze neu anzulegen.
     */
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val exact = MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY && MeasureSpec.getMode(heightSpec) == MeasureSpec.EXACTLY
        if (!exact && isLaidOut && width > 0 && height > 0) {
            setMeasuredDimension(resolveSize(width, widthSpec), resolveSize(height, heightSpec))
            return
        }
        super.onMeasure(widthSpec, heightSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (holdingScreen()) keepOnScreen()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (holdingScreen()) keepOnScreen()
        super.onLayout(changed, l, t, r, b)
        if (!holdingScreen()) { getLocationOnScreen(screenLoc); hasScreenLoc = width > 0 }
    }

    /** Erste sichtbare Zeile so verschieben, dass sie auf dem Bildschirm dort bleibt, wo sie war (wirkt im nächsten Layout). */
    private fun keepOnScreen() {
        val now = IntArray(2); getLocationOnScreen(now)
        val dy = now[1] - screenLoc[1]
        if (dy == 0) return
        val lm = layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return
        val first = getChildAt(0) ?: return
        val pos = getChildAdapterPosition(first)
        if (pos == NO_POSITION) return
        lm.scrollToPositionWithOffset(pos, lm.getDecoratedTop(first) - paddingTop - dy)
        screenLoc[1] = now[1]
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val h = host ?: return super.dispatchTouchEvent(ev)
        val action = ev.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            superCancelled = false
            scaling = false
            val tool = ev.getToolType(0)
            val isPen = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
            val button = ev.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
            val stylusActive = penDown || (lastPenUp > 0L && SystemClock.uptimeMillis() - lastPenUp < 300)
            tapBlocked = scrollState != SCROLL_STATE_IDLE
            val rad = if (isPen) handleRadius else handleRadiusFinger
            val grab = if (!isPen && h.palmRejection && stylusActive) null
                else h.handles().filter { hypot(it.cx - ev.x, it.cy - ev.y) < rad }.minByOrNull { hypot(it.cx - ev.x, it.cy - ev.y) }
            owner = when {
                // V49 (Punkt 4): Ausschnitt (Stift oder Finger, ein Finger)
                h.readSnapshotMode() >= 0 && grab == null && ev.pointerCount == 1 -> Owner.SNAP
                grab != null -> Owner.HANDLE
                isPen && button && h.penButtonAction == "scroll" -> Owner.PEN_SCROLL
                isPen && button && (h.penButtonAction in PenButton.TEXT || PenButton.markTool(h.penButtonAction) != null) -> Owner.PEN
                isPen && h.penSelectArmed -> Owner.PEN
                isPen && (h.penHighlights || h.penErases || tool == MotionEvent.TOOL_TYPE_ERASER) -> Owner.PEN
                isPen && button && h.penButtonAction == "erase" -> Owner.PEN
                !isPen && h.palmRejection && stylusActive -> Owner.IGNORE
                !isPen && (h.selectingRedaction || h.fingerSelectsText) -> Owner.FINGER_DRAW
                else -> Owner.FINGER
            }
            h.log(tr("Berührung: {1}{2} → {3} (x={4}, y={5}, Druck {6})", toolName(tool), if (button) tr(" + Stifttaste") else "", owner.name.lowercase(), ev.x.toInt(), ev.y.toInt(), "%.2f".format(ev.pressure)))
            if (grab != null) {
                handleWhich = grab.which
                handleDownX = ev.x; handleDownY = ev.y; handleMoved = false; handlePen = isPen
                grabDx = grab.tx - ev.x
                grabDy = grab.ty - ev.y
                if (isPen) penDown = true
                stopScroll()
                parent?.requestDisallowInterceptTouchEvent(true)
                h.onHandleDown(grab.which)
            }
        }
        return when (owner) {
            Owner.PEN -> { handlePen(ev); true }
            Owner.IGNORE -> { if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) owner = Owner.NONE; true }
            Owner.FINGER_DRAW -> { handleFingerDraw(ev); true }
            Owner.HANDLE -> { handleHandle(ev); true }
            Owner.SNAP -> { if (ev.pointerCount > 1) { snapPts.clear(); invalidate(); owner = Owner.IGNORE } else handleSnap(ev); true }
            else -> handleFinger(ev)
        }
    }

    private fun handleFinger(ev: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(ev)
        if (owner != Owner.PEN_SCROLL) gestures.onTouchEvent(ev)
        val action = ev.actionMasked
        val result = if (scaling) {
            if (!superCancelled) cancelSuper(ev)
            true
        } else if (superCancelled) true else super.dispatchTouchEvent(ev)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            owner = Owner.NONE
            scaling = false
        }
        return result
    }

    private fun cancelSuper(ev: MotionEvent) {
        val c = MotionEvent.obtain(ev.downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, ev.x, ev.y, 0)
        super.dispatchTouchEvent(c)
        c.recycle()
        superCancelled = true
    }

    private fun handlePen(ev: MotionEvent) {
        val h = host ?: return
        val action = ev.actionMasked
        val idx = ev.findPointerIndex(penPointerId).takeIf { it >= 0 } ?: 0
        val x = ev.getX(idx)
        val y = ev.getY(idx)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                penPointerId = ev.getPointerId(0)
                penDown = true
                stopScroll()
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = x; downY = y; lastX = x; lastY = y
                moves = 0
                val tool = ev.getToolType(0)
                val button = ev.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
                penErase = h.penErases || tool == MotionEvent.TOOL_TYPE_ERASER || (button && h.penButtonAction == "erase")
                h.onPenDown(button)
                penPanAllowed = !button && !penErase && !h.selectingRedaction && h.hasSelectedMark()
                anchor = if (h.selectingRedaction) textOffsetAt(x, y) else offsetAt(x, y)
                focus = anchor
                penMode = PenMode.PENDING
            }
            MotionEvent.ACTION_MOVE -> {
                moves++
                if (penMode == PenMode.PENDING && hypot(x - downX, y - downY) > penSlop) {
                    penMode = when {
                        penErase -> PenMode.ERASE
                        penPanAllowed && isVerticalPenSwipe(x - downX, y - downY) -> PenMode.SCROLL
                        else -> PenMode.DRAW
                    }
                    if (penMode == PenMode.ERASE) h.eraseAt(anchor, false)
                    if (penMode == PenMode.SCROLL) {
                        lastY = downY
                        h.log(tr("Stift: mit ausgewählter Markierung scrollen (Lesemodus)"))
                    }
                }
                when (penMode) {
                    PenMode.DRAW -> {
                        val f = offsetAt(x, y)
                        if (f >= 0 && f != focus) { focus = f; h.previewRange(anchor, focus) }
                        updateAutoScroll(y)
                    }
                    PenMode.ERASE -> { h.eraseAt(offsetAt(x, y), false); updateAutoScroll(y) }
                    PenMode.SCROLL -> panWithPen(y)
                    PenMode.PENDING -> Unit
                }
                lastX = x
                if (penMode != PenMode.SCROLL) lastY = y
            }
            MotionEvent.ACTION_UP -> {
                penDown = false
                lastPenUp = SystemClock.uptimeMillis()
                stopAutoScroll()
                when (penMode) {
                    PenMode.PENDING -> {
                        if (penErase) h.eraseAt(anchor, true)
                        else if (h.selectingRedaction) h.commitRange(anchor, focus, tr("Stift"))
                        else if (imageHit?.invoke(downX, downY) == true) Unit
                        else if (h.penTap(anchor)) Unit
                        else if (!nearText(downX, downY)) h.tapBlank(true)
                        else {
                            val (v, local) = hit(downX, downY)
                            if (v != null) h.tapAt(v.paraStart + local, v, local, true)
                        }
                    }
                    PenMode.DRAW -> {
                        val f = offsetAt(x, y)
                        if (f >= 0) focus = f
                        h.log(tr("Stift: Strich {1}→{2} ({3} Bewegungen)", anchor, focus, moves))
                        h.commitRange(anchor, focus, tr("Stift"))
                    }
                    PenMode.ERASE -> h.eraseAt(-1, true)
                    PenMode.SCROLL -> panWithPen(y)
                }
                owner = Owner.NONE
            }
            MotionEvent.ACTION_POINTER_UP -> if (penMode == PenMode.SCROLL && ev.getPointerId(ev.actionIndex) == penPointerId) {
                panWithPen(y)
                penDown = false
                lastPenUp = SystemClock.uptimeMillis()
                owner = Owner.IGNORE
            }
            MotionEvent.ACTION_CANCEL -> {
                penDown = false
                lastPenUp = SystemClock.uptimeMillis()
                stopAutoScroll()
                h.log(tr("Stift: abgebrochen (System)"))
                h.clearPreview()
                if (penMode == PenMode.ERASE) h.eraseAt(-1, true)
                owner = Owner.NONE
            }
        }
    }

    private fun panWithPen(y: Float) {
        val dy = (lastY - y).roundToInt()
        if (dy == 0) return
        lastY -= dy
        scrollBy(0, dy)
    }

    private fun handleFingerDraw(ev: MotionEvent) {
        val h = host ?: return
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopScroll()
                parent?.requestDisallowInterceptTouchEvent(true)
                anchor = textOffsetAt(ev.x, ev.y)
                focus = anchor
            }
            MotionEvent.ACTION_MOVE -> {
                if (anchor < 0) return
                lastX = ev.x; lastY = ev.y
                val f = offsetAt(ev.x, ev.y)
                if (f >= 0 && f != focus) { focus = f; h.previewRange(anchor, focus) }
                updateAutoScroll(ev.y)
            }
            MotionEvent.ACTION_UP -> {
                stopAutoScroll()
                val f = offsetAt(ev.x, ev.y)
                if (f >= 0) focus = f
                h.commitRange(anchor, focus, tr("Finger"))
                owner = Owner.NONE
            }
            MotionEvent.ACTION_CANCEL -> { stopAutoScroll(); h.clearPreview(); owner = Owner.NONE }
        }
    }

    private fun handleHandle(ev: MotionEvent) {
        val h = host ?: return
        val tx = ev.x + grabDx
        val ty = ev.y + grabDy
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!handleMoved && hypot(ev.x - handleDownX, ev.y - handleDownY) < 6 * density) return
                handleMoved = true
                lastX = tx; lastY = ty
                h.onHandleDrag(handleWhich, offsetAt(tx, ty), tx, ty)
                updateAutoScroll(ev.y)
            }
            MotionEvent.ACTION_UP -> {
                stopAutoScroll()
                if (penDown) { penDown = false; lastPenUp = SystemClock.uptimeMillis() }
                owner = Owner.NONE
                if (!handleMoved) {
                    // nur angetippt (nicht gezogen) → wie ein normales Antippen behandeln
                    h.onHandleUp(handleWhich, -1)
                    val (v, local) = hit(handleDownX, handleDownY)
                    if (v != null) h.tapAt(v.paraStart + local, v, local, handlePen)
                } else h.onHandleUp(handleWhich, offsetAt(tx, ty))
            }
            MotionEvent.ACTION_CANCEL -> {
                stopAutoScroll()
                penDown = false
                h.onHandleUp(handleWhich, -1)
                owner = Owner.NONE
            }
        }
    }

    // ------------------------------------------------------------ Trefferprüfung

    /** Absatz und lokaler Offset unter (x, y); zwischen Absätzen der nächstgelegene. */
    fun hit(x: Float, y: Float): Pair<MarkTextView?, Int> {
        var best: View? = null
        var bestDist = Float.MAX_VALUE
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val top = c.top + c.translationY
            val bottom = c.bottom + c.translationY
            val d = when { y < top -> top - y; y > bottom -> y - bottom; else -> 0f }
            if (d < bestDist) { bestDist = d; best = c }
        }
        val tv = best as? MarkTextView ?: return null to -1
        val ly = (y - tv.top - tv.translationY).coerceIn(tv.totalPaddingTop.toFloat(), (tv.height - tv.totalPaddingBottom - 1).coerceAtLeast(0).toFloat())
        val lx = x - tv.left - tv.translationX
        val local = if (tv.layout == null) 0 else tv.offsetForTouch(lx, ly).coerceIn(0, tv.text.length)
        return tv to local
    }

    private fun textOffsetAt(x: Float, y: Float): Int {
        val (v, local) = hit(x, y)
        val l = v?.layout ?: return -1
        val ty = y - v.top - v.translationY - v.totalPaddingTop
        val tx = x - v.left - v.translationX - v.totalPaddingLeft
        if (ty < 0f || ty >= l.height) return -1
        val line = l.getLineForVertical(ty.toInt())
        if (tx < l.getLineLeft(line) || tx > l.getLineRight(line)) return -1
        return v.paraStart + local
    }

    /** V20: Liegt (x, y) auf einer Textzeile (mit kleiner Toleranz für die Stiftspitze)? */
    fun nearText(x: Float, y: Float): Boolean {
        val (v, _) = hit(x, y)
        val l = v?.layout ?: return false
        if (v.text.isBlank()) return false
        val tol = 8f * resources.displayMetrics.density
        val ty = y - v.top - v.translationY - v.totalPaddingTop
        val tx = x - v.left - v.translationX - v.totalPaddingLeft
        if (ty < -tol * 0.6f || ty > l.height + tol * 0.6f) return false
        val line = l.getLineForVertical(ty.toInt().coerceIn(0, (l.height - 1).coerceAtLeast(0)))
        if (l.getLineEnd(line) - l.getLineStart(line) <= 0) return false
        return tx >= l.getLineLeft(line) - tol && tx <= l.getLineRight(line) + tol
    }

    fun offsetAt(x: Float, y: Float): Int {
        val (v, local) = hit(x, y)
        return if (v == null) -1 else v.paraStart + local
    }

    // ------------------------------------------------------------ Automatisch scrollen am Rand

    private var autoScrolling = false
    private val autoScroll = object : Runnable {
        override fun run() {
            val drawing = (owner == Owner.PEN && (penMode == PenMode.DRAW || penMode == PenMode.ERASE)) ||
                owner == Owner.FINGER_DRAW || owner == Owner.HANDLE
            val speed = speedFor(lastY)
            if (!drawing || speed == 0) { autoScrolling = false; return }
            scrollBy(0, speed)
            val f = offsetAt(lastX, lastY)
            if (owner == Owner.HANDLE) host?.onHandleDrag(handleWhich, f, lastX, lastY)
            else if (penMode == PenMode.ERASE && owner == Owner.PEN) host?.eraseAt(f, false)
            else if (f >= 0 && f != focus) { focus = f; host?.previewRange(anchor, focus) }
            postOnAnimation(this)
        }
    }

    private fun speedFor(y: Float): Int {
        val zone = max(56f * density, height * 0.09f)
        val maxSpeed = 24f * density
        return when {
            y < zone && canScrollVertically(-1) -> -(((zone - y) / zone).coerceIn(0f, 1f) * maxSpeed).toInt().coerceAtLeast(2)
            y > height - zone && canScrollVertically(1) -> (((y - (height - zone)) / zone).coerceIn(0f, 1f) * maxSpeed).toInt().coerceAtLeast(2)
            else -> 0
        }
    }

    private fun updateAutoScroll(y: Float) {
        if (!autoScrolling && speedFor(y) != 0) { autoScrolling = true; postOnAnimation(autoScroll) }
    }

    private fun stopAutoScroll() { removeCallbacks(autoScroll); autoScrolling = false }

    companion object {
        fun toolName(t: Int) = when (t) {
            MotionEvent.TOOL_TYPE_STYLUS -> tr("Stift")
            MotionEvent.TOOL_TYPE_ERASER -> tr("Stift-Radierer")
            MotionEvent.TOOL_TYPE_FINGER -> tr("Finger")
            MotionEvent.TOOL_TYPE_MOUSE -> tr("Maus")
            else -> tr("Werkzeug {1}", t)
        }

        @Suppress("unused")
        private fun unused(a: Float) = abs(a)
    }
}

internal fun isVerticalPenSwipe(dx: Float, dy: Float): Boolean = abs(dy) > 1.5f * abs(dx)
