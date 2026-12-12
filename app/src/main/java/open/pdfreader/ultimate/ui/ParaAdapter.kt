package open.pdfreader.ultimate.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.ParaKind
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.Span

/** Darstellung des Lesemodus. */
data class ReaderStyle(
    val textSizeSp: Float,
    val lineSpacing: Float,
    val serif: Boolean,
    val background: Int,
    val text: Int,
    val link: Int,
    val divider: Int,
    val dark: Boolean,
    val marginPx: Int,
    val justify: Boolean,
) {
    /** Deckkraft der Textmarker-Fläche (hinter dem Text). */
    fun highlightAlpha(opacity: Float) = if (dark) 0.42f * opacity.coerceAtLeast(0.6f) else 0.62f * opacity.coerceAtLeast(0.5f) + 0.1f

    // ---------------------------------------------------------- V15: Farben aus der PDF an den Hintergrund anpassen

    private fun hsl(c: Int) = FloatArray(3).also { androidx.core.graphics.ColorUtils.colorToHSL(c, it) }
    private fun fromHsl(h: FloatArray) = androidx.core.graphics.ColorUtils.HSLToColor(h)

    /** Farbiger Text der PDF, lesbar auf dem jeweiligen Hintergrund (dunkel: aufgehellt, hell: nicht zu blass). */
    fun accentText(c: Int): Int {
        val h = hsl(c)
        if (dark) { if (h[2] < 0.66f) h[2] = 0.68f; h[1] = h[1].coerceAtMost(0.85f) }
        else if (h[2] > 0.55f) h[2] = 0.45f
        return fromHsl(h)
    }

    /** Hintergrund eines Kastens aus der PDF. */
    fun boxFill(c: Int): Int {
        if (c == 0) return 0
        val h = hsl(c)
        return when {
            isDarkBox(c) -> c
            dark -> fromHsl(floatArrayOf(h[0], h[1].coerceAtMost(0.35f), 0.17f))
            background != Color.WHITE -> androidx.core.graphics.ColorUtils.blendARGB(c, background, 0.35f)
            else -> c
        }
    }

    /** Rand eines Kastens aus der PDF. */
    fun boxStroke(c: Int): Int {
        if (c == 0) return 0
        if (!dark) return c
        val h = hsl(c)
        return fromHsl(floatArrayOf(h[0], h[1].coerceAtMost(0.5f), if (h[2] > 0.5f) 0.36f else 0.55f))
    }

    /** Dunkler Kasten (z. B. weiße Schrift auf Dunkelblau) – Text dann hell, in jedem Thema. */
    fun isDarkBox(c: Int) = c != 0 && androidx.core.graphics.ColorUtils.calculateLuminance(c) < 0.18

    companion object {
        fun of(theme: String, systemDark: Boolean, textSizeSp: Float, lineSpacing: Float, serif: Boolean, marginPx: Int, justify: Boolean): ReaderStyle {
            val mode = if (theme == "system") (if (systemDark) "dark" else "light") else theme
            return when (mode) {
                "dark" -> ReaderStyle(textSizeSp, lineSpacing, serif, Color.rgb(18, 18, 20), Color.rgb(228, 228, 228), Color.rgb(120, 180, 255), Color.rgb(70, 70, 76), true, marginPx, justify)
                "sepia" -> ReaderStyle(textSizeSp, lineSpacing, serif, Color.rgb(244, 236, 216), Color.rgb(59, 47, 30), Color.rgb(30, 90, 160), Color.rgb(200, 186, 160), false, marginPx, justify)
                else -> ReaderStyle(textSizeSp, lineSpacing, serif, Color.WHITE, Color.rgb(26, 26, 26), Color.rgb(25, 95, 190), Color.rgb(215, 215, 215), false, marginPx, justify)
            }
        }
    }
}

class LinkSpan(val url: String) : UnderlineSpan()

class ParaAdapter : RecyclerView.Adapter<ParaAdapter.Holder>() {

    class Holder(val tv: MarkTextView) : RecyclerView.ViewHolder(tv)

