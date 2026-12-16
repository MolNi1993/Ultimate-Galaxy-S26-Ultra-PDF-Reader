package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Measure
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.Fonts
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * V16: Stil-Blatt wie in Xodo – Vorschau oben, Kopf „Stil“ mit ✕, Zeilen mit Wert rechts (Farbe ›, Regler mit Zahl,
 * Schalter, Auswahl), unten „Voreinstellungen“. Farben öffnen die dreiseitige Farbseite (Favoriten/Neueste, Palette,
 * Farbkreis mit Hex-Eingabe). Gilt für Werkzeuge, vorhandene Formen und Textmarkierungen.
 */
class XodoSheet(private val a: ReaderActivity) {
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()

    /** Was gerade bearbeitet wird. */
    private interface Target {
        val tool: Tool
        fun get(): ToolStyle
        fun set(s: ToolStyle)
        val isTool get() = false
        val markType: MarkType? get() = null
        fun setMarkType(t: MarkType) {}
        /** V18: vorhandene Anmerkung – Regler wirken sofort auf der Seite („on the fly“), Blatt ohne Abdunkeln. */
        val live: Boolean get() = false
        fun preview(s: ToolStyle) {}
        fun endPreview() {}
    }

    // ------------------------------------------------------------------ Einstieg

    var dialog: BottomSheetDialog? = null
        private set

    fun forTool(t: Tool, tab: Int = 0) {
        val target = object : Target {
            override val tool get() = t
            override fun get() = a.styles.get(t)
            override fun set(s: ToolStyle) { a.dialogs.applyToolStyle(t, s) }
            override val isTool get() = true
        }
        open(target, tab) { }
    }

    fun forShape(sh0: Shape) {
        val s = a.session ?: return
        val t = toolOfShape(sh0)
        val target = object : Target {
            var orig: Shape? = null
            override val tool get() = t
            override val live get() = true
            override fun get(): ToolStyle = s.shape(sh0.id)?.let { styleOf(it) } ?: styleOf(sh0)
            override fun preview(st: ToolStyle) {
                val c = s.shape(sh0.id) ?: return
                val base = orig ?: c.also { orig = it }
                s.previewShape(applyTo(base, st))
            }
            override fun endPreview() { orig?.let { s.previewShape(it) }; orig = null }
            override fun set(st: ToolStyle) {
                endPreview()
                val cur = s.shape(sh0.id) ?: return
                val upd = applyTo(cur, st)
                s.updateShape(cur, upd)
                a.rememberShapeStyle(upd)
                a.pages.invalidate()
            }
        }
        open(target, 0) { a.showShapeBar() }
    }

    fun forMark(m0: Mark) {
        val s = a.session ?: return
        val t = when (m0.type) { MarkType.UNDERLINE -> Tool.UNDERLINE; MarkType.STRIKEOUT -> Tool.STRIKEOUT; MarkType.SQUIGGLY -> Tool.SQUIGGLY; else -> Tool.HIGHLIGHT }
        val target = object : Target {
            fun cur() = s.marks.firstOrNull { it.id == m0.id }
            override val tool get() = cur()?.type?.let { ty -> when (ty) { MarkType.UNDERLINE -> Tool.UNDERLINE; MarkType.STRIKEOUT -> Tool.STRIKEOUT; MarkType.SQUIGGLY -> Tool.SQUIGGLY; else -> Tool.HIGHLIGHT } } ?: t
            override fun get(): ToolStyle = (cur() ?: m0).let { ToolStyle(it.color, it.opacity, 0f) }
            var orig: Mark? = null
            override val live get() = true
            override fun preview(st: ToolStyle) {
                val c = cur() ?: return
                val base = orig ?: c.also { orig = it }
                s.previewMark(base.copy(color = st.color, opacity = st.opacity))
            }
            override fun endPreview() { orig?.let { s.previewMark(it) }; orig = null }
            override fun set(st: ToolStyle) {
                endPreview()
                val c = cur() ?: return
                if ((c.color and 0xFFFFFF) != (st.color and 0xFFFFFF)) s.recolor(c, st.color)
                val c2 = cur() ?: return
                if (abs(c2.opacity - st.opacity) > 0.004f) s.update(c2, c2.copy(opacity = st.opacity))
                a.pages.invalidate(); a.reader.invalidate()
            }
            override val markType get() = cur()?.type ?: m0.type
            override fun setMarkType(t: MarkType) { val c = cur() ?: return; s.update(c, c.copy(type = t)); a.pages.invalidate() }
        }
        open(target, 0) { if (a.pageMode) a.showMarkBarPage() }
    }

    // ------------------------------------------------------------------ Form ↔ Stil

    fun toolOfShape(sh: Shape): Tool = Measure.info(sh)?.let { when (it.first) { "dist" -> Tool.MEASURE_DIST; "perim" -> Tool.MEASURE_PERIM; else -> Tool.MEASURE_AREA } } ?: when (sh.kind) {
        ShapeKind.INK -> if (sh.highlighter) Tool.MARKER else Tool.PEN
        ShapeKind.RECT -> if (ShapeData.spoiler(sh)) Tool.SPOILER else Tool.RECT; ShapeKind.ELLIPSE -> Tool.ELLIPSE; ShapeKind.LINE -> Tool.LINE; ShapeKind.ARROW -> Tool.ARROW
        ShapeKind.POLYGON -> Tool.POLYGON; ShapeKind.POLYLINE -> Tool.POLYLINE; ShapeKind.CLOUD -> Tool.CLOUD
        ShapeKind.FREETEXT -> when { ShapeData.dateFormat(sh) != null -> Tool.DATE; ShapeData.spacing(sh) != null -> Tool.COMB
            ShapeData.callout(sh) != null -> Tool.CALLOUT; sh.width == 0f && sh.fill == null -> Tool.TEXT; else -> Tool.TEXTBOX }
        ShapeKind.NOTE -> Tool.NOTE; ShapeKind.CARET -> Tool.CARET; ShapeKind.AREA -> Tool.SMART
        ShapeKind.IMAGE -> Tool.IMAGE; ShapeKind.SIGNATURE -> Tool.SIGNATURE; ShapeKind.REDACT -> Tool.REDACT
        ShapeKind.LINK -> Tool.LINK; ShapeKind.ATTACH -> Tool.ATTACH; ShapeKind.SOUND -> Tool.SOUND; ShapeKind.TEXT_LINK -> Tool.TEXT_LINK; ShapeKind.AUDIO_BTN -> Tool.AUDIO_BTN
        ShapeKind.STAMP -> when (ShapeData.fillMark(sh)) { "check" -> Tool.CHECK; "cross" -> Tool.CROSS; "dot" -> Tool.DOT; else -> Tool.STAMP }
    }

    fun styleOf(sh: Shape) = ToolStyle(sh.color, sh.opacity, sh.width, sh.fill, sh.font, sh.fontSize, sh.textColor,
        icon = ShapeData.noteIcon(sh), hAlign = ShapeData.hAlign(sh), vAlign = ShapeData.vAlign(sh), pressure = ShapeData.pressure(sh) != null,
        dash = if (ShapeData.cloudy(sh)) 2 else ShapeData.dash(sh), lineStart = ShapeData.lineStart(sh), lineEnd = ShapeData.lineEnd(sh),
        spacing = ShapeData.spacing(sh) ?: 0f, dateFormat = ShapeData.dateFormat(sh) ?: "dd.MM.yyyy",
        rich = ShapeData.rich(sh), bold = ShapeData.bold(sh), italic = ShapeData.italic(sh), underline = ShapeData.underline(sh))

