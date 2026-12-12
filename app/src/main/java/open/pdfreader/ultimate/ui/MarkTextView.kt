package open.pdfreader.ultimate.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.text.Layout
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import open.pdfreader.ultimate.core.MarkType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Absatz im Lesemodus. Android zeichnet Textmarker im selben Layout wie die Glyphen,
 * auch bei gedehnten Wortabständen im Blocksatz. Linien und Griffe sind zusätzliche Ebenen.
 */
class MarkTextView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) :
    AppCompatTextView(readingContext(ctx), attrs) {

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(withDocumentWeights(newConfig))
    }

    /** Markierung im Absatz (lokale Offsets). */
    data class Deco(val start: Int, val end: Int, val type: MarkType, val color: Int, val alpha: Float, val id: String?)

    var paraIndex = -1
    var paraStart = 0
    var decos: List<Deco> = emptyList()
        set(v) { if (field != v) { field = v; highlightDirty = true; invalidate() } }
    var preview: Deco? = null
        set(v) { if (field != v) { field = v; highlightDirty = true; invalidate() } }
    var flash: Deco? = null
        set(v) { field = v; invalidate() }
    var eraseHint: Deco? = null
        set(v) { field = v; invalidate() }
    /** Zusätzliche Flächen hinter dem Text: Textauswahl, Suchtreffer, Vorlese-Stelle. */
    var extra: List<Deco> = emptyList()
        set(v) { if (field != v) { field = v; highlightDirty = true; invalidate() } }
    /** V20 (Video 6): ausgewählte Markierung leuchtet auf (dunklerer Farbton, wie Xodo). */
    var glowId: String? = null
        set(v) { if (field != v) { field = v; highlightDirty = true; invalidate() } }
    /** Markierung, die gerade über einen Anfasser verändert wird (stattdessen wird die Vorschau gezeigt). */
    var hiddenId: String? = null
        set(v) { if (field != v) { field = v; highlightDirty = true; invalidate() } }

    /** Trennlinie über dem Absatz (Artikelanfang). */
    var dividerColor = 0
    var showDivider = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val rect = RectF()
    private val radius = 3f * resources.displayMetrics.density

    private var highlightDirty = true
    private var highlightText: Spannable? = null
    private val backgrounds = ArrayList<MarkerBackground>()

    private class MarkerBackground(val color: Int) : CharacterStyle(), UpdateAppearance {
        override fun updateDrawState(paint: TextPaint) {
            paint.bgColor = ColorUtils.compositeColors(color, paint.bgColor)
        }
    }

    fun updateHighlightSpans() {
        val current = text as? Spannable ?: return
        if (!highlightDirty && current === highlightText) return
        if (current === highlightText) backgrounds.forEach(current::removeSpan)
        backgrounds.clear()
        highlightText = current
        highlightDirty = false

        fun add(d: Deco) {
            if (d.type != MarkType.HIGHLIGHT || d.end <= d.start || d.start < 0 || d.end > current.length) return
            val bg = MarkerBackground(withAlpha(d.color, d.alpha))
            current.setSpan(bg, d.start, d.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            backgrounds.add(bg)
        }
        extra.forEach(::add)
        for (d in decos) if (hiddenId == null || d.id != hiddenId) add(d)
        glowId?.let { g -> for (d in decos) if (d.id == g && d.id != hiddenId && d.end > d.start && d.start >= 0 && d.end <= current.length) {
            val bg = MarkerBackground(if (d.type == MarkType.HIGHLIGHT) Color.argb(54, 0, 0, 0) else withAlpha(d.color, 0.28f))
            current.setSpan(bg, d.start, d.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); backgrounds.add(bg)
        } }
        preview?.let(::add)
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout
        if (l != null) {
            canvas.save()
            canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
            flash?.let { drawOutline(canvas, it) }
            canvas.restore()
        }
        super.onDraw(canvas)
        if (l != null) {
            canvas.save()
            canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
            for (d in decos) if (d.type != MarkType.HIGHLIGHT && (hiddenId == null || d.id != hiddenId)) drawLine(canvas, d)
            preview?.let { if (it.type != MarkType.HIGHLIGHT) drawLine(canvas, it) }
            eraseHint?.let { drawErase(canvas, it) }
            canvas.restore()
        }
        if (showDivider && dividerColor != 0) {
            fill.color = dividerColor
            val y = 0f
            canvas.drawRect(paddingLeft.toFloat(), y, (width - paddingRight).toFloat(), y + resources.displayMetrics.density, fill)
        }
    }

    /** Für jede betroffene Zeile: linker/rechter Rand des Bereichs und Grundlinie. */
    private inline fun forLines(d: Deco, block: (x1: Float, x2: Float, top: Float, baseline: Float, bottom: Float) -> Unit) {
        val l = layout ?: return
        val len = text.length
        val s = d.start.coerceIn(0, len)
        val e = d.end.coerceIn(0, len)
        if (s >= e) return
        val fm = paint.fontMetrics
        val first = l.getLineForOffset(s)
        val last = l.getLineForOffset(max(s, e - 1))
        for (line in first..last) {
            val ls = max(s, l.getLineStart(line))
            var le = min(e, l.getLineEnd(line))
            while (le > ls && text[le - 1].isWhitespace()) le--
            if (le <= ls) continue
            rangeBounds(ls, le, rect)
            if (rect.width() <= 0f) continue
            val base = l.getLineBaseline(line).toFloat()
            block(rect.left, rect.right, base + fm.ascent, base, base + fm.descent)
        }
    }

    private var characterPositions = FloatArray(0)
    private var positionsLayout: Layout? = null
    private var positionsLine = -1
    private val useCharacterPositions get() =
        Build.VERSION.SDK_INT >= 34 && justificationMode != Layout.JUSTIFICATION_MODE_NONE
    private val boundsPath = Path()

    private fun fillPositions(l: Layout, line: Int) {
        if (l === positionsLayout && line == positionsLine) return
        val start = l.getLineStart(line)
        val end = l.getLineVisibleEnd(line)
        val size = (end - start) * 4
        if (characterPositions.size < size) characterPositions = FloatArray(size)
        l.fillCharacterBounds(start, end, characterPositions, 0)
        positionsLayout = l
        positionsLine = line

        // Androids Zeichenabfrage liefert auf manchen Versionen die Grundabstände.
        // Die zusätzliche Breite liegt in den sichtbaren Leerzeichen der Zeile.
        val lineEnd = l.getLineEnd(line)
        if (start == end || lineEnd >= text.length || text[lineEnd - 1] == '\n') return
        var left = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        val spaces = ArrayList<Float>()
        for (i in start until end) {
            val p = (i - start) * 4
            val x1 = characterPositions[p]
            val x2 = characterPositions[p + 2]
            left = min(left, x1)
            right = max(right, x2)
            if (text[i] == ' ' && x2 > x1) spaces.add(x2)
        }
        if (spaces.isEmpty()) return
        val lineLeft = l.getLineLeft(line)
        val extra = (l.getLineRight(line) - lineLeft - (right - left)) / spaces.size
        if (abs(extra) < 0.25f) return
        val alignment = lineLeft - left
        fun adjusted(x: Float) = x + alignment + extra * spaces.count { it <= x + 0.02f }
        for (p in 0 until size step 4) {
            characterPositions[p] = adjusted(characterPositions[p])
            characterPositions[p + 2] = adjusted(characterPositions[p + 2])
        }
    }

    /** Zeilenstück in Layoutkoordinaten, einschließlich der gedehnten Abstände im Blocksatz. */
    fun rangeBounds(start: Int, end: Int, out: RectF) {
        val l = layout ?: run { out.setEmpty(); return }
        if (!useCharacterPositions) {
            boundsPath.reset()
            l.getSelectionPath(start, end, boundsPath)
            boundsPath.computeBounds(out, true)
            return
        }
        val line = l.getLineForOffset(start)
        val lineStart = l.getLineStart(line)
        val lineEnd = min(end, l.getLineVisibleEnd(line))
        out.setEmpty()
        if (start >= lineEnd) return
        fillPositions(l, line)
        for (i in start until lineEnd) {
            val p = (i - lineStart) * 4
            out.union(characterPositions[p], characterPositions[p + 1],
                characterPositions[p + 2], characterPositions[p + 3])
        }
    }

    /** Cursorposition im Blocksatz anhand der Zeichenpositionen. */
    fun offsetForTouch(x: Float, y: Float): Int {
        val l = layout ?: return 0
        if (!useCharacterPositions) return getOffsetForPosition(x, y)
        val line = l.getLineForVertical((y - totalPaddingTop).toInt() + scrollY)
        val start = l.getLineStart(line)
        val end = l.getLineVisibleEnd(line)
        if (start >= end) return start
        val tx = x - totalPaddingLeft + scrollX
        fillPositions(l, line)
        var closest = start
        var distance = Float.MAX_VALUE
        for (i in start until end) {
            val p = (i - start) * 4
            val left = characterPositions[p]
            val right = characterPositions[p + 2]
            if (left >= right) continue
            val before = abs(tx - left) <= abs(tx - right)
            val dx = abs(tx - if (before) left else right)
            if (dx < distance) {
                distance = dx
                closest = if (before != l.isRtlCharAt(i)) i else i + 1
            }
        }
        return closest
    }

    private fun drawLine(c: Canvas, d: Deco) {
        stroke.color = withAlpha(d.color, max(0.75f, d.alpha))
        stroke.strokeWidth = max(2f, textSize * 0.09f)
        forLines(d) { x1, x2, top, base, bottom ->
            val y = when (d.type) {
                MarkType.STRIKEOUT -> base - (base - top) * 0.33f
                else -> base + (bottom - base) * 0.45f
            }
            if (d.type == MarkType.SQUIGGLY) {
                path.reset()
                val step = textSize * 0.18f
                var x = x1; var up = true
                path.moveTo(x, y)
                while (x < x2) { x += step; path.lineTo(min(x, x2), if (up) y - step * 0.5f else y); up = !up }
                c.drawPath(path, stroke)
            } else c.drawLine(x1, y, x2, y, stroke)
        }
    }

    private fun drawOutline(c: Canvas, d: Deco) {
        stroke.color = withAlpha(d.color, 1f)
        stroke.strokeWidth = 2.5f * resources.displayMetrics.density
        forLines(d) { x1, x2, top, _, bottom ->
            rect.set(x1 - 3f, top - 1f, x2 + 3f, bottom + 3f)
            c.drawRoundRect(rect, radius, radius, stroke)
        }
    }

    private fun drawErase(c: Canvas, d: Deco) {
        stroke.color = Color.argb(200, 220, 40, 40)
        stroke.strokeWidth = 2f * resources.displayMetrics.density
        forLines(d) { x1, x2, top, _, bottom ->
            c.drawLine(x1, top, x2, bottom, stroke)
            c.drawLine(x1, bottom, x2, top, stroke)
        }
    }

    companion object {
        private fun readingContext(ctx: Context): Context {
            val config = ctx.resources.configuration
            val reading = withDocumentWeights(config)
            return if (reading === config) ctx else ctx.createConfigurationContext(
                Configuration().apply { fontWeightAdjustment = 0 }
            )
        }

        /** Androids Gewichtsanpassung für die Oberfläche auf den Dokumenttext ausklammern. */
        private fun withDocumentWeights(config: Configuration): Configuration {
            if (Build.VERSION.SDK_INT < 31 || config.fontWeightAdjustment == 0 ||
                config.fontWeightAdjustment == Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED) return config
            return Configuration(config).apply { fontWeightAdjustment = 0 }
        }

        fun withAlpha(color: Int, a: Float) = Color.argb((a.coerceIn(0f, 1f) * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
    }
}
