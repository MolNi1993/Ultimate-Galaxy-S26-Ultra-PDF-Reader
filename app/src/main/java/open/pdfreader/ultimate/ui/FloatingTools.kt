package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.preference.PreferenceManager
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.io.DebugLog
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot

/**
 * V49 (Punkt 6): Werkzeuge frei auf dem Bildschirm platzieren.
 * - Ein Werkzeug der Werkzeugleiste schnell dreimal antippen löst es heraus: Es schwebt über dem Dokument (feste Stelle
 *   auf dem Bildschirm, scrollt nicht mit der PDF) und fehlt so lange in der Werkzeugleiste.
 * - Direkt nach dem Herauslösen und nach einem Doppeltipp ist es im Bearbeitungsmodus (gestrichelter Rahmen): ziehen
 *   verschiebt, der Griff ◢ ändert die Größe, ✕ legt es zurück in die Werkzeugleiste, ⛓ löst es aus einer Gruppe.
 *   Antippen außerhalb beendet den Bearbeitungsmodus; danach ist die Lage gesperrt.
 * - Sonst wirkt es wie in der Leiste: antippen wählt bzw. führt aus, lange drücken öffnet den Stil.
 * - Kommt ein schwebendes Werkzeug beim Verschieben nah an ein anderes, kleben beide aneinander (Gruppe) und werden
 *   später gemeinsam verschoben; Auswahl und Funktion bleiben getrennt.
 */
class FloatingTools(private val a: ReaderActivity) {
    data class Item(val tool: Tool, var x: Float, var y: Float, var sizeDp: Float, var group: String)

    companion object {
        private const val KEY = "floating_tools"
        const val MIN_DP = 32f; const val MAX_DP = 112f; const val DEFAULT_DP = 48f
        private const val SNAP_DP = 14f
        /** Dreifach-Tipp: höchstens so viele ms zwischen zwei Tipps. */
        private const val TAP_GAP = 380L
    }

    private val d = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()
    private val handler = Handler(Looper.getMainLooper())
    val items = ArrayList<Item>()
    private var layer: FrameLayout? = null
    private val views = HashMap<Tool, FrameLayout>()
    /** Werkzeug im Bearbeitungsmodus (verschieben, Größe, entfernen). */
    var editing: Tool? = null
        private set

    init { load() }

    fun has(t: Tool) = items.any { it.tool == t }

    // ------------------------------------------------------------------ Dreifach-Tipp in der Werkzeugleiste

    private val taps = HashMap<Tool, ArrayList<Long>>()
    private var pendingAction: Runnable? = null

    /** Tipp auf ein Werkzeug der Leiste zählen; true = dritter schneller Tipp (herauslösen statt normal wirken). */
    fun countTap(t: Tool): Boolean {
        val now = SystemClock.uptimeMillis()
        val l = taps.getOrPut(t) { ArrayList() }
        if (l.isNotEmpty() && now - l.last() > TAP_GAP) l.clear()
        taps.keys.filter { it != t }.forEach { taps.remove(it) }
        l.add(now)
        if (l.size >= 3) { l.clear(); pendingAction?.let { handler.removeCallbacks(it) }; pendingAction = null; return true }
        return false
    }

    /** Werkzeuge mit Dialog (z. B. Konvertieren) wirken verzögert, damit ein Dreifach-Tipp nicht im Dialog landet. */
    fun delayedAction(run: () -> Unit) {
        pendingAction?.let { handler.removeCallbacks(it) }
        val r = Runnable { pendingAction = null; run() }
        pendingAction = r
        handler.postDelayed(r, TAP_GAP)
    }

    /** Werkzeug aus der Leiste lösen und frei platzieren (im Bearbeitungsmodus, damit es gleich verschoben werden kann). */
    fun detach(t: Tool) {
        if (has(t)) { startEdit(t); return }
        val area = a.findViewById<FrameLayout>(R.id.documentArea) ?: return
        val w = area.width.coerceAtLeast(1); val h = area.height.coerceAtLeast(1)
        // freie Stelle oben in der Mitte, sonst etwas versetzt
        var x = 0.5f - DEFAULT_DP * d / 2f / w; var y = 0.12f
        var guard = 0
        while (items.any { abs(it.x - x) * w < dp(DEFAULT_DP) && abs(it.y - y) * h < dp(DEFAULT_DP) } && guard++ < 12) { y += DEFAULT_DP * 1.2f * d / h; if (y > 0.8f) { y = 0.12f; x += DEFAULT_DP * 1.3f * d / w } }
        items.add(Item(t, x.coerceIn(0f, 0.95f), y.coerceIn(0f, 0.9f), DEFAULT_DP, ""))
        save()
        DebugLog.i("Werkzeug frei platziert: ${t.name}")
        if (a.activeTool == t) a.selectHand()
        a.buildToolRow()
        refresh()
        startEdit(t)
        a.readerNotice(area, tr("{1}: an die gewünschte Stelle ziehen, außerhalb antippen zum Festlegen. Doppelt antippen: wieder bearbeiten.", t.label), 4500)
    }

