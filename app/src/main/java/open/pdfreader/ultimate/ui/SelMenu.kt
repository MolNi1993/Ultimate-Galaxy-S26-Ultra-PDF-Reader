package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.PopupMenu
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.io.Prefs

/**
 * V23: Auswahlmenü für markierten Text (Seitenansicht und Lesemodus) – frei zusammenstellbar.
 * Standard (PDF 11a): Kopieren, Markieren, Unterstreichen · ⋮ · Durchstreichen, Websuche, Schwärzen, Übersetzen.
 * Zur Auswahl stehen alle Textbefehle und alle Werkzeuge der Werkzeugleiste.
 */
object SelMenu {
    data class Act(val id: String, val label: String, val icon: Ic? = null, val tool: Tool? = null)

    const val PAGE = "page"
    const val READ = "read"
    /** V45 (13b): erweitertes Menü („⋮“) der Seitenansicht bzw. des Lesemodus. */
    const val MORE_PAGE = "more_page"
    const val MORE_READ = "more_read"
    fun isMore(which: String) = which == MORE_PAGE || which == MORE_READ

    val TEXT = listOf(
        Act("copy", tr("Kopieren"), Ic.COPY),
        Act("highlight", tr("Markieren"), Ic.HIGHLIGHTER, Tool.HIGHLIGHT),
        Act("underline", tr("Unterstreichen"), Ic.UNDERLINE, Tool.UNDERLINE),
        Act("strike", tr("Durchstreichen"), Ic.STRIKE, Tool.STRIKEOUT),
        Act("web", tr("Websuche"), Ic.WEB),
        Act("redact", tr("Schwärzen"), Ic.REDACT, Tool.REDACT),
        Act("translate", tr("Übersetzen"), Ic.TRANSLATE),
        Act("squiggly", tr("Wellenlinie"), Ic.SQUIGGLE, Tool.SQUIGGLY),
        Act("insert", tr("Text einfügen"), Ic.INSERT),
        Act("replace", tr("Ersetzen"), Ic.PAGES_EDIT),
        Act("sentence", tr("Satz"), Ic.SENTENCE),
        Act("paragraph", tr("Absatz"), Ic.PARAGRAPH),
        Act("speak", tr("Vorlesen"), Ic.SPEAKER),
        Act("find", tr("Im Dokument suchen"), Ic.SEARCH),
        Act("share", tr("Teilen"), Ic.SHARE),
        // V46: KI-Assistent (Mistral)
        Act("ki_summary", tr("Zusammenfassen (KI)"), Ic.KI_SUMMARY),
        Act("ki_ask", tr("KI fragen"), Ic.KI_ASK),
    )
    private val textTools = setOf(Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY, Tool.REDACT, Tool.SELECT)
    /** Alle übrigen Werkzeuge der Werkzeugleiste. */
    // V49: Funktionsmarker stehen als Befehle schon in der Liste (Übersetzen, Teilen, …) – nicht noch einmal als Werkzeug
    private val ALL_TOOLS = Tool.entries.filter { it !in textTools && !it.isFunc && it != Tool.SCREEN_REC }.map { Act("tool:${it.name}", it.label, null, it) }
    /** V48: ohne die Werkzeuge ausgeschalteter Zusatzmodule. */
    val TOOLS: List<Act> get() = if (Modules.learn) ALL_TOOLS else ALL_TOOLS.filter { it.tool == null || Modules.visible(it.tool) }
    val ALL = TEXT + ALL_TOOLS

    val DEFAULT = listOf("copy", "highlight", "underline", "strike", "web", "redact", "translate")
    /**
     * V45 (13a): Standard des erweiterten Menüs („⋮“) – ohne Wellenlinie, Text einfügen, Ersetzen, Satz und Absatz.
     * Befehle, die schon oben im Auswahlmenü stehen, erscheinen hinter „⋮“ nicht noch einmal.
     */
    val MORE_DEFAULT = listOf("strike", "web", "redact", "translate", "speak", "find", "share", "ki_summary", "ki_ask")
    fun defaults(which: String) = if (isMore(which)) MORE_DEFAULT else DEFAULT

    fun byId(id: String) = ALL.firstOrNull { it.id == id }

