package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.R

/**
 * V18: Werkzeugleisten bearbeiten wie Xodo.
 * - Eingebaute Leisten („Bearbeiten Annotieren“ …): nur die Werkzeuge dieses Leistenbereichs, frei sortierbar durch
 *   Halten und Ziehen („Halten und ziehen Sie das Werkzeug, um die Reihenfolge zu ändern“).
 * - Favoriten und eigene Leisten („Favoriten bearbeiten“): oben die gewählten Werkzeuge, darunter alle Werkzeuge nach
 *   Leistenbereichen (Annotieren, Zeichnen, Ausfüllen und Unterschreiben …). Werkzeug halten und an die gewünschte Stelle
 *   in den Kasten ziehen („Halten und ziehen Sie das Werkzeug hierher“); im Kasten frei umsortieren; aus dem Kasten
 *   herausziehen entfernt es. Antippen fügt am Ende hinzu bzw. entfernt (Abkürzung).
 */
class ToolbarEditor(private val a: androidx.appcompat.app.AppCompatActivity, private val bar: Toolbar, private val done: () -> Unit) {
    private val prefs = open.pdfreader.ultimate.io.Prefs(a)
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()

    /** Favoriten und eigene Leisten nehmen Werkzeuge aus allen Bereichen auf; eingebaute Leisten werden nur sortiert. */
    val free = bar.name == Toolbars.FAVORITES || !bar.builtin
    val chosen = bar.tools.toMutableList()
    var dialog: AppCompatDialog? = null
        private set

    private val cols get() = if (a.resources.configuration.screenWidthDp > 600) 8 else 5
    private val tileH get() = dp(82f)

    lateinit var root: DragRoot
        private set
    lateinit var box: LinearLayout
        private set
    private lateinit var sections: LinearLayout

    // ------------------------------------------------------------------ Ziehen

    private class Drag(val tool: Tool, val fromBox: Boolean, val ghost: View) {
        var hover: Int? = null
        var original: List<Tool> = emptyList()
        var working: MutableList<Tool> = ArrayList()
    }
    private var drag: Drag? = null

    /** Wurzel, die während des Ziehens alle Berührungen übernimmt. */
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