    /** Zurück in die Werkzeugleiste. */
    fun remove(t: Tool) {
        items.removeAll { it.tool == t }
        if (editing == t) editing = null
        save(); refresh(); a.buildToolRow()
        DebugLog.i("Werkzeug zurück in der Leiste: ${t.name}")
    }

    private fun startEdit(t: Tool) { editing = t; refresh() }
    fun endEdit() { if (editing != null) { editing = null; save(); refresh() } }

    /** Berührung irgendwo: außerhalb des bearbeiteten Werkzeugs beendet den Bearbeitungsmodus. */
    fun onAnyDown(ev: MotionEvent) {
        val t = editing ?: return
        val v = views[t] ?: return
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        val m = dp(14f)
        if (ev.rawX < loc[0] - m || ev.rawX > loc[0] + v.width + m || ev.rawY < loc[1] - m || ev.rawY > loc[1] + v.height + m) endEdit()
    }

    // ------------------------------------------------------------------ Speichern

    private fun load() {
        items.clear()
        try {
            val arr = JSONArray(PreferenceManager.getDefaultSharedPreferences(a).getString(KEY, "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val t = try { Tool.valueOf(o.getString("tool")) } catch (_: Exception) { continue }
                items.add(Item(t, o.optDouble("x", 0.4).toFloat(), o.optDouble("y", 0.1).toFloat(), o.optDouble("size", DEFAULT_DP.toDouble()).toFloat().coerceIn(MIN_DP, MAX_DP), o.optString("group")))
            }
        } catch (_: Exception) {}
    }

    private fun save() {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("tool", it.tool.name).put("x", it.x.toDouble()).put("y", it.y.toDouble()).put("size", it.sizeDp.toDouble()).put("group", it.group)) }
        PreferenceManager.getDefaultSharedPreferences(a).edit().putString(KEY, arr.toString()).apply()
    }

    // ------------------------------------------------------------------ Anzeige

    private fun ensureLayer(): FrameLayout? {
        val area = a.findViewById<FrameLayout>(R.id.documentArea) ?: return null
        layer?.takeIf { it.parent === area }?.let { it.bringToFront(); return it }
        val l = FrameLayout(a).apply { clipChildren = false; isClickable = false; isFocusable = false; elevation = 6 * d }
        area.addView(l, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        l.addOnLayoutChangeListener { _, l0, t0, r0, b0, ol, ot, or0, ob -> if (r0 - l0 != or0 - ol || b0 - t0 != ob - ot) l.post { place() } }
        layer = l
        return l
    }

    /** Ansicht an die Liste anpassen (Symbole, aktives Werkzeug, Bearbeitungsmodus). */
    fun refresh() {
        val l = ensureLayer() ?: return
        Modules.visible(items.map { it.tool }).let { vis -> for (t in views.keys.toList()) if (items.none { it.tool == t } || t !in vis) { l.removeView(views[t]); views.remove(t) } }
        for (it in items) {
            if (!Modules.visible(it.tool)) continue
            val v = views.getOrPut(it.tool) { makeView(it.tool).also { nv -> l.addView(nv) } }
            decorate(v, it)
        }
        l.bringToFront()
        place()
    }

    private fun place() {
        val l = layer ?: return
        val w = l.width; val h = l.height
        if (w <= 0 || h <= 0) { l.post { if (l.width > 0) place() }; return }
        for (it in items) {
            val v = views[it.tool] ?: continue
            val px = dp(it.sizeDp)
            val lp = (v.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(px, px)
            lp.width = px; lp.height = px; lp.gravity = Gravity.TOP or Gravity.START
            lp.leftMargin = (it.x * w).toInt().coerceIn(0, maxOf(0, w - px)); lp.topMargin = (it.y * h).toInt().coerceIn(0, maxOf(0, h - px))
            v.layoutParams = lp
        }
    }

    private class Frame(ctx: android.content.Context) : View(ctx) {
        var on = false
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Xo.ACCENT; strokeWidth = 2f * ctx.resources.displayMetrics.density
            pathEffect = DashPathEffect(floatArrayOf(6f * ctx.resources.displayMetrics.density, 4f * ctx.resources.displayMetrics.density), 0f) }
        override fun onDraw(c: Canvas) { if (on) c.drawRoundRect(RectF(p.strokeWidth, p.strokeWidth, width - p.strokeWidth, height - p.strokeWidth), 10f, 10f, p) }
    }

    private fun badge(text: String, desc: String): TextView = TextView(a).apply {
        this.text = text; textSize = 11f; gravity = Gravity.CENTER; setTextColor(Xo.BG); contentDescription = desc; tooltipText = desc
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Xo.ACCENT) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeView(t: Tool): FrameLayout {
        val box = FrameLayout(a).apply { clipChildren = false; clipToPadding = false; contentDescription = t.label; tooltipText = t.label; tag = t }
        val icon = ImageView(a).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.FIT_CENTER }
        box.addView(icon, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        box.addView(Frame(a).apply { id = android.R.id.background }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val close = badge("✕", tr("Zurück in die Werkzeugleiste")).apply { id = android.R.id.closeButton; setOnClickListener { remove(t) } }
        box.addView(close, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.TOP or Gravity.END))
        val unlink = badge("⛓", tr("Aus der Gruppe lösen")).apply { id = android.R.id.button2; setOnClickListener { items.firstOrNull { it.tool == t }?.group = ""; save(); refresh() } }
        box.addView(unlink, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.TOP or Gravity.START))
        val grip = badge("◢", tr("Größe ändern")).apply { id = android.R.id.button1 }
        box.addView(grip, FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.BOTTOM or Gravity.END))
        // Größe am Griff ändern
        var startSize = 0f; var sx = 0f; var sy = 0f
        grip.setOnTouchListener { _, ev ->
            val it = items.firstOrNull { it.tool == t } ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { startSize = it.sizeDp; sx = ev.rawX; sy = ev.rawY; box.parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> { it.sizeDp = (startSize + maxOf(ev.rawX - sx, ev.rawY - sy) / d).coerceIn(MIN_DP, MAX_DP); place() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> save()
            }
            true
        }
        // Körper: im Bearbeitungsmodus ziehen, sonst antippen / lange drücken / doppelt antippen
        var downX = 0f; var downY = 0f; var moved = false; var lastTap = 0L; var longDone = false
        val longPress = Runnable { if (editing != t) { longDone = true; box.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); if (a.dialogs.hasToolStyle(t)) a.dialogs.styleSheet(t) } }
        val starts = HashMap<Item, Pair<Float, Float>>()
        box.setOnTouchListener { _, ev ->
            val l = layer ?: return@setOnTouchListener false
            val me = items.firstOrNull { it.tool == t } ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY; moved = false; longDone = false
                    starts.clear(); group(me).forEach { g -> starts[g] = g.x to g.y }
                    box.parent?.requestDisallowInterceptTouchEvent(true)
                    if (editing != t) handler.postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(ev.rawX - downX, ev.rawY - downY) > 8 * d) { moved = true; handler.removeCallbacks(longPress) }
                    if (editing == t && moved) {
                        val dx = (ev.rawX - downX) / l.width; val dy = (ev.rawY - downY) / l.height
                        for ((g, st) in starts) { g.x = st.first + dx; g.y = st.second + dy }
                        place()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    if (editing == t) {
                        if (moved) { clamp(me); snap(me); save(); refresh() }
                        else { val now = SystemClock.uptimeMillis(); if (now - lastTap < 350) endEdit(); lastTap = now }
                    } else if (!moved && !longDone) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastTap < 350) { lastTap = 0; startEdit(t) }
                        else { lastTap = now; activate(t) }
                    }
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
        return box
    }

    private fun activate(t: Tool) {
        if (t.isAction) a.runAction(t) else if (a.activeTool == t) a.selectHand() else a.selectTool(t, announce = true)
    }

    private fun group(me: Item): List<Item> = if (me.group.isEmpty()) listOf(me) else items.filter { it.group == me.group }

    private fun clamp(me: Item) {
        val l = layer ?: return
        for (g in group(me)) {
            val px = dp(g.sizeDp).toFloat()
            g.x = g.x.coerceIn(0f, maxOf(0f, 1f - px / l.width)); g.y = g.y.coerceIn(0f, maxOf(0f, 1f - px / l.height))
        }
    }

    /** Nah an ein anderes schwebendes Werkzeug gezogen: daneben einrasten und zur Gruppe zusammenfügen. */
    private fun snap(me: Item) {
        val l = layer ?: return
        val w = l.width.toFloat(); val h = l.height.toFloat()
        val mine = group(me).toSet()
        val gap = dp(SNAP_DP).toFloat()
        fun rect(i: Item) = RectF(i.x * w, i.y * h, i.x * w + dp(i.sizeDp), i.y * h + dp(i.sizeDp))
        var best: Triple<Item, Float, Float>? = null
        var bestDist = Float.MAX_VALUE
        for (o in items) {
            if (o in mine) continue
            val ro = rect(o)
            for (m in mine) {
                val rm = rect(m)
                val vOverlap = rm.bottom > ro.top - gap && rm.top < ro.bottom + gap
                val hOverlap = rm.right > ro.left - gap && rm.left < ro.right + gap
                // rechts/links daneben bzw. darunter/darüber
                val cands = ArrayList<Pair<Float, Float>>()
                if (vOverlap && abs(rm.left - ro.right) < gap) cands.add(ro.right - rm.left to ro.top - rm.top)
                if (vOverlap && abs(rm.right - ro.left) < gap) cands.add(ro.left - rm.right to ro.top - rm.top)
                if (hOverlap && abs(rm.top - ro.bottom) < gap) cands.add(ro.left - rm.left to ro.bottom - rm.top)
                if (hOverlap && abs(rm.bottom - ro.top) < gap) cands.add(ro.left - rm.left to ro.top - rm.bottom)
                for ((dx, dy) in cands) { val dist = abs(dx) + abs(dy); if (dist < bestDist) { bestDist = dist; best = Triple(o, dx, dy) } }
            }
        }
        val (other, dx, dy) = best ?: return
        for (m in mine) { m.x += dx / w; m.y += dy / h }
        val id = other.group.ifEmpty { me.group }.ifEmpty { "g" + System.currentTimeMillis().toString(36) }
        for (i in items) if (i === other || i in mine || (other.group.isNotEmpty() && i.group == other.group)) i.group = id
        DebugLog.i("Schwebende Werkzeuge zusammengeklebt: ${items.filter { it.group == id }.joinToString { it.tool.name }}")
    }

    private fun decorate(v: FrameLayout, it: Item) {
        val t = it.tool
        val active = a.activeTool == t
        val tint = Xo.TEXT
        v.findViewById<ImageView>(android.R.id.icon).apply {
            setImageDrawable(ToolGlyph(t, a.styles.get(t).color, tint, a))
            val pad = (dp(it.sizeDp) * 0.18f).toInt(); setPadding(pad, pad, pad, pad)
        }
        v.background = GradientDrawable().apply {
            cornerRadius = 12 * d; setColor(if (active) Xo.SEL else (ActionPopup.QUICK_BG and 0x00FFFFFF) or (0xE6 shl 24))
            setStroke(dp(1f), if (active) Xo.ACCENT else 0x33FFFFFF)
        }
        v.elevation = 6 * d
        val edit = editing == t
        (v.findViewById<View>(android.R.id.background) as Frame).apply { on = edit; invalidate() }
        v.findViewById<View>(android.R.id.closeButton).visibility = if (edit) View.VISIBLE else View.GONE
        v.findViewById<View>(android.R.id.button1).visibility = if (edit) View.VISIBLE else View.GONE
        v.findViewById<View>(android.R.id.button2).visibility = if (edit && it.group.isNotEmpty()) View.VISIBLE else View.GONE
    }

    /** Für Tests: Lage eines Werkzeugs (Anteile der Dokumentfläche). */
    fun moveTo(t: Tool, x: Float, y: Float) { items.firstOrNull { it.tool == t }?.let { it.x = x; it.y = y; snap(it); save(); refresh() } }
    fun viewOf(t: Tool): View? = views[t]
}