    private fun raw(p: Prefs, which: String) = when (which) {
        PAGE -> p.selMenuPage; READ -> p.selMenuRead; MORE_PAGE -> p.selMorePage; else -> p.selMoreRead
    }

    fun load(ctx: Context, which: String): List<Act> {
        val raw = raw(Prefs(ctx), which)
        if (raw == "-") return emptyList()
        val ids = if (raw.isBlank()) defaults(which) else raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return ids.mapNotNull(::byId).distinctBy { it.id }
    }

    fun save(ctx: Context, which: String, acts: List<Act>) {
        val v = acts.joinToString(",") { it.id }.let { if (it == defaults(which).joinToString(",")) "" else if (it.isEmpty() && isMore(which)) "-" else it }
        Prefs(ctx).let { when (which) { PAGE -> it.selMenuPage = v; READ -> it.selMenuRead = v; MORE_PAGE -> it.selMorePage = v; else -> it.selMoreRead = v } }
    }

    /** Befehle hinter „⋮“ (V45: je Ansicht einstellbar), ohne die, die schon oben im Menü stehen. */
    fun more(ctx: Context, which: String, primary: List<Act>) =
        load(ctx, if (which == PAGE) MORE_PAGE else MORE_READ).filter { t -> primary.none { it.id == t.id } }

    fun drawable(ctx: Context, a: Act, tint: Int, sizeDp: Float): Drawable =
        a.icon?.let { LineIcon(ctx, it, tint, sizeDp) } ?: Sized(ToolGlyph(a.tool ?: Tool.PEN, tint, tint, ctx), (sizeDp * ctx.resources.displayMetrics.density).toInt())