    private fun startDrag(tool: Tool, fromBox: Boolean) {
        if (drag != null) return
        val g = tile(tool, ghost = true).apply { alpha = 0.92f; scaleX = 1.12f; scaleY = 1.12f; elevation = 12 * d }
        val w = (box.width - box.paddingLeft - box.paddingRight) / cols
        root.addView(g, FrameLayout.LayoutParams(w.coerceAtLeast(dp(60f)), ViewGroup.LayoutParams.WRAP_CONTENT))
        val dr = Drag(tool, fromBox, g)
        dr.original = chosen.toList()
        val idx = chosen.indexOf(tool)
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

    /** Kasten der gewählten Werkzeuge in Wurzel-Koordinaten. */
    fun boxRect(): RectF {
        val r = Rect(0, 0, box.width, box.height)
        root.offsetDescendantRectToMyCoords(box, r)
        return RectF(r)
    }

    /** Einfügestelle für einen Punkt im Kasten (Zelle unter dem Finger). V37: Zeilen sind je nach Bezeichnung verschieden hoch. */
    fun indexAt(x: Float, y: Float, n: Int): Int {
        val r = boxRect()
        val cw = (r.width() - box.paddingLeft - box.paddingRight) / cols
        if (cw <= 0f) return n
        val col = ((x - r.left - box.paddingLeft) / cw).toInt().coerceIn(0, cols - 1)
        val ly = y - r.top
        var row = 0
        while (row < box.childCount && ly >= box.getChildAt(row).bottom) row++
        return (row * cols + col).coerceIn(0, n)
    }

    private fun moveDrag(dr: Drag, x: Float, y: Float) {
        positionGhost(dr, x, y)
        val r = boxRect().apply { inset(-dp(12f).toFloat(), -dp(12f).toFloat()) }
        val nh = if (r.contains(x, y)) indexAt(x, y, dr.working.size) else if (free) null else dr.hover
        if (nh != dr.hover) { dr.hover = nh; renderBox() }
    }

    private fun endDrag(dr: Drag, cancelled: Boolean) {
        root.removeView(dr.ghost)
        drag = null
        if (!cancelled) {
            val h = dr.hover
            val res = dr.working.toMutableList()
            when {
                h != null -> res.add(h.coerceIn(0, res.size), dr.tool)
                // eingebaute Leiste: nichts entfernen; aus einem Bereich außerhalb losgelassen: unverändert
                !free || !dr.fromBox -> { res.clear(); res.addAll(dr.original) }
            }
            chosen.clear(); chosen.addAll(res)
        }
        renderBox(); renderSections()
    }

    // ------------------------------------------------------------------ Aufbau

    private val iconColor = 0xFFCFCED3.toInt()

    private fun tile(tool: Tool, ghost: Boolean = false, placeholder: Boolean = false) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(2f), dp(12f), dp(2f), dp(8f))
        minimumHeight = tileH
        if (ghost) background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFF4A494F.toInt()); cornerRadius = 8 * d }
        else background = Xo.ripple(a, radiusDp = 6f)
        addView(View(a).apply { background = ToolGlyph(tool, iconColor, iconColor, a) }, LinearLayout.LayoutParams(dp(28f), dp(28f)))
        // V37: Bezeichnung vollständig, mehrzeilig unter dem Symbol (statt „Intellig…“) – lange Wörter mit Trennstellen
        addView(TextView(a).apply {
            text = wrapLabel(tool.label); textSize = 12.5f; setTextColor(iconColor); gravity = Gravity.CENTER_HORIZONTAL
            setLineSpacing(0f, 0.95f); setPadding(dp(1f), dp(8f), dp(1f), 0)
            breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
            hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_FULL
            textLocale = java.util.Locale(open.pdfreader.ultimate.i18n.I18n.lang)
            paint.isFakeBoldText = true
            tag = "label"
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (placeholder) alpha = 0.3f
        contentDescription = tool.label
    }

    /** Zeilen mit je [cols] Kacheln; V37: jede Zeile so hoch wie ihre längste Bezeichnung (mindestens [tileH]). */
    private fun grid(into: LinearLayout, tools: List<Tool>, make: (Int, Tool) -> View) {
        for ((ci, chunk) in tools.chunked(cols).withIndex()) into.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false
            chunk.forEachIndexed { k, t -> addView(make(ci * cols + k, t), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)) }
            // Platzhalter ebenfalls MATCH_PARENT: sonst bestimmt ihre feste Höhe die Zeile und lange Namen würden abgeschnitten
            repeat(cols - chunk.size) { addView(android.widget.Space(a).apply { minimumHeight = tileH }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun renderBox() {
        box.removeAllViews()
        val dr = drag
        val list: List<Tool> = if (dr == null) chosen else dr.working.toMutableList().also { l -> dr.hover?.let { h -> l.add(h.coerceIn(0, l.size), dr.tool) } }
        grid(box, list) { i, t ->
            val ph = dr != null && t == dr.tool && dr.hover != null && i == dr.hover
            tile(t, placeholder = ph).apply {
                tag = "box"
                setOnLongClickListener { startDrag(t, true); true }
                if (free) setOnClickListener { chosen.remove(t); renderBox(); renderSections() }
            }
        }
        if (list.isEmpty()) box.addView(View(a), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tileH))
    }

    /** Leistenbereiche mit ihren Werkzeugen (aktuelle Reihenfolge der Leisten). */
    fun sectionList(): List<Pair<String, List<Tool>>> = Toolbars.all(a)
        .filter { it.builtin && it.name != Toolbars.FAVORITES && it.name != "Alle" && it.tools.isNotEmpty() }
        .map { it.name to it.tools }

    private fun renderSections() {
        if (!free) return
        sections.removeAllViews()
        for ((name, tools) in sectionList()) {
            sections.addView(Xo.text(a, tr(name), 17f).apply { paint.isFakeBoldText = true; setPadding(dp(12f), dp(20f), 0, dp(2f)) })
            val g = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; tag = "section:$name" }
            grid(g, tools) { _, t -> tile(t).apply {
                tag = "section"
                setOnLongClickListener { startDrag(t, false); true }
                setOnClickListener { if (t !in chosen) { chosen.add(t); renderBox() } }
            } }
            sections.addView(g)
        }
    }

    fun show() {
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        dialog = dlg
        root = DragRoot(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        val top = Xo.TopBar(a)
        top.title.text = when { bar.name == Toolbars.FAVORITES -> tr("Favoriten bearbeiten"); bar.builtin -> tr("Bearbeiten {1}", tr(bar.name)); else -> tr("{1} bearbeiten", bar.name) }
        top.nav.contentDescription = tr("Zurück")
        top.nav.setOnClickListener { save(); dlg.dismiss() }
        top.action(Ic.MORE, tr("Mehr")) { v -> menu(v) }
        col.addView(top)
        val area = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(AREA); setPadding(dp(12f), dp(12f), dp(12f), 0) }
        box = object : LinearLayout(a) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF8A898F.toInt(); strokeWidth = 1.4f * d
                pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) }
            init { setWillNotDraw(false) }
            override fun onDraw(c: Canvas) { super.onDraw(c); val h = p.strokeWidth; c.drawRoundRect(RectF(h, h, width - h, height - h), 6 * d, 6 * d, p) }
        }.apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4f), dp(4f), dp(4f), dp(4f)); contentDescription = tr("Werkzeuge der Leiste") }
        area.addView(box)
        area.addView(Xo.text(a, if (free) tr("Halten und ziehen Sie das Werkzeug hierher") else tr("Halten und ziehen Sie das Werkzeug, um die Reihenfolge zu ändern"),
            16f, Xo.TEXT, lines = 2).apply { gravity = Gravity.CENTER; paint.isFakeBoldText = true; setPadding(dp(8f), dp(14f), dp(8f), dp(16f)) })
        col.addView(area)
        sections = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8f), 0, dp(8f), dp(24f)) }
        if (free) col.addView(ScrollView(a).apply { addView(sections) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        else col.addView(View(a), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        renderBox(); renderSections()
        dlg.setContentView(root)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dlg.setOnCancelListener { save() }
        dlg.show()
    }

    fun save() {
        Toolbars.update(a, bar.name, bar.copy(tools = chosen.toList()))
        done()
    }

    private fun menu(v: View) {
        val pm = PopupMenu(a, v)
        if (bar.builtin && bar.name != Toolbars.FAVORITES) pm.menu.add(0, 1, 0, tr("Auf Standard zurücksetzen"))
        if (!bar.builtin) { pm.menu.add(0, 2, 1, tr("Umbenennen …")); pm.menu.add(0, 4, 3, tr("Leiste löschen")) }
        pm.menu.add(0, 3, 2, tr("Änderungen verwerfen"))
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> { Toolbars.saveCustom(a, Toolbars.custom(a).filter { it.name != bar.name }); done(); dialog?.dismiss() }
                2 -> {
                    val et = android.widget.EditText(a).apply { setText(bar.name); selectAll() }
                    MaterialAlertDialogBuilder(a).setTitle(tr("Umbenennen")).setView(FrameLayout(a).apply { setPadding(dp(20f), 0, dp(20f), 0); addView(et) })
                        .setPositiveButton("OK") { _, _ ->
                            val n = et.text.toString().trim()
                            if (n.isNotEmpty() && Toolbars.all(a).none { it.name == n }) {
                                Toolbars.update(a, bar.name, bar.copy(name = n, tools = chosen.toList()))
                                if (prefs.toolbarName == bar.name) prefs.toolbarName = n
                                done(); dialog?.dismiss()
                            }
                        }.setNegativeButton(tr("Abbrechen"), null).show()
                }
                3 -> dialog?.dismiss()
                4 -> { Toolbars.delete(a, bar.name); if (prefs.toolbarName == bar.name) prefs.toolbarName = "Alle"; done(); dialog?.dismiss() }
            }
            true
        }
        pm.show()
    }

    companion object {
        /** V37: Trennstellen (weiches Trennzeichen) für lange Wörter der Werkzeugnamen – schmale Kacheln brechen sauber um. */
        private val HY get() = mapOf(
            tr("Intelligenter") to "Intel\u00ADli\u00ADgen\u00ADter", tr("Textmarker") to "Text\u00ADmar\u00ADker",
            tr("Zeichenabstand") to "Zei\u00ADchen\u00ADab\u00ADstand", tr("Unterschriftsfeld") to "Unter\u00ADschrifts\u00ADfeld",
            tr("Unterschrift") to "Unter\u00ADschrift", tr("Kontrollkästchen") to "Kon\u00ADtroll\u00ADkäst\u00ADchen",
            tr("Mehrfachauswahl") to "Mehr\u00ADfach\u00ADaus\u00ADwahl", tr("Unterstreichen") to "Unter\u00ADstrei\u00ADchen",
            tr("Durchstreichen") to "Durch\u00ADstrei\u00ADchen", tr("Auswahlliste") to "Aus\u00ADwahl\u00ADliste",
            tr("Optionsfeld") to "Op\u00ADtions\u00ADfeld", tr("Wellenlinie") to "Wel\u00ADlen\u00ADlinie", tr("Textfeld") to "Text\u00ADfeld",
            tr("Haftnotiz") to "Haft\u00ADnotiz", tr("Polylinie") to "Poly\u00ADlinie", tr("Formular") to "For\u00ADmu\u00ADlar",
            tr("Freihand") to "Frei\u00ADhand", tr("Original") to "Ori\u00ADgi\u00ADnal", tr("Vokabel") to "Vo\u00ADka\u00ADbel",
            tr("Auswahl") to "Aus\u00ADwahl", tr("Rechteck") to "Recht\u00ADeck", tr("Schwärzen") to "Schwär\u00ADzen",
            tr("Radierer") to "Ra\u00ADdie\u00ADrer", tr("einfügen") to "ein\u00ADfügen", tr("Einfügen") to "Ein\u00ADfügen",
            // V49: Namen der neuen Werkzeuge (nur Deutsch, daher ohne Übersetzungsschlüssel)
            "Funktionsmarker" to "Funk\u00ADtions\u00ADmar\u00ADker", "Zwischenablage" to "Zwi\u00ADschen\u00ADab\u00ADla\u00ADge",
            "Zusammenfassen" to "Zu\u00ADsam\u00ADmen\u00ADfas\u00ADsen", "Bildschirmaufnahme" to "Bild\u00ADschirm\u00ADauf\u00ADnah\u00ADme",
            "umwandeln" to "um\u00ADwan\u00ADdeln", "Abflachen" to "Ab\u00ADfla\u00ADchen", "Ausschnitt" to "Aus\u00ADschnitt",
            "aufnehmen" to "auf\u00ADneh\u00ADmen", "Vorlesen" to "Vor\u00ADle\u00ADsen", "Websuche" to "Web\u00ADsu\u00ADche",
            "Sprache" to "Spra\u00ADche", "Übersetzen" to "Über\u00ADset\u00ADzen", "kopieren" to "ko\u00ADpie\u00ADren",
        )
        /** Werkzeugname mit Trennstellen; angezeigt wird beim Umbruch ein Trennstrich, sonst der Name unverändert. */
        fun wrapLabel(label: String): String {
            // nur deutsche Namen haben die Trennstellen oben; V49: Satzzeichen am Wort („Funktionsmarker:“) stören nicht mehr
            if (open.pdfreader.ultimate.i18n.I18n.lang != "de") return label
            val hy = HY
            return label.split(" ").joinToString(" ") { w -> w.split("-").joinToString("-") { part ->
                val core = part.trim('(', ')', ':', ',', '.', '„', '“', '…')
                val h = if (core.isEmpty()) null else hy[core]
                if (h == null) part else part.replace(core, h)
            } }
        }

        /** Xodo: Bereich hinter dem Kasten. */
        const val AREA = 0xFF3A393E.toInt()
        /** Zuletzt geöffneter Editor (für Tests). */
        var last: ToolbarEditor? = null
    }

    init { last = this }
}