    var rd: ReflowDoc? = null
    lateinit var style: ReaderStyle
    /** Absatzindizes, an denen ein Artikel (Gliederungspunkt) beginnt. */
    var articleStarts: Set<Int> = emptySet()
    private var decosByPara: Map<Int, List<MarkTextView.Deco>> = emptyMap()
    var preview: Triple<Span, MarkType, Int>? = null
    /** Deckkraft der Vorschau (beim Anpassen einer vorhandenen Markierung deren eigene). */
    var previewOpacity = 0.8f
    var eraseHint: Span? = null
    var flash: Pair<Span, Int>? = null
    var hiddenId: String? = null
    /** V20: ausgewählte Markierung (leuchtet auf) */
    var glowId: String? = null
    var selection: Span? = null
    var hits: List<Span> = emptyList()
    var currentHit: Span? = null
    var speak: Span? = null
    /** Zusätzlicher Faktor beim Zoomen mit zwei Fingern (wird danach in die Schriftgröße übernommen). */
    var liveScale = 1f
    /** V42: Bilder der PDF im Lesemodus (Platz und Zeichnen über [Spacing]). */
    var images: ReaderImages? = null

    init { setHasStableIds(true) }

    override fun getItemId(position: Int) = position.toLong()
    override fun getItemCount() = rd?.paras?.size ?: 0

    fun setMarks(marks: List<Mark>) {
        val r = rd ?: return
        val map = HashMap<Int, MutableList<MarkTextView.Deco>>()
        for (m in marks) for (s in m.spans) {
            val first = r.paraIndexAt(s.start)
            val last = r.paraIndexAt((s.end - 1).coerceAtLeast(s.start))
            for (pi in first..last) {
                val p = r.paras[pi]
                val a = maxOf(s.start, p.start) - p.start
                val b = minOf(s.end, p.end) - p.start
                if (b > a) map.getOrPut(pi) { ArrayList() }.add(MarkTextView.Deco(a, b, m.type, m.color, style.highlightAlpha(m.opacity), m.id))
            }
        }
        // Textmarker zuerst (unten), damit Linien darüber liegen
        decosByPara = map.mapValues { (_, v) -> v.sortedBy { if (it.type == MarkType.HIGHLIGHT) 0 else 1 } }
    }