    /** Zeichnet ein Symbol in fester Größe (für Werkzeugsymbole in vergrößerten Menüs). */
    class Sized(private val inner: Drawable, private val px: Int) : Drawable() {
        override fun getIntrinsicWidth() = px
        override fun getIntrinsicHeight() = px
        override fun draw(c: Canvas) { inner.bounds = bounds; inner.draw(c) }
        override fun setAlpha(alpha: Int) { inner.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { inner.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/**
 * V23: Auswahlmenü anpassen (Einstellungen) – wie „Werkzeugleiste bearbeiten“: oben die Knöpfe des Menüs (halten und
 * ziehen zum Umsortieren, herausziehen bzw. antippen zum Entfernen), darunter alle Befehle und Werkzeuge
 * (antippen fügt hinzu, halten und an die gewünschte Stelle ziehen).
 */
class SelMenuEditor(private val a: AppCompatActivity, private val which: String, private val done: () -> Unit = {}) {
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()
    val chosen = SelMenu.load(a, which).toMutableList()
    var dialog: AppCompatDialog? = null
        private set
    private val cols = 4
    private val tileH get() = dp(82f)
    lateinit var root: DragRoot
        private set
    lateinit var box: LinearLayout
        private set
    private lateinit var sections: LinearLayout

    private class Drag(val act: SelMenu.Act, val fromBox: Boolean, val ghost: View) {
        var hover: Int? = null
        var working: MutableList<SelMenu.Act> = ArrayList()
    }
    private var drag: Drag? = null

    @SuppressLint("ViewConstructor")
    inner class DragRoot(ctx: Context) : FrameLayout(ctx) {
        var lastX = 0f; var lastY = 0f
        private var childrenCancelled = false
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            lastX = ev.x; lastY = ev.y
            val dr = drag ?: run { childrenCancelled = false; return super.dispatchTouchEvent(ev) }
            if (!childrenCancelled) {
                childrenCancelled = true
                val c = MotionEvent.obtain(ev); c.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(c); c.recycle()
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> moveDrag(dr, ev.x, ev.y)
                MotionEvent.ACTION_UP -> { moveDrag(dr, ev.x, ev.y); endDrag(dr, false) }
                MotionEvent.ACTION_CANCEL -> endDrag(dr, true)
            }
            return true
        }
    }

    fun startDrag(act: SelMenu.Act, fromBox: Boolean) {
        if (drag != null) return
        val g = tile(act, ghost = true).apply { alpha = 0.92f; scaleX = 1.12f; scaleY = 1.12f; elevation = 12 * d }
        val w = (box.width - box.paddingLeft - box.paddingRight) / cols
        root.addView(g, FrameLayout.LayoutParams(w.coerceAtLeast(dp(60f)), tileH))
        val dr = Drag(act, fromBox, g)
        val idx = chosen.indexOfFirst { it.id == act.id }
        dr.working = chosen.toMutableList().apply { if (idx >= 0) removeAt(idx) }
        if (fromBox && idx >= 0) dr.hover = idx
        drag = dr
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        positionGhost(dr, root.lastX, root.lastY)
        renderBox()
    }

    private fun positionGhost(dr: Drag, x: Float, y: Float) {
        val lp = dr.ghost.layoutParams
        val gw = if (lp.width > 0) lp.width else dp(70f)
        dr.ghost.translationX = x - gw / 2f
        dr.ghost.translationY = y - tileH * 0.75f
    }

    fun boxRect(): RectF {
        val r = Rect(0, 0, box.width, box.height)
        root.offsetDescendantRectToMyCoords(box, r)
        return RectF(r)
    }

    fun indexAt(x: Float, y: Float, n: Int): Int {
        val r = boxRect()
        val cw = (r.width() - box.paddingLeft - box.paddingRight) / cols
        if (cw <= 0f) return n
        val col = ((x - r.left - box.paddingLeft) / cw).toInt().coerceIn(0, cols - 1)
        val row = ((y - r.top - box.paddingTop) / tileH).toInt().coerceAtLeast(0)
        return (row * cols + col).coerceIn(0, n)
    }

    private fun moveDrag(dr: Drag, x: Float, y: Float) {
        positionGhost(dr, x, y)
        val r = boxRect().apply { inset(-dp(12f).toFloat(), -dp(12f).toFloat()) }
        val nh = if (r.contains(x, y)) indexAt(x, y, dr.working.size) else null
        if (nh != dr.hover) { dr.hover = nh; renderBox() }
    }

    private fun endDrag(dr: Drag, cancelled: Boolean) {
        root.removeView(dr.ghost)
        drag = null
        if (!cancelled) {
            val res = dr.working.toMutableList()
            val h = dr.hover
            if (h != null) res.add(h.coerceIn(0, res.size), dr.act)
            else if (!dr.fromBox) { renderBox(); return }
            if (res.isNotEmpty() || SelMenu.isMore(which)) { chosen.clear(); chosen.addAll(res) }
        }
        renderBox(); renderSections()
    }

    private val iconColor = 0xFFCFCED3.toInt()

    private fun tile(act: SelMenu.Act, ghost: Boolean = false, placeholder: Boolean = false) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(2f), dp(12f), dp(2f), dp(6f))
        background = if (ghost) android.graphics.drawable.GradientDrawable().apply { setColor(0xFF4A494F.toInt()); cornerRadius = 8 * d } else Xo.ripple(a, radiusDp = 6f)
        addView(View(a).apply { background = SelMenu.drawable(a, act, iconColor, 28f) }, LinearLayout.LayoutParams(dp(28f), dp(28f)))
        addView(TextView(a).apply {
            text = act.label; textSize = 13f; setTextColor(iconColor); gravity = Gravity.CENTER
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(2f), dp(10f), dp(2f), 0)
            paint.isFakeBoldText = true
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (placeholder) alpha = 0.3f
        contentDescription = act.label
    }

    private fun grid(into: LinearLayout, acts: List<SelMenu.Act>, make: (Int, SelMenu.Act) -> View) {
        for ((ci, chunk) in acts.chunked(cols).withIndex()) into.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            chunk.forEachIndexed { k, t -> addView(make(ci * cols + k, t), LinearLayout.LayoutParams(0, tileH, 1f)) }
            repeat(cols - chunk.size) { addView(View(a), LinearLayout.LayoutParams(0, tileH, 1f)) }
        })
    }