    fun applyTo(sh: Shape, st: ToolStyle): Shape {
        var data = sh.data
        var kind = sh.kind
        var text = sh.text
        if (sh.kind == ShapeKind.NOTE) data = ShapeData.with(data, "icon" to st.icon.takeIf { it != "Comment" })
        if (sh.kind == ShapeKind.FREETEXT) {
            data = ShapeData.with(data, "ha" to st.hAlign.takeIf { it != 0 }, "va" to st.vAlign.takeIf { it != 0 },
                "rich" to (if (st.rich) 1 else null), "b" to (if (st.rich && st.bold) 1 else null), "i" to (if (st.rich && st.italic) 1 else null),
                "u" to (if (st.rich && st.underline) 1 else null))
            if (ShapeData.spacing(sh) != null) data = ShapeData.with(data, "spacing" to st.spacing.toDouble())
            if (ShapeData.dateFormat(sh) != null && st.dateFormat != ShapeData.dateFormat(sh)) {
                data = ShapeData.with(data, "date" to st.dateFormat)
                text = DateFormats.format(st.dateFormat, ShapeData.dateMillis(sh).takeIf { it > 0 } ?: System.currentTimeMillis())
            }
        }
        // V17 Strichstil: gestrichelt bzw. Wolke (Polygon ↔ Wolke, Rechteck/Ellipse mit Wolkenrand)
        if (kind in setOf(ShapeKind.RECT, ShapeKind.ELLIPSE, ShapeKind.POLYGON, ShapeKind.CLOUD, ShapeKind.LINE, ShapeKind.ARROW, ShapeKind.POLYLINE)) {
            data = ShapeData.with(data, "dash" to (if (st.dash == 1) 1 else null))
            when (kind) {
                ShapeKind.POLYGON -> if (st.dash == 2) kind = ShapeKind.CLOUD
                ShapeKind.CLOUD -> if (st.dash != 2) kind = ShapeKind.POLYGON
                ShapeKind.RECT, ShapeKind.ELLIPSE -> data = ShapeData.with(data, "cloud" to (if (st.dash == 2) 1 else null))
                else -> {}
            }
        }
        if (kind == ShapeKind.LINE || kind == ShapeKind.ARROW || kind == ShapeKind.POLYLINE)
            data = ShapeData.with(data, "ls" to st.lineStart.takeIf { it != "None" },
                "le" to (if (kind == ShapeKind.ARROW) st.lineEnd else st.lineEnd.takeIf { it != "None" }))
        val out = sh.copy(kind = kind, color = st.color, opacity = st.opacity, width = st.width, fill = st.fill, font = st.font, fontSize = st.fontSize,
            textColor = st.textColor, data = data, text = text)
        return if (ShapeData.spacing(out) != null || ShapeData.dateFormat(out) != null) DateFormats.fitBox(a, out) else out
    }

    // ------------------------------------------------------------------ Merkmale je Werkzeug

    private enum class R { COLOR, TEXTCOLOR, BORDER, BACKGROUND, FILL, WIDTH, TEXTSIZE, OPACITY, PRESSURE, FONT, HALIGN, VALIGN, ICON, ERASER, TYPE, PRESETS, MEASURE,
        DASH, LSTART, LEND, SPACING, DATEFMT, RICH }

    private fun rowsOf(t: Tool, target: Target, tab: Int): List<R> {
        val presets = if (target.isTool && Slots.has(t)) listOf(R.PRESETS) else emptyList()
        return when (t) {
            Tool.SMART_PEN -> if (tab == 1) listOf(R.TYPE, R.COLOR, R.OPACITY) else listOf(R.COLOR, R.WIDTH, R.OPACITY, R.PRESSURE) + presets
            Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY -> (if (target.markType != null) listOf(R.TYPE) else emptyList()) + listOf(R.COLOR, R.OPACITY) + presets
            Tool.SMART -> listOf(R.COLOR, R.OPACITY) + presets
            // V31: feste Farbe (Einstellungen › Anmerkungen › Vokabel- und Original-Textmarker)
            Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION -> listOf(R.OPACITY)
            Tool.PEN -> listOf(R.COLOR, R.WIDTH, R.OPACITY, R.PRESSURE) + presets
            Tool.MARKER -> listOf(R.COLOR, R.WIDTH, R.OPACITY) + presets
            // V17 (Xodo „Zeichnen“): Strichstil, Linienanfang, Linienende
            Tool.LINE, Tool.ARROW, Tool.POLYLINE -> listOf(R.COLOR, R.WIDTH, R.OPACITY, R.DASH, R.LSTART, R.LEND) + presets
            Tool.MEASURE_DIST, Tool.MEASURE_PERIM, Tool.MEASURE_AREA -> listOf(R.COLOR, R.WIDTH, R.OPACITY) + presets + R.MEASURE
            Tool.RECT, Tool.ELLIPSE, Tool.POLYGON, Tool.CLOUD -> listOf(R.COLOR, R.FILL, R.WIDTH, R.OPACITY, R.DASH) + presets
            // V34: Spoiler – Farbe (Rand und Fläche) und Deckkraft
            Tool.SPOILER -> listOf(R.COLOR, R.OPACITY) + presets
            Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE, Tool.TEXTBOX, Tool.CALLOUT -> listOf(R.TEXTCOLOR, R.BORDER, R.BACKGROUND, R.WIDTH, R.TEXTSIZE, R.OPACITY, R.FONT) +
                (if (target.get().rich) emptyList() else listOf(R.HALIGN, R.VALIGN)) + R.RICH + presets
            // V17 (Xodo „Ausfüllen und Unterschreiben“)
            Tool.COMB -> listOf(R.TEXTCOLOR, R.BORDER, R.FILL, R.WIDTH, R.TEXTSIZE, R.OPACITY, R.FONT, R.SPACING) + presets
            Tool.DATE -> listOf(R.TEXTCOLOR, R.BORDER, R.FILL, R.WIDTH, R.TEXTSIZE, R.OPACITY, R.FONT, R.DATEFMT) + presets
            Tool.CHECK, Tool.CROSS, Tool.DOT -> listOf(R.COLOR, R.OPACITY)
            Tool.NOTE -> listOf(R.COLOR, R.OPACITY, R.ICON) + presets
            Tool.CARET -> listOf(R.COLOR) + presets
            Tool.ERASER -> listOf(R.ERASER) + presets
            Tool.STAMP -> listOf(R.COLOR, R.OPACITY)
            Tool.SIGNATURE -> listOf(R.COLOR, R.WIDTH)
            Tool.IMAGE -> listOf(R.OPACITY)
            Tool.REDACT -> listOf(R.FILL)
            // V38
            Tool.REDACT_AREA -> listOf(R.FILL) + presets
            Tool.LINK -> listOf(R.COLOR, R.WIDTH) + presets
            Tool.SOUND, Tool.AUDIO_BTN -> listOf(R.COLOR) + presets
            Tool.ATTACH -> listOf(R.COLOR, R.OPACITY) + presets
            Tool.FIELD_TEXT -> listOf(R.TEXTCOLOR, R.TEXTSIZE, R.FONT) + presets
            else -> emptyList()
        }
    }

    fun has(t: Tool) = t != Tool.SELECT && !t.isSelect && (!t.isFormField || t == Tool.FIELD_TEXT) && t != Tool.SIGFIELD && !t.isAction

    // ------------------------------------------------------------------ Aufbau

    private lateinit var preview: Preview
    private lateinit var body: LinearLayout
    private var tabsView: View? = null