    fun decosFor(pi: Int) = decosByPara[pi].orEmpty()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val tv = MarkTextView(parent.context)
        tv.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        tv.includeFontPadding = true
        tv.isFocusable = false
        tv.breakStrategy = Layout.BREAK_STRATEGY_HIGH_QUALITY
        tv.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NORMAL
        return Holder(tv)
    }

    override fun onBindViewHolder(h: Holder, position: Int, payloads: MutableList<Any>) {
        val r = rd
        if (r != null && payloads.isNotEmpty() && payloads.all { it == PAYLOAD_MARKS }) {
            val p = r.paras[position]
            h.tv.decos = decosByPara[position].orEmpty()
            applyTransient(h.tv, p.start, p.end)
        } else onBindViewHolder(h, position)
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val r = rd ?: return
        val p = r.paras[position]
        val tv = h.tv
        tv.paraIndex = position
        tv.paraStart = p.start
        val s = SpannableString(r.text.substring(p.start, p.end))
        for (run in p.runs) {
            val a = run.start - p.start; val b = run.end - p.start
            if (b <= a) continue
            val st = when { run.bold && run.italic -> Typeface.BOLD_ITALIC; run.bold -> Typeface.BOLD; run.italic -> Typeface.ITALIC; else -> -1 }
            if (st >= 0) s.setSpan(StyleSpan(st), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (run.sizeRatio != 1f) s.setSpan(RelativeSizeSpan(run.sizeRatio.coerceIn(0.6f, 1.6f)), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // V15: Textfarbe aus der PDF (z. B. farbig hervorgehobene Begriffe)
            if (run.color != 0) s.setSpan(ForegroundColorSpan(style.accentText(run.color)), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // V43 (B): durchgestrichen wie in der PDF
            if (run.strike) s.setSpan(android.text.style.StrikethroughSpan(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (l in r.links) {
            if (l.end <= p.start || l.start >= p.end) continue
            val a = maxOf(l.start, p.start) - p.start; val b = minOf(l.end, p.end) - p.start
            s.setSpan(LinkSpan(l.url), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(ForegroundColorSpan(style.link), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // nackte Internetadressen im Text
        URL.findAll(s).forEach { m ->
            if (s.getSpans(m.range.first, m.range.last + 1, LinkSpan::class.java).isEmpty()) {
                s.setSpan(LinkSpan(m.value), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                s.setSpan(ForegroundColorSpan(style.link), m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        tv.setText(s, TextView.BufferType.SPANNABLE)
        val factor = when (p.kind) {
            ParaKind.HEADING -> p.sizeRatio.coerceIn(1.15f, 1.55f)
            ParaKind.SMALL -> 0.78f
            ParaKind.BODY -> 1f
        }
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.textSizeSp * factor * liveScale)
        tv.setLineSpacing(0f, if (p.kind == ParaKind.HEADING) 1.15f else style.lineSpacing)
        tv.setTypeface(if (style.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.NORMAL)
        tv.setTextColor(if (style.isDarkBox(p.bg)) Color.rgb(242, 242, 242) else style.text)
        tv.justificationMode = if (style.justify && p.kind == ParaKind.BODY) Layout.JUSTIFICATION_MODE_INTER_WORD else Layout.JUSTIFICATION_MODE_NONE
        // V15: Absätze in einem Kasten der PDF etwas einrücken, der Kasten wird von [Spacing] dahinter gezeichnet
        val inset = if (p.box >= 0 && (p.bg != 0 || p.border != 0)) (14 * tv.resources.displayMetrics.density).toInt() else 0
        tv.setPadding(style.marginPx + inset, 0, style.marginPx + inset, 0)
        tv.decos = decosByPara[position].orEmpty()
        applyTransient(tv, p.start, p.end)
    }

    /** Vorschau/Aufleuchten/Radierer für einen sichtbaren Absatz setzen. */
    fun applyTransient(tv: MarkTextView, start: Int, end: Int) {
        tv.hiddenId = hiddenId
        tv.glowId = glowId
        val ex = ArrayList<MarkTextView.Deco>()
        if (hits.isNotEmpty()) {
            var lo = 0; var hi = hits.size
            while (lo < hi) { val mid = (lo + hi) / 2; if (hits[mid].end <= start) lo = mid + 1 else hi = mid }
            var i = lo
            while (i < hits.size && hits[i].start < end) {
                local(hits[i], start, end)?.let { (a, b) -> ex.add(MarkTextView.Deco(a, b, MarkType.HIGHLIGHT, if (hits[i] == currentHit) Color.rgb(255, 140, 0) else Color.rgb(255, 200, 0), if (hits[i] == currentHit) 0.75f else 0.45f, null)) }
                i++
            }
        }
        speak?.let { sp -> local(sp, start, end)?.let { (a, b) -> ex.add(MarkTextView.Deco(a, b, MarkType.HIGHLIGHT, Color.rgb(120, 200, 255), 0.5f, null)) } }
        selection?.let { sp -> local(sp, start, end)?.let { (a, b) -> ex.add(MarkTextView.Deco(a, b, MarkType.HIGHLIGHT, Color.rgb(35, 140, 230), 0.32f, null)) } }
        tv.extra = ex
        tv.preview = preview?.let { (sp, type, color) ->
            local(sp, start, end)?.let { (a, b) -> MarkTextView.Deco(a, b, type, color, style.highlightAlpha(previewOpacity), null) }
        }
        tv.eraseHint = eraseHint?.let { sp -> local(sp, start, end)?.let { (a, b) -> MarkTextView.Deco(a, b, MarkType.HIGHLIGHT, Color.RED, 1f, null) } }
        tv.flash = flash?.let { (sp, color) -> local(sp, start, end)?.let { (a, b) -> MarkTextView.Deco(a, b, MarkType.HIGHLIGHT, darker(color), 1f, null) } }
        tv.updateHighlightSpans()
    }

    private fun local(sp: Span, start: Int, end: Int): Pair<Int, Int>? {
        val a = maxOf(sp.start, start) - start
        val b = minOf(sp.end, end) - start
        return if (b > a) a to b else null
    }

    private fun darker(c: Int): Int {
        val hsv = FloatArray(3); Color.colorToHSV(c, hsv); hsv[2] *= 0.7f; hsv[1] = minOf(1f, hsv[1] * 1.2f)
        return Color.HSVToColor(hsv)
    }

    /** Abstände zwischen den Absätzen (Überschriften mit mehr Luft). */
    inner class Spacing(private val density: Float) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(out: Rect, view: android.view.View, parent: RecyclerView, state: RecyclerView.State) {
            val pos = parent.getChildAdapterPosition(view)
            val r = rd ?: return
            if (pos < 0 || pos >= r.paras.size) return
            val unit = style.textSizeSp * liveScale * density
            val p = r.paras[pos]
            out.top = when {
                pos == 0 -> (unit * 1.0f).toInt()
                pos in articleStarts -> (unit * 2.2f).toInt()
                p.kind == ParaKind.HEADING -> (unit * 1.0f).toInt()
                else -> 0
            }
            out.bottom = (unit * if (pos == r.paras.size - 1) 6f else 0.7f).toInt()
            // V15: Luft im Kasten oben/unten
            if (boxed(r, pos) && !sameBox(r, pos - 1, pos)) out.top += boxPad.toInt()
            if (boxed(r, pos) && !sameBox(r, pos, pos + 1)) out.bottom += boxPad.toInt()
            // V42: Bilder vor dem Absatz (über dem Kastenabstand) bzw. nach dem letzten
            images?.let { im -> out.top += im.topExtra(pos, parent); out.bottom += im.bottomExtra(pos, parent) }
        }

        /** V42: Abstand zwischen Bildern und Absatz – Kastenabstand, falls der Absatz einen Kasten beginnt. */
        private fun padAbove(pos: Int): Float { val r = rd ?: return 0f; return if (boxed(r, pos) && !sameBox(r, pos - 1, pos)) boxPad else 0f }

        private val boxPad get() = 10f * density
        private fun boxed(r: ReflowDoc, i: Int) = i in r.paras.indices && r.paras[i].box >= 0 && (r.paras[i].bg != 0 || r.paras[i].border != 0)
        private fun sameBox(r: ReflowDoc, a: Int, b: Int) = a in r.paras.indices && b in r.paras.indices && boxed(r, a) && r.paras[a].box == r.paras[b].box

        private val boxFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.FILL }
        private val boxLine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }

        /** V15: Kästen der PDF (Hintergrund, Rand) hinter die Absätze zeichnen – aufeinanderfolgende Absätze eines Kastens als ein Kasten. */
        private fun drawBoxes(c: Canvas, parent: RecyclerView) {
            val r = rd ?: return
            val kids = (0 until parent.childCount).map { parent.getChildAt(it) }
                .mapNotNull { v -> parent.getChildAdapterPosition(v).takeIf { it >= 0 }?.let { it to v } }.sortedBy { it.first }
            var i = 0
            val rad = 8f * density
            while (i < kids.size) {
                val (pos, v) = kids[i]
                if (!boxed(r, pos)) { i++; continue }
                var j = i
                while (j + 1 < kids.size && kids[j + 1].first == kids[j].first + 1 && sameBox(r, kids[j].first, kids[j + 1].first)) j++
                val firstPos = pos; val lastPos = kids[j].first
                val top = if (sameBox(r, firstPos - 1, firstPos)) -rad * 2 else v.top + v.translationY - boxPad
                val lv = kids[j].second
                val bottom = if (sameBox(r, lastPos, lastPos + 1)) parent.height + rad * 2 else lv.bottom + lv.translationY + boxPad
                val left = style.marginPx.toFloat(); val right = (parent.width - style.marginPx).toFloat()
                val p = r.paras[pos]
                val rect = android.graphics.RectF(left, top, right, bottom)
                style.boxFill(p.bg).takeIf { it != 0 }?.let { boxFill.color = it; c.drawRoundRect(rect, rad, rad, boxFill) }
                style.boxStroke(p.border).takeIf { it != 0 }?.let {
                    boxLine.color = it; boxLine.strokeWidth = density
                    rect.inset(density / 2, density / 2); c.drawRoundRect(rect, rad, rad, boxLine)
                }
                i = j + 1
            }
        }

        private val paint = android.graphics.Paint().apply { strokeWidth = density }

        override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
            drawBoxes(c, parent)
            images?.draw(c, parent) { padAbove(it) }
            paint.color = style.divider
            val unit = style.textSizeSp * liveScale * density
            for (i in 0 until parent.childCount) {
                val v = parent.getChildAt(i)
                val pos = parent.getChildAdapterPosition(v)
                if (pos <= 0 || pos !in articleStarts) continue
                val y = v.top + v.translationY - unit * 1.1f
                c.drawLine(style.marginPx.toFloat(), y, (parent.width - style.marginPx).toFloat(), y, paint)
            }
        }
    }

    companion object {
        const val PAYLOAD_MARKS = "marks"
        val URL = Regex("""https?://[^\s“”"»«<>]+""")
    }
}