    fun renderBox() {
        box.removeAllViews()
        val dr = drag
        val list = if (dr == null) chosen else dr.working.toMutableList().also { l -> dr.hover?.let { h -> l.add(h.coerceIn(0, l.size), dr.act) } }
        grid(box, list) { i, t ->
            val ph = dr != null && t.id == dr.act.id && dr.hover != null && i == dr.hover
            tile(t, placeholder = ph).apply {
                tag = "box"
                setOnLongClickListener { startDrag(t, true); true }
                setOnClickListener { if (chosen.size > 1 || SelMenu.isMore(which)) { chosen.removeAll { it.id == t.id }; renderBox(); renderSections() } }
            }
        }
    }

    private fun renderSections() {
        sections.removeAllViews()
        for ((name, acts) in listOf(tr("Textbefehle") to SelMenu.TEXT, tr("Werkzeuge der Werkzeugleiste") to SelMenu.TOOLS)) {
            val free = acts.filter { x -> chosen.none { it.id == x.id } }
            if (free.isEmpty()) continue
            sections.addView(Xo.text(a, name, 17f).apply { paint.isFakeBoldText = true; setPadding(dp(12f), dp(20f), 0, dp(2f)) })
            val g = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; tag = "section:$name" }
            grid(g, free) { _, t -> tile(t).apply {
                tag = "section"
                setOnLongClickListener { startDrag(t, false); true }
                setOnClickListener { chosen.add(t); renderBox(); renderSections() }
            } }
            sections.addView(g)
        }
    }

    fun show(): SelMenuEditor {
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        dialog = dlg
        root = DragRoot(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        val top = Xo.TopBar(a)
        top.title.text = when (which) {
            SelMenu.PAGE -> tr("Auswahlmenü Seitenansicht"); SelMenu.READ -> tr("Auswahlmenü Lesemodus")
            SelMenu.MORE_PAGE -> tr("Erweitertes Menü Seitenansicht"); else -> tr("Erweitertes Menü Lesemodus")
        }
        top.nav.contentDescription = tr("Zurück")
        top.nav.setOnClickListener { save(); dlg.dismiss() }
        top.action(Ic.MORE, tr("Mehr")) { v ->
            val pm = PopupMenu(a, v)
            pm.menu.add(0, 1, 0, tr("Auf Standard zurücksetzen")); pm.menu.add(0, 2, 1, tr("Änderungen verwerfen"))
            pm.setOnMenuItemClickListener { mi ->
                if (mi.itemId == 1) { chosen.clear(); chosen.addAll(SelMenu.defaults(which).mapNotNull(SelMenu::byId)); renderBox(); renderSections() }
                else dlg.dismiss()
                true
            }
            pm.show()
        }
        col.addView(top)
        val area = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ToolbarEditor.AREA); setPadding(dp(12f), dp(12f), dp(12f), 0) }
        box = object : LinearLayout(a) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF8A898F.toInt(); strokeWidth = 1.4f * d
                pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) }
            init { setWillNotDraw(false) }
            override fun onDraw(c: Canvas) { super.onDraw(c); val h = p.strokeWidth; c.drawRoundRect(RectF(h, h, width - h, height - h), 6 * d, 6 * d, p) }
        }.apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4f), dp(4f), dp(4f), dp(4f)); contentDescription = tr("Knöpfe des Menüs") }
        area.addView(box)
        area.addView(Xo.text(a, if (SelMenu.isMore(which))
                tr("Diese Befehle erscheinen nach Tippen auf „⋮“ im Auswahlmenü (Befehle, die schon oben im Auswahlmenü stehen, nicht noch einmal). Halten und ziehen: Reihenfolge ändern, hinzufügen oder herausziehen zum Entfernen.")
            else tr("Halten und ziehen: Reihenfolge ändern, hinzufügen oder herausziehen zum Entfernen. Die ersten drei stehen oben neben „⋮“."),
            15f, Xo.TEXT, lines = 4).apply { gravity = Gravity.CENTER; setPadding(dp(8f), dp(12f), dp(8f), dp(14f)) })
        col.addView(area)
        sections = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8f), 0, dp(8f), dp(24f)) }
        col.addView(ScrollView(a).apply { addView(sections) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        renderBox(); renderSections()
        dlg.setContentView(root)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dlg.setOnCancelListener { save() }
        dlg.show()
        last = this
        return this
    }

    fun save() { SelMenu.save(a, which, chosen); done() }

    companion object { var last: SelMenuEditor? = null }
}