    private fun open(target: Target, tab0: Int, onClose: () -> Unit) {
        dialog?.dismiss()
        val sh = BottomSheetDialog(a)
        dialog = sh
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        var tab = tab0
        preview = Preview { target.get() to target.tool }.also { it.smartTab = tab }
        if (target.tool == Tool.SMART_PEN && target.isTool) {
            val tabs = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Xo.BG) }
            val names = listOf(tr("TINTE"), tr("TEXTMARKIERUNG"))
            fun paint() { for (i in 0 until tabs.childCount) (tabs.getChildAt(i) as TextView).apply {
                setTextColor(if (i == tab) Xo.ACCENT else Xo.TEXT)
                background = GradientDrawable().apply { setColor(Xo.BG) }.let { bg -> if (i == tab) android.graphics.drawable.LayerDrawable(arrayOf(bg, underline())) else bg }
            } }
            names.forEachIndexed { i, n -> tabs.addView(Xo.text(a, n, 15f).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(14f), 0, dp(14f))
                setOnClickListener { tab = i; preview.smartTab = i; paint(); build(target, tab) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
            paint(); tabsView = tabs
            root.addView(tabs)
        } else tabsView = null
        // V18: bei vorhandenen Anmerkungen keine Vorschau – die Seite selbst zeigt die Änderung (wie Xodo)
        if (!target.live) root.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(116f)))
        body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SHEET) }
        root.addView(ScrollView(a).apply { addView(body); isVerticalScrollBarEnabled = false; setBackgroundColor(SHEET) })
        build(target, tab)
        sh.setContentView(root)
        sh.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        sh.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sh.behavior.skipCollapsed = true
        sh.setOnDismissListener { target.endPreview(); if (dialog === sh) dialog = null; onClose() }
        if (target.live) {
            // Seite bleibt hell und sichtbar; die Anmerkung rückt bei Bedarf über das Blatt
            sh.window?.setDimAmount(0f)
            sh.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        sh.show()
        if (target.live) root.post { keepAnnotationVisible(root) }
    }

    /** V18: ausgewählte Anmerkung so verschieben, dass sie über dem Stil-Blatt sichtbar bleibt. */
    private fun keepAnnotationVisible(sheetContent: View) {
        if (!a.pageMode) return
        val r = a.pages.selectionRect() ?: a.pages.visibleMarkRect() ?: return
        val pv = IntArray(2); a.pages.getLocationOnScreen(pv)
        val sv = IntArray(2); sheetContent.getLocationOnScreen(sv)
        val sheetTop = (sv[1] - pv[1]).toFloat()
        if (sheetTop <= 0f || sheetTop >= a.pages.height) return
        val margin = 24 * d
        val over = r.bottom + margin - sheetTop
        if (over <= 0f) return
        val room = (r.top - 72 * d).coerceAtLeast(0f)
        a.pages.panBy(minOf(over, room))
    }

    private fun underline() = object : android.graphics.drawable.Drawable() {
        private val p = Paint().apply { color = Xo.ACCENT }
        override fun draw(c: Canvas) { val b = bounds; c.drawRect(b.left.toFloat(), b.bottom - 3 * d, b.right.toFloat(), b.bottom.toFloat(), p) }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun header(title: String, back: (() -> Unit)? = null, pager: ((Int) -> Unit)? = null): View {
        val row = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8f), dp(6f), dp(8f), dp(6f)) }
        if (back != null) {
            row.addView(Xo.iconButton(a, LineIcon(a, Ic.BACK, Xo.TEXT, 24f), tr("Zurück"), 44f) { back() })
            row.addView(Xo.text(a, title, 19f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
            if (pager != null) {
                row.addView(Xo.iconButton(a, LineIcon(a, Ic.CHEV_LEFT, Xo.TEXT2, 18f), tr("Vorige Seite"), 40f) { pager(-1) })
                row.addView(Xo.iconButton(a, LineIcon(a, Ic.CHEV_RIGHT, Xo.TEXT2, 18f), tr("Nächste Seite"), 40f) { pager(1) })
            }
        } else {
            row.addView(View(a), LinearLayout.LayoutParams(dp(44f), 1))
            row.addView(Xo.text(a, title, 19f).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 22f), tr("Schließen"), 44f) { dialog?.dismiss() })
        }
        return row
    }

    private fun line(label: String, control: View, onClick: (() -> Unit)? = null): View {
        val row = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56f); setPadding(dp(20f), 0, dp(14f), 0)
            if (onClick != null) { background = Xo.ripple(a); setOnClickListener { onClick() } }
        }
        row.addView(Xo.text(a, label, 16f, Xo.TEXT, medium = false, lines = 2), LinearLayout.LayoutParams(dp(142f), ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(control, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun swatch(c: Int?, sizeDp: Float = 26f): View = View(a).apply {
        background = if (c == null) LineIcon(a, Ic.NONE_COLOR, Xo.TEXT2, sizeDp) else GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(c or 0xFF000000.toInt()); setStroke(dp(1f), 0x55FFFFFF)
        }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun colorControl(c: Int?, text: String? = null): View = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        if (text != null) addView(TextView(a).apply { this.text = text; setTextColor(c ?: Xo.TEXT); textSize = 18f; typeface = Typeface.DEFAULT_BOLD; setPadding(0, 0, dp(6f), 0) })
        else addView(swatch(c))
        addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.CHEV_RIGHT, Xo.TEXT2, 16f)) }, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(4f) })
    }

    private fun valueText(t: String, onTap: () -> Unit) = TextView(a).apply {
        text = t; setTextColor(Xo.TEXT); textSize = 16f; paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
        gravity = Gravity.END; minWidth = dp(64f); setPadding(dp(4f), dp(8f), 0, dp(8f))
        setOnClickListener { onTap() }
    }

    private fun slider(from: Float, to: Float, step: Float, value: Float, fmt: (Float) -> String, on: (Float, Boolean) -> Unit): View {
        val box = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        val s = Slider(a).apply {
            valueFrom = from; valueTo = to; stepSize = step
            this.value = ((value / step).roundToInt() * step).coerceIn(from, to)
            labelBehavior = com.google.android.material.slider.LabelFormatter.LABEL_GONE
            thumbTintList = ColorStateList.valueOf(Xo.ACCENT); trackActiveTintList = ColorStateList.valueOf(Xo.ACCENT)
            trackInactiveTintList = ColorStateList.valueOf(Xo.DIM); haloTintList = ColorStateList.valueOf(0x3300C8FC)
            // Xodo: dünne Linie, runder Griff, keine Teilstriche
            trackHeight = dp(3f); isTickVisible = false
            thumbRadius = dp(8f); thumbElevation = 0f
            try { thumbTrackGapSize = 0; thumbWidth = dp(16f); thumbHeight = dp(16f) } catch (_: Throwable) {}
        }
        lateinit var tv: TextView
        tv = valueText(fmt(s.value)) {
            val et = EditText(a).apply {
                setText(fmt(s.value).filter { it.isDigit() || it == ',' || it == '.' }); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; selectAll()
            }
            MaterialAlertDialogBuilder(a).setView(FrameLayout(a).apply { setPadding(dp(24f), dp(16f), dp(24f), 0); addView(et) })
                .setPositiveButton("OK") { _, _ -> et.text.toString().replace(',', '.').toFloatOrNull()?.let { v ->
                    val c = v.coerceIn(from, to); s.value = ((c / step).roundToInt() * step).coerceIn(from, to); on(c, true) } }
                .setNegativeButton(tr("Abbrechen"), null).show()
            et.requestFocus()
        }
        s.addOnChangeListener { _, v, user -> tv.text = fmt(v); if (user) on(v, false) }
        s.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(sl: Slider) {}
            override fun onStopTrackingTouch(sl: Slider) { on(sl.value, true) }
        })
        box.addView(s, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(tv)
        return box
    }

    private fun pt(v: Float) = String.format(Locale.GERMANY, "%.1f pt", v)

    /** Zeilen des Stil-Blatts neu aufbauen. */
    private fun build(target: Target, tab: Int) {
        rebuildAfterColor = { build(target, tab) }
        body.removeAllViews()
        body.addView(header(tr("Stil")))
        val t = target.tool
        var st = target.get()
        // Live-Änderung nur in der Vorschau, beim Loslassen übernehmen (Regler); alles andere sofort
        fun commit(n: ToolStyle) { st = n; target.set(n); preview.invalidate() }
        fun live(n: ToolStyle) { st = n; preview.override = n; preview.invalidate(); target.preview(n) }
        preview.override = null
        val smartMark = t == Tool.SMART_PEN && tab == 1
        for (r in rowsOf(t, target, tab)) when (r) {
            R.TYPE -> {
                val types = listOf(MarkType.HIGHLIGHT to Tool.HIGHLIGHT, MarkType.UNDERLINE to Tool.UNDERLINE, MarkType.STRIKEOUT to Tool.STRIKEOUT, MarkType.SQUIGGLY to Tool.SQUIGGLY)
                val cur = if (smartMark) MarkType.valueOf(st.markType) else target.markType ?: MarkType.HIGHLIGHT
                val icons = LinearLayout(a).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
                for ((mt, tl) in types) icons.addView(ImageView(a).apply {
                    setImageDrawable(ToolGlyph(tl, if (mt == cur) Xo.ACCENT else Xo.TEXT2, if (mt == cur) Xo.TEXT else Xo.TEXT2, a))
                    background = if (mt == cur) Xo.ripple(a, Xo.SEL, 6f) else Xo.ripple(a, radiusDp = 6f)
                    setPadding(dp(6f), dp(6f), dp(6f), dp(6f)); contentDescription = mt.label()
                    setOnClickListener {
                        if (smartMark) commit(st.copy(markType = mt.name)) else target.setMarkType(mt)
                        build(target, tab)
                    }
                }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(4f) })
                body.addView(line(tr("Typ"), icons))
            }
            R.COLOR -> {
                val c = if (smartMark) st.markColor else st.color
                val lbl = if (t in setOf(Tool.RECT, Tool.ELLIPSE, Tool.POLYGON, Tool.CLOUD, Tool.MEASURE_AREA)) tr("Randfarbe") else tr("Farbe")
                body.addView(line(lbl, colorControl(c)) {
                    colorPage(lbl, c, false) { n -> n?.let { col ->
                        val op = if (t.isText || t == Tool.MARKER || t == Tool.SMART || smartMark) a.prefs.opacityFor(col) else null
                        commit(if (smartMark) st.copy(markColor = col, markOpacity = op ?: st.markOpacity) else st.copy(color = col, opacity = op ?: st.opacity))
                    } }
                })
            }
            R.TEXTCOLOR -> body.addView(line(tr("Textfarbe"), colorControl(st.textColor, "Aa")) { colorPage(tr("Textfarbe"), st.textColor, false) { n -> n?.let { commit(st.copy(textColor = it)) } } })
            R.BORDER -> {
                val c = if (st.width > 0f) st.color else null
                body.addView(line(tr("Randfarbe"), colorControl(c)) { colorPage(tr("Randfarbe"), c, true) { n -> commit(if (n == null) st.copy(width = 0f) else st.copy(color = n, width = if (st.width <= 0f) 1f else st.width)) } })
            }
            R.BACKGROUND -> body.addView(line(tr("Hintergrundfarbe"), colorControl(st.fill)) { colorPage(tr("Hintergrundfarbe"), st.fill, true) { n -> commit(st.copy(fill = n)) } })
            R.FILL -> body.addView(line(if (t == Tool.REDACT) tr("Füllung") else tr("Füllfarbe"), colorControl(st.fill)) { colorPage(tr("Füllfarbe"), st.fill, t != Tool.REDACT) { n -> commit(st.copy(fill = n)) } })
            R.WIDTH -> body.addView(line(tr("Strich"), slider(if (t.shape == ShapeKind.FREETEXT) 0f else 0.5f, if (t == Tool.MARKER) 40f else 20f, 0.5f, st.width, ::pt) { v, done ->
                if (done) commit(st.copy(width = v)) else live(st.copy(width = v)) }))
            R.TEXTSIZE -> body.addView(line(tr("Textgröße"), slider(6f, 72f, 1f, st.fontSize, { "${it.toInt()} pt" }) { v, done -> if (done) commit(st.copy(fontSize = v)) else live(st.copy(fontSize = v)) }))
            R.OPACITY -> {
                val op = if (smartMark) st.markOpacity else st.opacity
                body.addView(line(tr("Deckkraft"), slider(10f, 100f, 1f, op * 100f, { "${it.roundToInt()} %" }) { v, done ->
                    val n = if (smartMark) st.copy(markOpacity = v / 100f) else st.copy(opacity = v / 100f)
                    if (done) commit(n) else live(n) }))
            }
            R.PRESSURE -> body.addView(line(tr("Druck"), MaterialSwitch(a).apply {
                isChecked = st.pressure; gravity = Gravity.END
                setOnCheckedChangeListener { _, on -> commit(st.copy(pressure = on)) }
            }.let { sw -> FrameLayout(a).apply { addView(sw, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL)) } }))
            R.FONT -> {
                val tv = TextView(a).apply {
                    text = st.font.removeSuffix(".ttf").removeSuffix(".otf"); setTextColor(Xo.TEXT); textSize = 16f; typeface = Fonts.typeface(a, st.font)
                    setCompoundDrawablesWithIntrinsicBounds(null, null, LineIcon(a, Ic.CHEV_DOWN, Xo.TEXT2, 18f), null); compoundDrawablePadding = dp(8f)
                }
                body.addView(line(tr("Schriftart"), tv) {
                    val pm = PopupMenu(a, tv)
                    val names = Fonts.names(a)
                    names.forEachIndexed { i, n -> pm.menu.add(0, i, i, n.removeSuffix(".ttf").removeSuffix(".otf")) }
                    pm.menu.add(0, 9999, 9999, tr("+ Schrift hinzufügen …"))
                    pm.setOnMenuItemClickListener { mi ->
                        if (mi.itemId == 9999) a.dialogs.importFont { n -> commit(st.copy(font = n)); build(target, tab) }
                        else { commit(st.copy(font = names[mi.itemId])); build(target, tab) }
                        true
                    }
                    pm.show()
                })
            }
            R.HALIGN -> body.addView(line(tr("Horizontale Ausrichtung"), iconChoice(listOf(Ic.ALIGN_LEFT, Ic.ALIGN_CENTER, Ic.ALIGN_RIGHT), st.hAlign,
                listOf(tr("Links"), tr("Mitte"), tr("Rechts"))) { commit(st.copy(hAlign = it)); build(target, tab) }))
            R.VALIGN -> body.addView(line(tr("Vertikale Ausrichtung"), iconChoice(listOf(Ic.VALIGN_TOP, Ic.VALIGN_MIDDLE, Ic.VALIGN_BOTTOM), st.vAlign,
                listOf(tr("Oben"), tr("Mitte"), tr("Unten"))) { commit(st.copy(vAlign = it)); build(target, tab) }))
            R.ICON -> {
                val ctl = LinearLayout(a).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    addView(ImageView(a).apply { setImageDrawable(ToolGlyph(Tool.NOTE, st.color, Xo.TEXT, a, st.icon)) }, LinearLayout.LayoutParams(dp(26f), dp(26f)))
                    addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.CHEV_RIGHT, Xo.TEXT2, 16f)) }, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(4f) })
                }
                body.addView(line(tr("Symbolauswahl"), ctl) { iconPage(st) { ic -> commit(st.copy(icon = ic)); build(target, tab) } })
            }
            R.ERASER -> {
                body.addView(line(tr("Strich"), slider(1f, 40f, 1f, st.width, ::pt) { v, done -> if (done) commit(st.copy(width = v)) else live(st.copy(width = v)) }))
                body.addView(line(tr("Nur Tinte löschen"), FrameLayout(a).apply { addView(MaterialSwitch(a).apply {
                    isChecked = st.inkOnly; setOnCheckedChangeListener { _, on -> commit(st.copy(inkOnly = on)) }
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL)) }))
                val mode = TextView(a).apply {
                    text = if (st.eraserPixel) tr("Pixel") else tr("Strich"); setTextColor(Xo.TEXT); textSize = 16f; gravity = Gravity.END
                    setCompoundDrawablesWithIntrinsicBounds(null, null, LineIcon(a, Ic.CHEV_DOWN, Xo.TEXT2, 18f), null); compoundDrawablePadding = dp(8f)
                }
                body.addView(line(tr("Tintenradiermodus"), mode) {
                    val pm = PopupMenu(a, mode)
                    pm.menu.add(0, 0, 0, tr("Pixel")); pm.menu.add(0, 1, 1, tr("Strich"))
                    pm.setOnMenuItemClickListener { mi -> commit(st.copy(eraserPixel = mi.itemId == 0)); build(target, tab); true }
                    pm.show()
                })
            }
            R.DASH -> {
                val opts = if (t in setOf(Tool.RECT, Tool.ELLIPSE, Tool.POLYGON, Tool.CLOUD)) 3 else 2
                val cur = st.dash.coerceIn(0, opts - 1)
                body.addView(line(tr("Strichstil"), chevronControl(DashIcon(cur))) {
                    choicePage(tr("Strichstil"), List(opts) { DashIcon(it) }, listOf(tr("Durchgezogen"), tr("Gestrichelt"), tr("Wolke")).take(opts), cur, 3) { i ->
                        commit(st.copy(dash = i)); build(target, tab) }
                })
            }
            R.LSTART, R.LEND -> {
                val start = r == R.LSTART
                val cur = if (start) st.lineStart else st.lineEnd
                val title = if (start) tr("Linienanfang") else tr("Linienende")
                body.addView(line(title, chevronControl(EndIcon(cur, start))) {
                    choicePage(title, ShapeData.LINE_ENDS.map { EndIcon(it, start) }, ShapeData.LINE_ENDS.map { endLabel(it) },
                        ShapeData.LINE_ENDS.indexOf(cur).coerceAtLeast(0), 5) { i ->
                        val v = ShapeData.LINE_ENDS[i]
                        commit(if (start) st.copy(lineStart = v) else st.copy(lineEnd = v)); build(target, tab) }
                })
            }
            R.SPACING -> body.addView(line(tr("Zeichenabstand"), slider(0f, 40f, 0.5f, st.spacing, ::pt) { v, done -> if (done) commit(st.copy(spacing = v)) else live(st.copy(spacing = v)) }))
            R.DATEFMT -> {
                val now = System.currentTimeMillis()
                val tv = TextView(a).apply {
                    text = DateFormats.format(st.dateFormat, now); setTextColor(Xo.TEXT); textSize = 16f; gravity = Gravity.END
                    setCompoundDrawablesWithIntrinsicBounds(null, null, LineIcon(a, Ic.CHEV_DOWN, Xo.TEXT2, 18f), null); compoundDrawablePadding = dp(8f)
                }
                body.addView(line(tr("Datumsformat"), tv) {
                    val pm = PopupMenu(a, tv)
                    DateFormats.PATTERNS.forEachIndexed { i, f -> pm.menu.add(0, i, i, DateFormats.format(f, now)) }
                    pm.setOnMenuItemClickListener { mi -> commit(st.copy(dateFormat = DateFormats.PATTERNS[mi.itemId])); build(target, tab); true }
                    pm.show()
                })
            }
            R.RICH -> {
                body.addView(line(tr("Erweitertes Textformat"), FrameLayout(a).apply { addView(MaterialSwitch(a).apply {
                    isChecked = st.rich; contentDescription = tr("Erweitertes Textformat")
                    setOnCheckedChangeListener { _, on -> commit(st.copy(rich = on)); build(target, tab) }
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL)) }))
                if (st.rich) {
                    val box = LinearLayout(a).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
                    fun tog(label: String, desc: String, on: Boolean, style: Int, flip: (ToolStyle) -> ToolStyle) = box.addView(TextView(a).apply {
                        text = label; textSize = 18f; gravity = Gravity.CENTER; contentDescription = desc
                        setTypeface(Typeface.SERIF, style); setTextColor(if (on) Xo.ACCENT else Xo.TEXT)
                        if (label == "U") paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
                        background = if (on) Xo.ripple(a, Xo.SEL, 6f) else Xo.ripple(a, radiusDp = 6f)
                        setOnClickListener { commit(flip(st)); build(target, tab) }
                    }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(6f) })
                    tog("B", tr("Fett"), st.bold, Typeface.BOLD) { it.copy(bold = !it.bold) }
                    tog("I", tr("Kursiv"), st.italic, Typeface.ITALIC) { it.copy(italic = !it.italic) }
                    tog("U", tr("Unterstrichen"), st.underline, Typeface.NORMAL) { it.copy(underline = !it.underline) }
                    body.addView(line(tr("Schriftstil"), box))
                }
            }
            R.PRESETS -> body.addView(presetRow(t) { build(target, tab) })
            R.MEASURE -> {
                val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), 0, dp(20f), 0) }
                a.dialogs.measureEditor(col, a.prefs.measureUnit, a.prefs.measureScale) { u, sc -> a.prefs.measureUnit = u; a.prefs.measureScale = sc }
                body.addView(col)
            }
        }
        // Weitere Einstellungen (frühere Funktionen dieser App, nicht in Xodo)
        val more = a.dialogs.moreStyleOptions(t, target.isTool) { dialog?.dismiss() }
        if (more != null) {
            val holder = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(dp(8f), 0, dp(8f), dp(8f)) }
            holder.addView(more)
            val toggle = Xo.text(a, tr("Weitere Einstellungen"), 15f, Xo.ACCENT).apply {
                setPadding(dp(20f), dp(14f), dp(20f), dp(14f)); background = Xo.ripple(a)
                setCompoundDrawablesWithIntrinsicBounds(null, null, LineIcon(a, Ic.CHEV_DOWN, Xo.ACCENT, 16f), null)
                setOnClickListener { holder.visibility = if (holder.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
            }
            body.addView(toggle); body.addView(holder)
        }
        body.addView(View(a), LinearLayout.LayoutParams(1, dp(12f)))
    }

    private fun iconChoice(icons: List<Ic>, sel: Int, desc: List<String>, on: (Int) -> Unit): View = LinearLayout(a).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        icons.forEachIndexed { i, ic -> addView(ImageView(a).apply {
            setImageDrawable(LineIcon(a, ic, if (i == sel) Xo.ACCENT else Xo.TEXT2, 22f)); contentDescription = desc[i]
            background = if (i == sel) Xo.ripple(a, Xo.SEL, 6f) else Xo.ripple(a, radiusDp = 6f)
            setOnClickListener { on(i) }
        }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(6f) }) }
    }

    private fun presetRow(t: Tool, rebuild: () -> Unit): View {
        val icons = LinearLayout(a).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val active = a.styles.activeSlot(t)
        for ((i, st) in a.styles.slots(t).withIndex()) icons.addView(ImageView(a).apply {
            setImageDrawable(a.chrome.slotIcon(t, st)); setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            background = if (i == active) Xo.ripple(a, Xo.SEL, 6f) else Xo.ripple(a, radiusDp = 6f)
            contentDescription = tr("Voreinstellung {1}", i + 1)
            setOnClickListener { a.styles.selectSlot(t, i); a.dialogs.applyToolStyle(t, a.styles.get(t)); preview.invalidate(); rebuild() }
        }, LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(4f) })
        return LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Xo.BG); minimumHeight = dp(56f); setPadding(dp(20f), 0, dp(14f), 0)
            addView(Xo.text(a, tr("Voreinstellungen"), 16f, Xo.TEXT2, medium = false), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(icons)
        }
    }

    // ------------------------------------------------------------------ V17: Strichstil, Linienenden

    private fun chevronControl(icon: android.graphics.drawable.Drawable): View = LinearLayout(a).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        addView(ImageView(a).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(48f), dp(24f)))
        addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.CHEV_RIGHT, Xo.TEXT2, 16f)) }, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginStart = dp(4f) })
    }

    /** Auswahlseite mit Symbolen (Xodo „Strichstil“, „Linienanfang“, „Linienende“). */
    private fun choicePage(title: String, icons: List<android.graphics.drawable.Drawable>, labels: List<String>, sel: Int, columns: Int, on: (Int) -> Unit) {
        val saved = ArrayList<View>(); for (i in 0 until body.childCount) saved.add(body.getChildAt(i))
        fun back() { body.removeAllViews(); saved.forEach { body.addView(it) } }
        body.removeAllViews()
        body.addView(header(title, ::back))
        val grid = android.widget.GridLayout(a).apply { columnCount = columns; setPadding(dp(12f), dp(8f), dp(12f), dp(20f)) }
        val cw = (a.resources.displayMetrics.widthPixels - dp(24f)) / columns
        icons.forEachIndexed { i, ic -> grid.addView(ImageView(a).apply {
            setImageDrawable(ic); contentDescription = labels[i]; scaleType = ImageView.ScaleType.CENTER
            background = if (i == sel) Xo.ripple(a, Xo.SEL, 8f) else Xo.ripple(a, radiusDp = 8f)
            setOnClickListener { on(i) }
        }, android.widget.GridLayout.LayoutParams().apply { width = cw; height = dp(56f) }) }
        body.addView(grid)
    }

    private fun endLabel(e: String) = when (e) {
        "None" -> tr("Ohne"); "OpenArrow" -> tr("Offener Pfeil"); "ClosedArrow" -> tr("Geschlossener Pfeil"); "ROpenArrow" -> tr("Offener Pfeil (umgekehrt)")
        "RClosedArrow" -> tr("Geschlossener Pfeil (umgekehrt)"); "Butt" -> tr("Querstrich"); "Circle" -> tr("Kreis"); "Diamond" -> tr("Raute"); "Square" -> tr("Quadrat"); "Slash" -> tr("Schrägstrich")
        else -> e
    }

    /** Linie im Strichstil (0 durchgezogen, 1 gestrichelt, 2 Wolke). */
    private inner class DashIcon(private val kind: Int) : android.graphics.drawable.Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Xo.TEXT; strokeWidth = 1.6f * d; strokeCap = Paint.Cap.ROUND }
        override fun getIntrinsicWidth() = dp(48f)
        override fun getIntrinsicHeight() = dp(24f)
        override fun draw(c: Canvas) {
            val b = bounds; val cy = b.exactCenterY(); val x0 = b.exactCenterX() - 20 * d; val x1 = b.exactCenterX() + 20 * d
            when (kind) {
                1 -> { p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f); c.drawLine(x0, cy, x1, cy, p); p.pathEffect = null }
                2 -> { val path = Path(); var x = x0; path.moveTo(x, cy); while (x < x1 - 1) { path.cubicTo(x, cy - 5 * d, x + 5 * d, cy - 5 * d, x + 5 * d, cy); x += 5 * d }; c.drawPath(path, p) }
                else -> c.drawLine(x0, cy, x1, cy, p)
            }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** Linienende als Symbol (start = am linken Ende, sonst am rechten Ende). */
    private inner class EndIcon(private val type: String, private val start: Boolean) : android.graphics.drawable.Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Xo.TEXT; strokeWidth = 1.6f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Xo.TEXT }
        override fun getIntrinsicWidth() = dp(48f)
        override fun getIntrinsicHeight() = dp(24f)
        override fun draw(c: Canvas) {
            val b = bounds; val cy = b.exactCenterY(); val x0 = b.exactCenterX() - 18 * d; val x1 = b.exactCenterX() + 18 * d
            c.drawLine(x0, cy, x1, cy, p)
            val parts = if (start) open.pdfreader.ultimate.core.Geo.lineEnding(type, x0, cy, x1, cy, 9 * d) else open.pdfreader.ultimate.core.Geo.lineEnding(type, x1, cy, x0, cy, 9 * d)
            for (pt in parts) {
                pt.circle?.let { cc -> c.drawCircle(cc[0], cc[1], cc[2], p); return@let }
                if (pt.circle != null || pt.pts.size < 4) continue
                val path = Path(); path.moveTo(pt.pts[0], pt.pts[1]); for (k in 2 until pt.pts.size - 1 step 2) path.lineTo(pt.pts[k], pt.pts[k + 1])
                if (pt.closed) path.close()
                if (pt.filled) c.drawPath(path, f)
                c.drawPath(path, p)
            }
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    // ------------------------------------------------------------------ Symbolauswahl (Notiz)

    private fun iconPage(st: ToolStyle, on: (String) -> Unit) {
        val saved = ArrayList<View>(); for (i in 0 until body.childCount) saved.add(body.getChildAt(i))
        fun back() { body.removeAllViews(); saved.forEach { body.addView(it) } }
        body.removeAllViews()
        body.addView(header(tr("Symbolauswahl"), ::back))
        val grid = android.widget.GridLayout(a).apply { columnCount = 4; setPadding(dp(16f), dp(4f), dp(16f), dp(16f)) }
        for ((name, label) in NoteIcons.ALL) grid.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(4f), dp(8f), dp(4f), dp(8f)); contentDescription = label
            background = if (name == st.icon) Xo.ripple(a, Xo.SEL, 8f) else Xo.ripple(a, radiusDp = 8f)
            addView(ImageView(a).apply { setImageDrawable(ToolGlyph(Tool.NOTE, st.color, Xo.TEXT, a, name)) }, LinearLayout.LayoutParams(dp(32f), dp(32f)))
            addView(Xo.text(a, label, 12f, Xo.TEXT2, medium = false).apply { gravity = Gravity.CENTER })
            setOnClickListener { on(name) }
        }, android.widget.GridLayout.LayoutParams().apply { width = (a.resources.displayMetrics.widthPixels - dp(40f)) / 4 })
        body.addView(grid)
    }

    // ------------------------------------------------------------------ Farbseite

    private var colorPageIndex = 1

    /** Dreiseitige Farbauswahl wie Xodo; null = keine Farbe (nur wenn allowNone). */
    private fun colorPage(title: String, initial: Int?, allowNone: Boolean, on: (Int?) -> Unit) {
        val saved = ArrayList<View>(); for (i in 0 until body.childCount) saved.add(body.getChildAt(i))
        var cur = initial
        fun pick(c: Int?) { cur = c; if (c != null) a.styles.useColor(c); on(c); preview.invalidate() }
        lateinit var showPage: (Int) -> Unit
        fun back() { body.removeAllViews(); saved.forEach { body.addView(it) }; rebuildAfterColor?.invoke() }
        val content = FrameLayout(a)
        val dots = LinearLayout(a).apply { gravity = Gravity.CENTER; setPadding(0, dp(6f), 0, dp(14f)) }
        body.removeAllViews()
        body.addView(header(title, ::back) { dir -> showPage((colorPageIndex + dir + 3) % 3) })
        body.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(236f)))
        body.addView(dots)
        val swipe = android.view.GestureDetector(a, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vx) > abs(vy) * 1.5f && abs(vx) > 600) { showPage((colorPageIndex + (if (vx < 0) 1 else -1) + 3) % 3); return true }
                return false
            }
        })
        fun dot(c: Int?, selected: Boolean, size: Float = 36f): View = FrameLayout(a).apply {
            val inner = swatch(c, size - 8f)
            addView(inner, FrameLayout.LayoutParams(dp(size - 8f), dp(size - 8f), Gravity.CENTER))
            if (selected) addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.CHECK, if (c != null && androidx.core.graphics.ColorUtils.calculateLuminance(c or 0xFF000000.toInt()) > 0.6) Color.BLACK else Color.WHITE, 18f)) },
                FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
            contentDescription = if (c == null) tr("Keine Farbe") else String.format("#%06X", c and 0xFFFFFF)
            setOnClickListener { pick(c); showPage(colorPageIndex) }
        }
        fun same(x: Int?, y: Int?) = if (x == null || y == null) x == y else (x and 0xFFFFFF) == (y and 0xFFFFFF)
        fun rowLabel(text: String) = TextView(a).apply {
            this.text = text; setTextColor(Xo.TEXT2); textSize = 12f; rotation = -90f; gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(dp(80f), dp(24f), Gravity.CENTER)
        }
        fun section(label: String, items: List<View>): View = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(FrameLayout(a).apply { addView(rowLabel(label)) }, LinearLayout.LayoutParams(dp(26f), dp(96f)))
            val grid = android.widget.GridLayout(a).apply { columnCount = 7 }
            items.forEach { grid.addView(it, android.widget.GridLayout.LayoutParams().apply { width = dp(44f); height = dp(44f) }) }
            addView(grid)
        }
        showPage = { idx ->
            colorPageIndex = idx
            content.removeAllViews()
            val page: View = when (idx) {
                0 -> LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(8f), 0, dp(8f), 0)
                    val favs = a.styles.favorites
                    addView(section(tr("Favoriten"), favs.map { c -> dot(c, same(c, cur)).apply {
                        setOnLongClickListener { a.styles.favorites = a.styles.favorites.filter { !same(it, c) }; showPage(0); true }
                    } } + TextView(a).apply {
                        text = "+"; textSize = 24f; setTextColor(Xo.TEXT2); gravity = Gravity.CENTER; contentDescription = tr("Aktuelle Farbe zu Favoriten")
                        setOnClickListener { cur?.let { c -> a.styles.favorites = (a.styles.favorites + c).distinctBy { it and 0xFFFFFF } }; showPage(0) }
                    }))
                    val recents = (if (allowNone) listOf<Int?>(null) else emptyList()) + a.styles.recentColors.ifEmpty { listOf(Slots.YELLOW, Slots.GREEN, Slots.RED, Color.BLACK, Color.WHITE) }
                    addView(section(tr("Neueste"), recents.take(14).map { c -> dot(c, same(c, cur)) }))
                }
                1 -> android.widget.GridLayout(a).apply {
                    columnCount = 7; setPadding(dp(14f), dp(8f), dp(14f), 0)
                    val all: List<Int?> = PALETTE.toList() + (if (allowNone) listOf(null) else emptyList())
                    all.forEach { c -> addView(dot(c, same(c, cur), 44f), android.widget.GridLayout.LayoutParams().apply {
                        width = (a.resources.displayMetrics.widthPixels - dp(28f)) / 7; height = dp(52f) }) }
                }
                else -> wheelPage(cur ?: Color.YELLOW) { c -> pick(c) }
            }
            content.addView(page)
            content.setOnTouchListener { _, e -> swipe.onTouchEvent(e) }
            page.setOnTouchListener { _, e -> swipe.onTouchEvent(e); false }
            dots.removeAllViews()
            for (i in 0..2) dots.addView(View(a).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (i == idx) Xo.ACCENT else Xo.TEXT) }
            }, LinearLayout.LayoutParams(dp(6f), dp(6f)).apply { setMargins(dp(5f), 0, dp(5f), 0) })
        }
        showPage(colorPageIndex)
    }

    /** Wird nach dem Schließen der Farbseite aufgerufen, damit die Zeilen die neue Farbe zeigen. */
    private var rebuildAfterColor: (() -> Unit)? = null

    /** Seite 3: Farbkreis (Farbton/Sättigung) + Helligkeitsfeld + Hex wie in Xodo. */
    private fun wheelPage(initial: Int, on: (Int) -> Unit): View {
        val row = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16f), dp(4f), dp(16f), 0) }
        val left = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val wheel = ColorWheelView(a)
        val hex = EditText(a).apply {
            setTextColor(Xo.TEXT); textSize = 17f; isSingleLine = true; background = null; gravity = Gravity.CENTER
            paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG; contentDescription = tr("Hex-Farbwert")
        }
        val right = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val swatchBar = View(a)
        val value = ValueSquare(wheel)
        left.addView(hex, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        left.addView(wheel, LinearLayout.LayoutParams(dp(150f), dp(150f)))
        right.addView(swatchBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30f)))
        right.addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150f)).apply { topMargin = dp(10f) })
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(16f) })
        var internal = false
        fun color() = Color.HSVToColor(floatArrayOf(wheel.hue, wheel.sat, wheel.value))
        fun show(fromHex: Boolean) {
            val c = color(); swatchBar.setBackgroundColor(c); value.invalidate()
            if (!fromHex) { internal = true; hex.setText(String.format("#%06X", c and 0xFFFFFF)); internal = false }
        }
        wheel.set(initial); show(false)
        wheel.onChange = { show(false); on(color()) }
        value.onChange = { show(false); on(color()) }
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (internal) return
                val t = s?.toString()?.trim()?.removePrefix("#") ?: return
                if (t.length == 6) t.toLongOrNull(16)?.let { v -> val c = (0xFF000000 or v).toInt(); wheel.set(c); show(true); on(c) }
            }
        })
        return row
    }

    /** Helligkeits-/Sättigungsfeld zum Farbton des Kreises (rechts neben dem Kreis wie Xodo). */
    private inner class ValueSquare(private val wheel: ColorWheelView) : View(a) {
        var onChange: (() -> Unit)? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = Color.WHITE }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val hueColor = Color.HSVToColor(floatArrayOf(wheel.hue, 1f, 1f))
            p.shader = android.graphics.LinearGradient(0f, 0f, w, 0f, Color.WHITE, hueColor, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, h, Color.TRANSPARENT, Color.BLACK, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            p.shader = null
            c.drawCircle(wheel.sat * w, (1f - wheel.value) * h, 9f * d, ring)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            wheel.sat = (e.x / width).coerceIn(0f, 1f); wheel.value = (1f - e.y / height).coerceIn(0f, 1f)
            wheel.invalidate(); invalidate()
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_MOVE) onChange?.invoke()
            return true
        }
    }

    // ------------------------------------------------------------------ Vorschau

    private inner class Preview(private val source: () -> Pair<ToolStyle, Tool>) : View(a) {
        var override: ToolStyle? = null
        var smartTab = 0
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        init { setBackgroundColor(PREVIEW_BG) }
        private val sd = ShapeDraw(a)

        /** V17: Beispielform im Vorschau-Raum (Pixel / scale, y nach unten) – gezeichnet wie auf der Seite. */
        fun sample(t: Tool, st: ToolStyle, w: Float, h: Float, scale: Float): Shape? {
            val cx = w / 2f / scale; val cy = h / 2f / scale; val u = d / scale
            fun mk(kind: ShapeKind, pts: FloatArray, data: String = "", text: String = "") = Shape("preview", kind, 0, listOf(pts), st.color, st.fill, st.opacity, st.width,
                text = text, font = st.font, fontSize = st.fontSize, textColor = st.textColor, data = data)
            val dashData = ShapeData.with("", "dash" to (if (st.dash == 1) 1 else null))
            return when (t) {
                Tool.RECT, Tool.ELLIPSE -> mk(if (t == Tool.RECT) ShapeKind.RECT else ShapeKind.ELLIPSE, floatArrayOf(cx - 60 * u, cy - 30 * u, cx + 60 * u, cy + 30 * u),
                    ShapeData.with(dashData, "cloud" to (if (st.dash == 2) 1 else null)))
                Tool.POLYGON, Tool.CLOUD -> {
                    val r = 34 * u
                    val hex = FloatArray(12) { i -> val k = i / 2; val ang = Math.PI / 3 * k; if (i % 2 == 0) cx + (r * 1.45f * kotlin.math.cos(ang)).toFloat() else cy + (r * kotlin.math.sin(ang)).toFloat() }
                    mk(if (st.dash == 2) ShapeKind.CLOUD else ShapeKind.POLYGON, hex, dashData)
                }
                Tool.LINE, Tool.ARROW -> mk(if (t == Tool.ARROW) ShapeKind.ARROW else ShapeKind.LINE, floatArrayOf(cx - 60 * u, cy + 22 * u, cx + 60 * u, cy - 22 * u),
                    ShapeData.with(dashData, "ls" to st.lineStart.takeIf { it != "None" }, "le" to st.lineEnd))
                Tool.POLYLINE -> mk(ShapeKind.POLYLINE, floatArrayOf(cx - 62 * u, cy + 22 * u, cx - 30 * u, cy - 10 * u, cx + 30 * u, cy - 10 * u, cx + 62 * u, cy - 26 * u),
                    ShapeData.with(dashData, "ls" to st.lineStart.takeIf { it != "None" }, "le" to st.lineEnd.takeIf { it != "None" }))
                Tool.COMB, Tool.DATE, Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE -> {
                    val txt = "Abcde"
                    val data = ShapeData.with("", "spacing" to (if (t == Tool.COMB) st.spacing.toDouble() else null),
                        "ha" to (if (t.isPlainText) st.hAlign else 1), "va" to (if (t.isPlainText) st.vAlign else 1),
                        "rich" to (if (st.rich) 1 else null), "b" to (if (st.rich && st.bold) 1 else null), "i" to (if (st.rich && st.italic) 1 else null), "u" to (if (st.rich && st.underline) 1 else null))
                    mk(ShapeKind.FREETEXT, floatArrayOf(cx - 80 * u, cy - 26 * u, cx + 80 * u, cy + 26 * u), data, txt)
                }
                Tool.CHECK, Tool.CROSS, Tool.DOT -> mk(ShapeKind.STAMP, floatArrayOf(cx - 18 * u, cy - 18 * u, cx + 18 * u, cy + 18 * u), ShapeData.with("", "fill" to t.fillMark))
                else -> null
            }
        }

        override fun onDraw(c: Canvas) {
            val (st0, t) = source()
            val st = override ?: st0
            val w = width.toFloat(); val h = height.toFloat(); val cx = w / 2f; val cy = h / 2f
            val scale = d * 1.8f
            fun alpha(col: Int, op: Float) = (col and 0xFFFFFF) or (((op.coerceIn(0f, 1f)) * 255).toInt() shl 24)
            p.style = Paint.Style.STROKE; p.shader = null
            fun curve() { path.reset(); path.moveTo(cx - 36 * d, cy + 26 * d); path.cubicTo(cx - 34 * d, cy - 22 * d, cx + 10 * d, cy - 26 * d, cx + 42 * d, cy - 24 * d) }
            fun abc(color: Int, size: Float, deco: MarkType?, decoColor: Int, op: Float) {
                tp.textSize = size; tp.color = color; tp.typeface = Typeface.DEFAULT
                val txt = "Abcde"; val tw = tp.measureText(txt); val x = cx - tw / 2; val base = cy + size * 0.35f
                when (deco) {
                    MarkType.HIGHLIGHT -> { p.style = Paint.Style.FILL; p.color = alpha(decoColor, op); c.drawRect(x - 4 * d, base - size * 0.95f, x + tw + 4 * d, base + size * 0.25f, p) }
                    else -> {}
                }
                c.drawText(txt, x, base, tp)
                p.style = Paint.Style.STROKE; p.color = alpha(decoColor, op); p.strokeWidth = 2.2f * d
                when (deco) {
                    MarkType.UNDERLINE -> c.drawLine(x, base + 4 * d, x + tw, base + 4 * d, p)
                    MarkType.STRIKEOUT -> c.drawLine(x, base - size * 0.32f, x + tw, base - size * 0.32f, p)
                    MarkType.SQUIGGLY -> { path.reset(); var xx = x; var up = true; path.moveTo(xx, base + 5 * d); while (xx < x + tw) { xx += 4 * d; path.lineTo(xx, base + if (up) 2 * d else 7 * d); up = !up }; c.drawPath(path, p) }
                    else -> {}
                }
            }
            when {
                t == Tool.SMART_PEN && smartTab == 1 -> abc(Color.BLACK.takeIf { false } ?: Xo.TEXT, 34 * d, MarkType.valueOf(st.markType), st.markColor, st.markOpacity)
                t.isText || t == Tool.SMART -> abc(Xo.TEXT, 34 * d, t.markType ?: MarkType.HIGHLIGHT, st.color, st.opacity)
                t == Tool.ERASER -> { p.style = Paint.Style.FILL; p.color = 0xFFD0D0D0.toInt(); c.drawCircle(cx, cy, (st.width * scale / 2f).coerceIn(3 * d, h / 2.2f), p) }
                t == Tool.NOTE -> NoteIcons.draw(c, st.icon, RectF(cx - 26 * d, cy - 26 * d, cx + 26 * d, cy + 26 * d), st.color, (st.opacity * 255).toInt())
                t == Tool.CARET -> { p.style = Paint.Style.FILL; p.color = st.color; path.reset(); path.moveTo(cx - 14 * d, cy + 18 * d); path.lineTo(cx, cy - 18 * d); path.lineTo(cx + 14 * d, cy + 18 * d); path.close(); c.drawPath(path, p) }
                sample(t, st, w, h, scale) != null -> {
                    val sh = sample(t, st, w, h, scale)!!
                    sd.draw(c, sh, android.graphics.Matrix().apply { setScale(scale, scale) }, scale)
                }
                t.shape == ShapeKind.FREETEXT -> {
                    val bw = 150 * d; val bh = 64 * d; val r = RectF(cx - bw / 2, cy - bh / 2, cx + bw / 2, cy + bh / 2)
                    st.fill?.let { p.style = Paint.Style.FILL; p.color = alpha(it, st.opacity); c.drawRect(r, p) }
                    if (st.width > 0f) { p.style = Paint.Style.STROKE; p.color = alpha(st.color, st.opacity); p.strokeWidth = st.width * scale; c.drawRect(r, p) }
                    tp.textSize = (st.fontSize * d * 0.9f).coerceIn(9 * d, 40 * d); tp.color = alpha(st.textColor, st.opacity); tp.typeface = Fonts.typeface(a, st.font)
                    val txt = "Abcde"; val tw = tp.measureText(txt)
                    val x = when (st.hAlign) { 1 -> cx - tw / 2; 2 -> r.right - 6 * d - tw; else -> r.left + 6 * d }
                    val y = when (st.vAlign) { 1 -> cy + tp.textSize * 0.35f; 2 -> r.bottom - 6 * d; else -> r.top + 4 * d + tp.textSize * 0.8f }
                    c.drawText(txt, x, y, tp)
                    if (t == Tool.CALLOUT) { p.style = Paint.Style.STROKE; p.color = alpha(st.color, st.opacity); p.strokeWidth = max(1f, st.width) * scale
                        c.drawLine(r.left, cy, r.left - 30 * d, cy + 30 * d, p) }
                }
                t == Tool.RECT || t == Tool.CLOUD || t == Tool.POLYGON || t == Tool.MEASURE_AREA -> {
                    val r = RectF(cx - 60 * d, cy - 32 * d, cx + 60 * d, cy + 32 * d)
                    st.fill?.let { p.style = Paint.Style.FILL; p.color = alpha(it, st.opacity); c.drawRect(r, p) }
                    p.style = Paint.Style.STROKE; p.color = alpha(st.color, st.opacity); p.strokeWidth = st.width * scale; c.drawRect(r, p)
                }
                t == Tool.ELLIPSE -> {
                    val r = RectF(cx - 60 * d, cy - 32 * d, cx + 60 * d, cy + 32 * d)
                    st.fill?.let { p.style = Paint.Style.FILL; p.color = alpha(it, st.opacity); c.drawOval(r, p) }
                    p.style = Paint.Style.STROKE; p.color = alpha(st.color, st.opacity); p.strokeWidth = st.width * scale; c.drawOval(r, p)
                }
                t == Tool.LINE || t == Tool.ARROW || t == Tool.MEASURE_DIST || t == Tool.POLYLINE || t == Tool.MEASURE_PERIM -> {
                    p.color = alpha(st.color, st.opacity); p.strokeWidth = st.width * scale; c.drawLine(cx - 60 * d, cy + 20 * d, cx + 60 * d, cy - 20 * d, p)
                    if (t == Tool.ARROW) { c.drawLine(cx + 60 * d, cy - 20 * d, cx + 46 * d, cy - 22 * d, p); c.drawLine(cx + 60 * d, cy - 20 * d, cx + 50 * d, cy - 9 * d, p) }
                }
                t == Tool.STAMP || t == Tool.SIGNATURE || t == Tool.IMAGE || t == Tool.REDACT -> {
                    val r = RectF(cx - 60 * d, cy - 26 * d, cx + 60 * d, cy + 26 * d)
                    p.style = Paint.Style.FILL; p.color = alpha(st.fill ?: st.color, st.opacity); if (t == Tool.REDACT) c.drawRect(r, p)
                    else { p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * d; c.drawRoundRect(r, 8 * d, 8 * d, p) }
                }
                else -> {
                    curve()
                    p.color = alpha(st.color, st.opacity)
                    if (st.pressure) {
                        // Druck: Strich wird zur Mitte hin breiter
                        val pm = android.graphics.PathMeasure(path, false); val len = pm.length; val pos = FloatArray(2); val prev = FloatArray(2)
                        pm.getPosTan(0f, prev, null)
                        var s = 0f
                        while (s < len) { s += 2 * d; pm.getPosTan(min(s, len), pos, null); val k = s / len
                            p.strokeWidth = st.width * scale * (0.35f + 1.3f * (1f - abs(k - 0.5f) * 2f)); c.drawLine(prev[0], prev[1], pos[0], pos[1], p); prev[0] = pos[0]; prev[1] = pos[1] }
                    } else { p.strokeWidth = max(1f, st.width * scale); c.drawPath(path, p) }
                }
            }
        }
    }

    companion object {
        const val SHEET = 0xFF2C2B30.toInt()
        const val PREVIEW_BG = 0xFF48474C.toInt()
        /** Xodo-Palette (7 × 4). */
        val PALETTE = intArrayOf(
            0xFFF1A099.toInt(), 0xFFFFC67B.toInt(), 0xFFFFE6A2.toInt(), 0xFF80E5B1.toInt(), 0xFF92E8E8.toInt(), 0xFFA6A1EC.toInt(), 0xFFE09EE5.toInt(),
            0xFFE44234.toInt(), 0xFFFF8D00.toInt(), 0xFFFFCD45.toInt(), 0xFF00CC63.toInt(), 0xFF25D2D1.toInt(), 0xFF4E7DE9.toInt(), 0xFFC544CE.toInt(),
            0xFF88271F.toInt(), 0xFFB54800.toInt(), 0xFFD99A00.toInt(), 0xFF007A3D.toInt(), 0xFF167E7E.toInt(), 0xFF2E4A89.toInt(), 0xFF76287B.toInt(),
            0xFFFFFFFF.toInt(), 0xFFCDCDCD.toInt(), 0xFF9C9C9C.toInt(), 0xFF696969.toInt(), 0xFF373737.toInt(), 0xFF000000.toInt(), 0xFFFFFF00.toInt(),
        )
    }
}
