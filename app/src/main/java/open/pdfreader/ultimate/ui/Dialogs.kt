package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Exporter
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.Fonts
import open.pdfreader.ultimate.io.Prefs
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Alle Dialoge und Blätter des Lesebildschirms. */
class Dialogs(private val a: ReaderActivity) {

    private val d get() = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()
    private val anchor: View get() = if (a.pageMode) a.pages else a.reader
    private fun snack(msg: String, ms: Int = 2500) = Snackbar.make(anchor, msg, ms)

    // ================================================================== Bausteine

    private fun column(pad: Float = 20f) = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(pad), dp(8f), dp(pad), dp(16f)) }

    private fun title(text: String) = TextView(a).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
        setPadding(0, dp(8f), 0, dp(8f))
    }

    private fun label(text: String) = TextView(a).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
        setPadding(0, dp(14f), 0, dp(4f))
    }

    private fun hint(text: String) = TextView(a).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
        setPadding(0, dp(4f), 0, dp(4f))
    }

    private fun switch(text: String, checked: Boolean, on: (Boolean) -> Unit) = MaterialSwitch(a).apply {
        this.text = text; isChecked = checked
        setOnCheckedChangeListener { _, c -> on(c) }
        minHeight = dp(48f)
    }

    private fun toggle(options: List<String>, selected: Int, on: (Int) -> Unit): View {
        val g = MaterialButtonToggleGroup(a)
        g.isSingleSelection = true; g.isSelectionRequired = true
        val ids = options.map { View.generateViewId() }
        options.forEachIndexed { i, o ->
            val b = MaterialButton(a, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
            b.id = ids[i]; b.text = o; b.isAllCaps = false
            b.setPadding(dp(6f), 0, dp(6f), 0)
            g.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        if (selected in ids.indices) g.check(ids[selected])
        g.addOnButtonCheckedListener { _, id, c -> if (c) on(ids.indexOf(id)) }
        return g
    }

    private fun button(text: String, outlined: Boolean = true, on: () -> Unit) =
        MaterialButton(a, null, if (outlined) com.google.android.material.R.attr.materialButtonOutlinedStyle else com.google.android.material.R.attr.materialButtonStyle).apply {
            this.text = text; isAllCaps = false; setOnClickListener { on() }
        }

    private fun row(vararg views: View) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        for (v in views) addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) })
    }

    private fun slider(from: Float, to: Float, step: Float, value: Float, fmt: (Float) -> String, onStop: (Float) -> Unit): View {
        val box = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tv = TextView(a).apply { minWidth = dp(64f); text = fmt(value) }
        val s = Slider(a)
        s.valueFrom = from; s.valueTo = to; s.stepSize = step
        s.value = ((value / step).roundToInt() * step).coerceIn(from, to)
        s.setLabelFormatter { fmt(it) }
        s.addOnChangeListener { _, v, _ -> tv.text = fmt(v) }
        s.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(sl: Slider) {}
            override fun onStopTrackingTouch(sl: Slider) { onStop(sl.value) }
        })
        box.addView(s, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(tv)
        box.tag = s
        return box
    }

    private fun sheet(content: View): BottomSheetDialog {
        val sh = BottomSheetDialog(a)
        val sv = ScrollView(a); sv.addView(content)
        sh.setContentView(sv)
        sh.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sh.behavior.skipCollapsed = true
        sh.show()
        return sh
    }

    private fun dot(c: Int?, selected: Boolean, size: Float = 34f): View = View(a).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (c == null) { setColor(Color.WHITE); setStroke(dp(2f), Color.rgb(200, 60, 60)) }
            else { setColor(c or 0xFF000000.toInt()); setStroke(dp(if (selected) 3.5f else 1f), if (selected) MaterialColors.getColor(a.toolbar, androidx.appcompat.R.attr.colorPrimary) else Color.argb(90, 0, 0, 0)) }
        }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { marginEnd = dp(8f) }
    }

    /** Farbreihe: Favoriten + Standardpalette, „+“ = eigene Farbe (wird Favorit), lange drücken = Favorit entfernen. */
    private fun colorRow(selected: Int?, allowNone: Boolean = false, ink: Boolean = false, on: (Int?) -> Unit): View {
        val hs = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4f), 0, dp(4f)) }
        hs.addView(row)
        var cur = selected
        fun build() {
            row.removeAllViews()
            if (allowNone) row.addView(dot(null, cur == null).apply { contentDescription = tr("Keine"); setOnClickListener { cur = null; on(null); build() } })
            val favs = a.styles.favorites
            val all = (favs + (if (ink) INK + Prefs.PALETTE.toList() else Prefs.PALETTE.toList() + INK)).distinctBy { it and 0xFFFFFF }
            for (c in all) row.addView(dot(c, cur != null && (c and 0xFFFFFF) == (cur!! and 0xFFFFFF)).apply {
                contentDescription = Prefs.colorName(c)
                setOnClickListener { cur = c; on(c); build() }
                if (favs.any { (it and 0xFFFFFF) == (c and 0xFFFFFF) }) setOnLongClickListener {
                    a.styles.favorites = a.styles.favorites.filter { (it and 0xFFFFFF) != (c and 0xFFFFFF) }
                    Toast.makeText(a, tr("Aus den Lieblingsfarben entfernt"), Toast.LENGTH_SHORT).show(); build(); true
                }
            })
            row.addView(TextView(a).apply {
                text = "+"; textSize = 22f; gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(dp(34f), dp(34f))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(1.5f), Color.GRAY) }
                contentDescription = tr("Eigene Farbe")
                setOnClickListener { colorPicker(cur ?: Color.YELLOW) { c -> a.styles.favorites = (listOf(c) + a.styles.favorites).distinctBy { it and 0xFFFFFF }; cur = c; on(c); build() } }
            })
        }
        build()
        return hs
    }

    /** Schreibfarben für Stifte, Formen und Schrift. */
    private val INK = listOf(Color.BLACK, Color.rgb(21, 101, 192), Color.rgb(229, 57, 53), Color.rgb(46, 125, 50), Color.rgb(97, 97, 97), Color.WHITE)

    /** Eigene Farbe: Farbton/Sättigung/Helligkeit + Hex-Eingabe. */
    fun colorPicker(initial: Int, on: (Int) -> Unit) = ColorWheelDialog.show(a, initial, tr("Eigene Farbe (Farbkreis)"), on)

    // ================================================================== Stil-Editor (Werkzeuge und Formen)

    private enum class F { COLOR, OPACITY, WIDTH, FILL, TEXT }

    private fun featuresOf(t: Tool): Set<F> = when (t) {
        Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY, Tool.SMART -> setOf(F.COLOR, F.OPACITY)
        Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION -> setOf(F.OPACITY)   // V31/V45: feste Farbe
        Tool.PEN, Tool.MARKER, Tool.LINE, Tool.ARROW, Tool.POLYLINE, Tool.SMART_PEN -> setOf(F.COLOR, F.OPACITY, F.WIDTH)
        Tool.RECT, Tool.ELLIPSE, Tool.POLYGON, Tool.CLOUD -> setOf(F.COLOR, F.OPACITY, F.WIDTH, F.FILL)
        Tool.SPOILER -> setOf(F.COLOR, F.OPACITY)
        Tool.TEXTBOX, Tool.CALLOUT -> setOf(F.COLOR, F.OPACITY, F.WIDTH, F.FILL, F.TEXT)
        Tool.NOTE, Tool.CARET -> setOf(F.COLOR)
        Tool.ERASER -> setOf(F.WIDTH)
        Tool.TEXT, Tool.TEXT_INLINE, Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE, Tool.COMB, Tool.DATE -> setOf(F.TEXT)
        Tool.CHECK, Tool.CROSS, Tool.DOT -> setOf(F.COLOR, F.OPACITY)
        Tool.IMAGE -> setOf(F.OPACITY)
        Tool.STAMP -> setOf(F.COLOR, F.OPACITY)
        Tool.SIGNATURE -> setOf(F.COLOR, F.WIDTH)
        Tool.REDACT, Tool.REDACT_AREA -> setOf(F.FILL)
        Tool.MEASURE_DIST, Tool.MEASURE_PERIM, Tool.MEASURE_AREA -> setOf(F.COLOR, F.OPACITY, F.WIDTH)
        // V38
        Tool.LINK -> setOf(F.COLOR, F.WIDTH)
        Tool.SOUND, Tool.AUDIO_BTN -> setOf(F.COLOR)
        Tool.ATTACH, Tool.AUDIO_FILE, Tool.VIDEO_FILE, Tool.VIDEO_REC -> setOf(F.COLOR, F.OPACITY)
        Tool.FIELD_TEXT -> setOf(F.TEXT)
        Tool.REDACT_PAGE, Tool.REDACT_SEARCH -> emptySet()
        // V39: Text-Link (Farben unter Einstellungen › Anmerkungen), Kamera, Ausschnitt, Erkennen, Konvertieren – kein Stil
        Tool.TEXT_LINK, Tool.CAMERA, Tool.SNAPSHOT, Tool.FIELD_DETECT, Tool.TO_WORD, Tool.TO_PPT, Tool.TO_EXCEL, Tool.TO_JPG, Tool.TO_PNG,
        Tool.TO_PDFA, Tool.TO_HTML -> emptySet()
        // V49: Ausschnitt als PNG/PDF, Bildschirmaufnahme und Funktionsmarker – kein Stil
        Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF, Tool.SCREEN_REC, Tool.F_TRANSLATE, Tool.F_SHARE, Tool.F_SUMMARY, Tool.F_ASK_KI, Tool.F_CHATGPT,
        Tool.F_CLAUDE, Tool.F_GEMINI, Tool.F_SPEAK, Tool.F_COPY, Tool.F_WEB, Tool.F_VOCAB, Tool.F_FLATTEN -> emptySet()
        Tool.SIGFIELD, Tool.SELECT, Tool.MULTI, Tool.LASSO, Tool.FIELD_CHECK, Tool.FIELD_RADIO, Tool.FIELD_LIST -> emptySet()
    }

    fun hasToolStyle(t: Tool) = featuresOf(t).isNotEmpty()

    /** V14: Maßstab und Einheit für Messwerkzeuge (wie Xodo „Maßstab“). */
    internal fun measureEditor(col: LinearLayout, unit0: String, scale0: Float, on: (String, Float) -> Unit) {
        var unit = unit0; var scale = scale0
        col.addView(label(tr("Maßstab 1 : …  (1 = Originalgröße, 100 = Plan im Maßstab 1:100)")))
        val et = EditText(a).apply {
            setText(String.format(Locale.GERMANY, "%s", if (scale == scale.toInt().toFloat()) scale.toInt().toString() else scale.toString().replace('.', ',')))
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; minEms = 5
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { e?.toString()?.replace(',', '.')?.toFloatOrNull()?.takeIf { it > 0f }?.let { scale = it; on(unit, scale) } }
                override fun beforeTextChanged(x: CharSequence?, a1: Int, b: Int, c: Int) {}
                override fun onTextChanged(x: CharSequence?, a1: Int, b: Int, c: Int) {}
            })
        }
        col.addView(et)
        col.addView(label(tr("Einheit")))
        val cg = ChipGroup(a).apply { isSingleSelection = true }
        for (u in open.pdfreader.ultimate.core.Measure.UNITS) cg.addView(Chip(a).apply {
            text = u; isCheckable = true; isChecked = u == unit
            setOnClickListener { unit = u; on(unit, scale) }
        })
        col.addView(cg)
    }

    private fun toolOfShape(sh: Shape): Tool = open.pdfreader.ultimate.core.Measure.info(sh)?.let { when (it.first) { "dist" -> Tool.MEASURE_DIST; "perim" -> Tool.MEASURE_PERIM; else -> Tool.MEASURE_AREA } } ?: when (sh.kind) {
        ShapeKind.INK -> if (sh.highlighter) Tool.MARKER else Tool.PEN
        ShapeKind.RECT -> if (open.pdfreader.ultimate.core.ShapeData.spoiler(sh)) Tool.SPOILER else Tool.RECT; ShapeKind.ELLIPSE -> Tool.ELLIPSE; ShapeKind.LINE -> Tool.LINE; ShapeKind.ARROW -> Tool.ARROW
        ShapeKind.POLYGON -> Tool.POLYGON; ShapeKind.POLYLINE -> Tool.POLYLINE; ShapeKind.CLOUD -> Tool.CLOUD
        ShapeKind.FREETEXT -> if (sh.width == 0f && sh.fill == null) Tool.TEXT else Tool.TEXTBOX; ShapeKind.NOTE -> Tool.NOTE; ShapeKind.CARET -> Tool.CARET; ShapeKind.AREA -> Tool.SMART
        ShapeKind.IMAGE -> Tool.IMAGE; ShapeKind.STAMP -> Tool.STAMP; ShapeKind.SIGNATURE -> Tool.SIGNATURE; ShapeKind.REDACT -> Tool.REDACT
        ShapeKind.LINK -> Tool.LINK; ShapeKind.ATTACH -> Tool.ATTACH; ShapeKind.SOUND -> Tool.SOUND; ShapeKind.TEXT_LINK -> Tool.TEXT_LINK; ShapeKind.AUDIO_BTN -> Tool.AUDIO_BTN
    }

    private fun styleEditor(col: LinearLayout, initial: ToolStyle, feats: Set<F>, widthLabel: String = tr("Strichstärke"), perColor: Boolean = false, on: (ToolStyle) -> Unit) {
        var st = initial
        fun set(n: ToolStyle) { st = n; on(n) }
        val ink = (F.WIDTH in feats || F.TEXT in feats) && !perColor
        var opSlider: Slider? = null
        var opHint: TextView? = null
        var savedRow: ChipGroup? = null
        fun opText() = a.prefs.opacityFor(st.color)?.let { tr("Für {1} gespeichert: {2} %", Prefs.colorName(st.color), (it * 100).roundToInt()) } ?: tr("Für {1} ist noch keine Deckkraft gespeichert.", Prefs.colorName(st.color))
        if (F.COLOR in feats) { col.addView(label(if (F.TEXT in feats) tr("Rahmenfarbe") else tr("Farbe"))); col.addView(colorRow(st.color, ink = ink) { c ->
            if (c != null) {
                // V4: Deckkraft je Farbe
                val op = if (perColor) a.prefs.opacityFor(c) else null
                set(st.copy(color = c, opacity = op ?: st.opacity))
                if (op != null) opSlider?.value = ((op * 100f / 5f).roundToInt() * 5f).coerceIn(10f, 100f)
                opHint?.text = opText()
            }
        }) }
        if (F.OPACITY in feats) {
            col.addView(label(if (perColor) tr("Deckkraft (je Farbe einstellbar)") else tr("Deckkraft")))
            val sv = slider(10f, 100f, 5f, st.opacity * 100f, { "${it.toInt()} %" }) { set(st.copy(opacity = it / 100f)) }
            opSlider = sv.tag as Slider
            col.addView(sv)
            if (perColor) {
                opHint = hint(opText()); col.addView(opHint)
                val sg = ChipGroup(a); savedRow = sg
                fun fillSaved() {
                    sg.removeAllViews()
                    for ((c, op) in a.prefs.colorOpacities) sg.addView(Chip(a).apply {
                        text = "${(op * 100).roundToInt()} %"
                        chipIcon = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c or 0xFF000000.toInt()); setSize(dp(18f), dp(18f)) }
                        isCloseIconVisible = true
                        setOnCloseIconClickListener { a.prefs.setOpacityFor(c, null); fillSaved(); opHint?.text = opText() }
                        setOnClickListener { set(st.copy(color = c or 0xFF000000.toInt(), opacity = op)); opSlider?.value = ((op * 100f / 5f).roundToInt() * 5f).coerceIn(10f, 100f); opHint?.text = opText() }
                    })
                }
                col.addView(row(button(tr("Deckkraft für diese Farbe speichern")) {
                    a.prefs.setOpacityFor(st.color, st.opacity); fillSaved(); opHint?.text = opText()
                    Toast.makeText(a, tr("{1}: {2} % als Voreinstellung gespeichert", Prefs.colorName(st.color), (st.opacity * 100).roundToInt()), Toast.LENGTH_SHORT).show()
                }))
                fillSaved()
                col.addView(hint(tr("Gespeicherte Deckkraft je Farbe (antippen = verwenden, ✕ = entfernen). Gilt für neue Markierungen und beim Umfärben.")))
                col.addView(sg)
            }
        }
        if (F.WIDTH in feats) { col.addView(label(widthLabel)); col.addView(slider(0f, 24f, 0.25f, st.width, { if (it == 0f) "keine" else String.format(Locale.GERMANY, "%.2f pt", it).replace(",00", "") }) { set(st.copy(width = it)) }) }
        if (F.FILL in feats) { col.addView(label(if (F.TEXT in feats) tr("Hintergrund") else tr("Füllung"))); col.addView(colorRow(st.fill, allowNone = true, ink = F.TEXT in feats) { c -> set(st.copy(fill = c)) }) }
        if (F.TEXT in feats) {
            col.addView(label(tr("Schriftfarbe"))); col.addView(colorRow(st.textColor, ink = true) { c -> if (c != null) set(st.copy(textColor = c)) })
            col.addView(label(tr("Schriftgröße"))); col.addView(slider(6f, 72f, 1f, st.fontSize, { "${it.toInt()} pt" }) { set(st.copy(fontSize = it)) })
            col.addView(label(tr("Schriftart")))
            val fonts = ChipGroup(a).apply { isSingleSelection = true }
            fun fillFonts() {
                fonts.removeAllViews()
                for (n in Fonts.names(a)) fonts.addView(Chip(a).apply {
                    text = n.removeSuffix(".ttf").removeSuffix(".otf"); isCheckable = true; isChecked = n == st.font
                    typeface = Fonts.typeface(a, n)
                    setOnClickListener { set(st.copy(font = n)) }
                })
                fonts.addView(Chip(a).apply { text = tr("+ Schrift hinzufügen"); setOnClickListener {
                    a.fontPicked = { uri ->
                        val nm = a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Schrift.ttf"
                        val r = try { Fonts.import(a, uri, nm) } catch (e: Exception) { DebugLog.e("Schrift", e); null }
                        if (r == null) Toast.makeText(a, tr("Schrift konnte nicht übernommen werden (TTF/OTF erwartet)."), Toast.LENGTH_LONG).show()
                        else { set(st.copy(font = r)); fillFonts(); Toast.makeText(a, tr("Schrift „{1}“ hinzugefügt", r), Toast.LENGTH_SHORT).show() }
                    }
                    a.pickFont.launch(arrayOf("font/ttf", "font/otf", "font/sfnt", "application/x-font-ttf", "application/x-font-otf", "application/vnd.ms-opentype", "application/octet-stream"))
                } })
            }
            fillFonts()
            col.addView(fonts)
        }
    }

    /** V16: Stil-Blatt wie Xodo. */
    fun styleSheet(t: Tool) { if (a.xodo.has(t)) a.xodo.forTool(t) else legacyStyleSheet(t) }

    /** V16: Schrift (TTF/OTF) übernehmen. */
    fun importFont(done: (String) -> Unit) {
        a.fontPicked = { uri ->
            val nm = a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Schrift.ttf"
            val r = try { Fonts.import(a, uri, nm) } catch (e: Exception) { DebugLog.e("Schrift", e); null }
            if (r == null) Toast.makeText(a, tr("Schrift konnte nicht übernommen werden (TTF/OTF erwartet)."), Toast.LENGTH_LONG).show()
            else { done(r); Toast.makeText(a, tr("Schrift „{1}“ hinzugefügt", r), Toast.LENGTH_SHORT).show() }
        }
        a.pickFont.launch(arrayOf("font/ttf", "font/otf", "font/sfnt", "application/x-font-ttf", "application/x-font-otf", "application/vnd.ms-opentype", "application/octet-stream"))
    }

    /**
     * V16: Bisherige Zusatzfunktionen unter „Weitere Einstellungen“ im Xodo-Stilblatt:
     * benannte Vorlagen, Deckkraft je Farbe, Werkzeug des Stifts.
     */
    fun moreStyleOptions(t: Tool, isTool: Boolean, dismiss: () -> Unit): View? {
        if (!isTool) return null
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12f), 0, dp(12f), 0) }
        fun lbl(text: String) = Xo.text(a, text, 14f, Xo.TEXT2, medium = false, lines = 3).apply { setPadding(0, dp(10f), 0, dp(4f)) }
        fun btn(text: String, on: () -> Unit) = Xo.text(a, text, 15f, Xo.ACCENT).apply { setPadding(0, dp(10f), 0, dp(10f)); background = Xo.ripple(a); setOnClickListener { on() } }
        if (t != Tool.ERASER) {
            col.addView(lbl(tr("Vorlagen (antippen = verwenden, lange drücken = löschen)")))
            val pg = ChipGroup(a)
            fun fill() {
                pg.removeAllViews()
                for ((i, p) in a.styles.presets(t).withIndex()) pg.addView(Chip(a).apply {
                    text = p.name.ifBlank { tr("Vorlage {1}", i + 1) }
                    chipIcon = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.color or 0xFF000000.toInt()); setSize(dp(18f), dp(18f)) }
                    setOnClickListener { applyToolStyle(t, p); dismiss(); styleSheet(t) }
                    setOnLongClickListener { a.styles.savePresets(t, a.styles.presets(t).filterIndexed { j, _ -> j != i }); fill(); true }
                })
            }
            fill(); col.addView(pg)
            col.addView(btn(tr("Aktuellen Stil als Vorlage speichern")) {
                val et = EditText(a).apply { hint = tr("Name, z. B. „Fineliner rot“") }
                MaterialAlertDialogBuilder(a).setTitle(tr("Vorlage speichern")).setView(FrameLayout(a).apply { setPadding(dp(20f), 0, dp(20f), 0); addView(et) })
                    .setPositiveButton(tr("Speichern")) { _, _ -> a.styles.savePresets(t, a.styles.presets(t) + a.styles.get(t).copy(name = et.text.toString().trim())); fill() }
                    .setNegativeButton(tr("Abbrechen"), null).show()
            })
        }
        if (t.isText || t == Tool.MARKER || t == Tool.SMART) col.addView(btn(tr("Deckkraft für diese Farbe speichern")) {
            val st = a.styles.get(t); a.prefs.setOpacityFor(st.color, st.opacity)
            Toast.makeText(a, tr("{1}: {2} % gespeichert – gilt für neue Markierungen und beim Umfärben", Prefs.colorName(st.color), (st.opacity * 100).roundToInt()), Toast.LENGTH_LONG).show()
        })
        col.addView(btn(if (a.prefs.defaultPenTool == t.name) tr("✓ Werkzeug des Stifts") else tr("Als Werkzeug des Stifts festlegen")) {
            a.prefs.defaultPenTool = t.name; a.updateUi(); Toast.makeText(a, tr("Standardwerkzeug: {1}", t.label), Toast.LENGTH_SHORT).show(); dismiss()
        })
        return col
    }

    /** Bisheriges Stil-Blatt (für Werkzeuge ohne Xodo-Gegenstück). */
    fun legacyStyleSheet(t: Tool) {
        val col = column()
        col.addView(title(t.label))
        val feats = featuresOf(t)
        var sh: BottomSheetDialog? = null
        // Vorlagen
        val presets = a.styles.presets(t)
        val pg = ChipGroup(a)
        fun fillPresets() {
            pg.removeAllViews()
            for ((i, p) in a.styles.presets(t).withIndex()) pg.addView(Chip(a).apply {
                text = p.name.ifBlank { tr("Vorlage {1}", i + 1) }
                chipIcon = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.color or 0xFF000000.toInt()); setSize(dp(18f), dp(18f)) }
                setOnClickListener { applyToolStyle(t, p); sh?.dismiss(); styleSheet(t) }
                setOnLongClickListener {
                    MaterialAlertDialogBuilder(a).setTitle(tr("Vorlage „{1}“ löschen?", text)).setPositiveButton(tr("Löschen")) { _, _ ->
                        a.styles.savePresets(t, a.styles.presets(t).filterIndexed { j, _ -> j != i }); fillPresets() }.setNegativeButton(tr("Abbrechen"), null).show(); true
                }
            })
        }
        if (presets.isNotEmpty() || t != Tool.ERASER) { col.addView(label(tr("Vorlagen (antippen = verwenden, lange drücken = löschen)"))); fillPresets(); col.addView(pg) }
        styleEditor(col, a.styles.get(t), feats, if (t == Tool.ERASER) tr("Radiergröße") else tr("Strichstärke"), perColor = t.isText || t == Tool.MARKER) { n -> applyToolStyle(t, n) }
        if (t.measure != null) measureEditor(col, a.prefs.measureUnit, a.prefs.measureScale) { u, sc -> a.prefs.measureUnit = u; a.prefs.measureScale = sc }
        col.addView(label(""))
        if (t != Tool.ERASER) col.addView(button(tr("Aktuellen Stil als Vorlage speichern")) {
            val et = EditText(a).apply { hint = tr("Name, z. B. „Fineliner rot“") }
            MaterialAlertDialogBuilder(a).setTitle(tr("Vorlage speichern")).setView(FrameLayout(a).apply { setPadding(dp(20f), 0, dp(20f), 0); addView(et) })
                .setPositiveButton(tr("Speichern")) { _, _ ->
                    val n = a.styles.get(t).copy(name = et.text.toString().trim())
                    a.styles.savePresets(t, a.styles.presets(t) + n); fillPresets()
                }.setNegativeButton(tr("Abbrechen"), null).show()
        })
        col.addView(button(if (a.prefs.defaultPenTool == t.name) tr("✓ Werkzeug des Stifts") else tr("Als Werkzeug des Stifts festlegen")) {
            a.prefs.defaultPenTool = t.name; a.updateUi(); Toast.makeText(a, tr("Standardwerkzeug: {1}", t.label), Toast.LENGTH_SHORT).show(); sh?.dismiss()
        })
        sh = sheet(col)
    }

    internal fun applyToolStyle(t: Tool, st: ToolStyle) {
        a.styles.set(t, st)
        if (t.isText) a.syncTextTool(t)
        a.buildToolRow(); a.updateUi()
    }

    /** Stil einer vorhandenen Form ändern (V16: Xodo-Stilblatt). */
    fun shapeStyleSheet(sh0: Shape) { a.xodo.forShape(sh0) }

    fun legacyShapeStyleSheet(sh0: Shape) {
        val s = a.session ?: return
        val t = toolOfShape(sh0)
        val col = column()
        col.addView(title(tr("{1} – Stil", open.pdfreader.ultimate.core.ShapeData.label(sh0))))
        val feats = if (sh0.kind == ShapeKind.AREA) setOf(F.COLOR, F.OPACITY) else featuresOf(t)
        val init = ToolStyle(sh0.color, sh0.opacity, sh0.width, sh0.fill, sh0.font, sh0.fontSize, sh0.textColor)
        styleEditor(col, init, feats, perColor = sh0.kind == ShapeKind.AREA || (sh0.kind == ShapeKind.INK && sh0.highlighter)) { n ->
            val cur = s.shape(sh0.id) ?: return@styleEditor
            val upd = cur.copy(color = n.color, opacity = n.opacity, width = n.width, fill = n.fill, font = n.font, fontSize = n.fontSize, textColor = n.textColor)
            s.updateShape(cur, upd)
            a.rememberShapeStyle(upd)
            a.pages.invalidate()
        }
        open.pdfreader.ultimate.core.Measure.info(sh0)?.let { (k, u0, sc0) ->
            measureEditor(col, u0, sc0) { u, sc ->
                val cur = s.shape(sh0.id) ?: return@measureEditor
                s.updateShape(cur, cur.copy(data = open.pdfreader.ultimate.core.Measure.data(k, u, sc)))
                a.pages.invalidate()
            }
        }
        col.addView(label(""))
        col.addView(button(tr("Diesen Stil für das Werkzeug „{1}“ übernehmen", t.label)) {
            val cur = s.shape(sh0.id) ?: return@button
            a.styles.set(t, ToolStyle(cur.color, cur.opacity, cur.width, cur.fill, cur.font, cur.fontSize, cur.textColor)); a.buildToolRow(); a.updateUi()
            Toast.makeText(a, tr("Übernommen"), Toast.LENGTH_SHORT).show()
        })
        sheet(col).setOnDismissListener { a.showShapeBar() }
    }

    // ================================================================== Text, Kommentar, Position

    /** Text eines Textfelds / einer Notiz / eines Einfügehinweises oder Kommentar einer Form. */
    /**
     * V36: [inline] – Text direkt auf der Seite schreiben (null = Einstellung „Text einfügen“); [remember] – Umschalten
     * zwischen Karte und Seite merkt sich den Modus von „Text einfügen“ (nicht beim Werkzeug „Text direkt einfügen“).
     */
    fun textDialog(sh: Shape, isNew: Boolean, inline: Boolean? = null, initial: String? = null, remember: Boolean = true) {
        val s = a.session ?: return
        val canInline = InlineText.capable(sh)
        if (canInline && (inline ?: a.prefs.textInline) && a.inlineText.start(sh, isNew, initial ?: sh.text, remember)) return
        // V16: Texteingabe als Karte wie Xodo
        val title = when (sh.kind) {
            ShapeKind.CARET -> if (sh.irt != null) tr("Ersetzen durch") else tr("Einzufügender Text")
            ShapeKind.REDACT -> tr("Ersatztext auf der geschwärzten Fläche (optional)")
            ShapeKind.NOTE, ShapeKind.FREETEXT -> null
            else -> if (open.pdfreader.ultimate.core.ShapeData.spoiler(sh)) tr("Lösung (Spoiler)") else tr("Kommentar zu {1}", sh.kind.label)
        }
        val spoiler = open.pdfreader.ultimate.core.ShapeData.spoiler(sh)
        val icon: android.graphics.drawable.Drawable? = when (sh.kind) {
            ShapeKind.NOTE -> ToolGlyph(Tool.NOTE, sh.color, Xo.TEXT, a, open.pdfreader.ultimate.core.ShapeData.noteIcon(sh))
            ShapeKind.FREETEXT -> LineIcon(a, Ic.PALETTE, Xo.TEXT, 22f)
            else -> null
        }
        fun dropIfEmpty() {
            if (isNew && (sh.kind == ShapeKind.FREETEXT || sh.kind == ShapeKind.NOTE || spoiler)) s.shape(sh.id)?.let { if (it.text.isBlank()) { s.deleteShape(it); a.clearPageSelection() } }
        }
        // V17 (Xodo): Kommentar zu Formen, Stempeln, Ausfüllzeichen ohne Titel, Hinweis „Hier eine Notiz schreiben …“
        val comment = title != null && I18n.matches(title, "Kommentar zu {1}")
        TextCard.show(a, initial ?: sh.text, title = if (comment) null else title, icon = icon,
            toPage = if (!canInline) null else { txt ->
                if (remember) a.prefs.textInline = true
                val cur = s.shape(sh.id) ?: sh
                if (!a.inlineText.start(cur, isNew, txt, remember)) textDialog(cur, isNew, inline = false, initial = txt, remember = remember)
            },
            hint = if (spoiler) tr("Lösung eingeben – erscheint beim Antippen des Spoilers") else if (comment) tr("Hier eine Notiz schreiben …") else tr("Schreiben Sie hier etwas Text …"),
            font = if (sh.kind == ShapeKind.FREETEXT) Fonts.typeface(a, sh.font) else null,
            onIcon = { txt -> s.shape(sh.id)?.let { cur -> val n = cur.copy(text = txt); s.updateShape(cur, n); a.selectShape(n); shapeStyleSheet(n) } },
            onSave = { txt ->
                val cur = s.shape(sh.id) ?: return@show
                if (isNew && txt.isBlank() && (sh.kind == ShapeKind.FREETEXT || sh.kind == ShapeKind.NOTE || spoiler)) { s.deleteShape(cur); a.clearPageSelection(); return@show }
                var n = cur.copy(text = txt)
                // V17: einzeilige Felder (Zeichenabstand, Datum) wachsen mit dem Text
                if (cur.kind == ShapeKind.FREETEXT && (open.pdfreader.ultimate.core.ShapeData.spacing(cur) != null || open.pdfreader.ultimate.core.ShapeData.dateFormat(cur) != null))
                    n = DateFormats.fitBox(a, n)
                else if (cur.kind == ShapeKind.FREETEXT && isNew && txt.isNotBlank()) n = fitTextBox(n)
                s.updateShape(cur, n)
                // V34: neuer Spoiler – gleich den nächsten aufziehen können (keine Bearbeitungsauswahl)
                if (spoiler && isNew) a.clearPageSelection() else a.selectShape(n)
            },
            onCancel = { dropIfEmpty() })
    }

    /** Neues Textfeld an den Text anpassen (Höhe wachsen lassen). */
    internal fun fitTextBox(sh: Shape): Shape {
        val b = sh.bounds()
        val p = android.graphics.Paint().apply { textSize = sh.fontSize; typeface = Fonts.typeface(a, sh.font) }
        val w = b[2] - b[0] - 4f - sh.width * 2
        var lines = 0
        for (para in sh.text.split('\n')) {
            var line = ""; var n = 1
            for (word in para.split(' ')) { val t = if (line.isEmpty()) word else "$line $word"; if (p.measureText(t) > w && line.isNotEmpty()) { n++; line = word } else line = t }
            lines += n
        }
        val need = lines * sh.fontSize * 1.2f + 6f + sh.width * 2
        return if (need > b[3] - b[1]) sh.copy(pts = listOf(floatArrayOf(b[0], b[3] - need, b[2], b[3]))) else sh
    }

    /** Präzise Position und Größe (in mm, Ursprung links oben) + Pfeiltasten. */
    fun positionDialog(sh0: Shape) {
        val s = a.session ?: return
        val box = s.pageBoxes[sh0.page]
        val mm = 25.4f / 72f
        val col = column()
        val line = sh0.kind == ShapeKind.LINE || sh0.kind == ShapeKind.ARROW
        fun disp(x: Float, y: Float) = box.toDisplay(x, y)
        val fields = ArrayList<EditText>()
        fun field(lbl: String, v: Float): EditText {
            val et = EditText(a).apply { setText(String.format(Locale.GERMANY, "%.1f", v * mm)); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED; minEms = 4 }
            val l = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(TextView(a).apply { text = lbl }); addView(et) }
            fields.add(et); return et.also { it.tag = l }
        }
        val b = sh0.bounds()
        val vals: List<Pair<String, Float>> = if (line) {
            val p = sh0.pts[0]; val d1 = disp(p[0], p[1]); val d2 = disp(p[2], p[3])
            listOf("X1" to d1[0], "Y1" to d1[1], "X2" to d2[0], "Y2" to d2[1])
        } else {
            val d1 = disp(b[0], b[1]); val d2 = disp(b[2], b[3])
            listOf(tr("Links") to min(d1[0], d2[0]), tr("Oben") to min(d1[1], d2[1]), tr("Breite") to abs(d2[0] - d1[0]), tr("Höhe") to abs(d2[1] - d1[1]))
        }
        col.addView(hint(tr("Maße in Millimetern, gemessen von der linken oberen Seitenecke (Seite {1}: {2}).", sh0.page + 1, String.format(Locale.GERMANY, "%.0f × %.0f mm", box.dispW * mm, box.dispH * mm))))
        val ets = vals.map { (l, v) -> field(l, v) }
        col.addView(row(ets[0].tag as View, ets[1].tag as View)); col.addView(row(ets[2].tag as View, ets[3].tag as View))
        val keep = CheckBox(a).apply { text = tr("Seitenverhältnis beibehalten"); isChecked = sh0.kind == ShapeKind.INK || sh0.kind == ShapeKind.NOTE; visibility = if (line) View.GONE else View.VISIBLE }
        col.addView(keep)
        col.addView(label(tr("Verschieben (Schritt 0,5 mm; lange drücken = 5 mm)")))
        fun nudge(dx: Float, dy: Float) {
            val cur = s.shape(sh0.id) ?: return
            val u0 = box.toUser(0f, 0f); val u1 = box.toUser(dx, dy)
            s.updateShape(cur, cur.translate(u1[0] - u0[0], u1[1] - u0[1]))
            a.pages.invalidate()
            for ((i, et) in ets.withIndex()) if (line || i < 2) {
                val delta = if (i % 2 == 0) dx else dy
                val v = (et.text.toString().replace(',', '.').toFloatOrNull() ?: 0f) + delta * mm
                et.setText(String.format(Locale.GERMANY, "%.1f", v))
            }
        }
        val step = 0.5f / mm
        fun nb(t: String, dx: Float, dy: Float) = button(t) { nudge(dx * step, dy * step) }.apply { setOnLongClickListener { nudge(dx * step * 10, dy * step * 10); true } }
        col.addView(row(nb("←", -1f, 0f), nb("↑", 0f, -1f), nb("↓", 0f, 1f), nb("→", 1f, 0f)))
        MaterialAlertDialogBuilder(a).setTitle(tr("{1} – Position", sh0.kind.label)).setView(ScrollView(a).apply { addView(col) })
            .setPositiveButton(tr("Übernehmen")) { _, _ ->
                val cur = s.shape(sh0.id) ?: return@setPositiveButton
                val v = ets.map { (it.text.toString().replace(',', '.').toFloatOrNull() ?: 0f) / mm }
                val n = if (line) {
                    val u1 = box.toUser(v[0], v[1]); val u2 = box.toUser(v[2], v[3])
                    cur.copy(pts = listOf(floatArrayOf(u1[0], u1[1], u2[0], u2[1])))
                } else {
                    var w = max(1f, v[2]); var h = max(1f, v[3])
                    val cb = cur.bounds(); val c1 = disp(cb[0], cb[1]); val c2 = disp(cb[2], cb[3])
                    val ow = abs(c2[0] - c1[0]); val oh = abs(c2[1] - c1[1])
                    if (keep.isChecked && ow > 0.01f && oh > 0.01f) {
                        val ratio = ow / oh
                        if (abs(w - ow) >= abs(h - oh)) h = w / ratio else w = h * ratio
                    }
                    val u1 = box.toUser(v[0], v[1]); val u2 = box.toUser(v[0] + w, v[1] + h)
                    val nb = Shape.normRect(u1[0], u1[1], u2[0], u2[1])
                    if (cb[2] - cb[0] < 1e-3f || cb[3] - cb[1] < 1e-3f) cur.translate(nb[0] - cb[0], nb[1] - cb[1]) else cur.mapBounds(cb, nb)
                }
                s.updateShape(cur, n)
                a.selectShape(n)
            }.setNegativeButton(tr("Schließen")) { _, _ -> a.showShapeBar() }.show()
    }

    /** Einfüge- bzw. Ersetzungshinweis für markierten Text. */
    fun caretDialog(sp: Span, replace: Boolean) {
        val s = a.session ?: return
        val orig = s.rd.text.substring(sp.start, sp.end)
        TextCard.show(a, "", title = if (replace) tr("„{1}“ ersetzen durch …", orig.take(40)) else tr("Text einfügen (nach „{1}“)", orig.takeLast(30)),
            icon = ToolGlyph(Tool.CARET, a.styles.get(Tool.CARET).color, Xo.TEXT, a), onSave = { raw ->
                val txt = raw.trim()
                var irt: String? = null
                if (replace) {
                    val m = createMark(sp, MarkType.STRIKEOUT, a.styles.get(Tool.CARET).color) ?: return@show
                    irt = m.id
                }
                val off = sp.end
                val page = s.rd.pageAt(max(0, off - 1))
                val pos = a.pages.caretPos(page, off) ?: Geometry.quads(s.rd, max(0, off - 1), off)[page]?.firstOrNull()?.let { q -> floatArrayOf(q[2], q[5], q[1] - q[5]) } ?: return@show
                val now = System.currentTimeMillis()
                val st = a.styles.get(Tool.CARET)
                val c = Shape(PageView.newId(), ShapeKind.CARET, page, listOf(floatArrayOf(pos[0] - pos[2] * 0.35f, pos[1] - pos[2] * 0.25f, pos[0] + pos[2] * 0.35f, pos[1] + pos[2] * 0.45f)),
                    st.color, opacity = 1f, text = txt, author = a.prefs.author, created = now, modified = now, irt = irt)
                s.addShape(c)
                a.clearAllSelections()
                a.readerNotice(anchor, if (replace) tr("Ersetzungshinweis gesetzt") else tr("Einfügehinweis gesetzt")) {
                    setAction(tr("Rückgängig")) { s.undo(); if (replace) s.undo() }
                }
            })
    }

    /** Markierung mit bestimmter Art/Farbe anlegen, ohne das aktuelle Werkzeug zu ändern. */
    fun createMark(sp: Span, type: MarkType, color: Int): Mark? {
        val s = a.session ?: return null
        val p = a.prefs
        val ot = p.toolType; val oc = p.toolColor
        p.toolType = type; p.toolColor = color
        val m = try { s.createFromDrag(sp.start, sp.end) } finally { p.toolType = ot; p.toolColor = oc }
        return m
    }

    fun typeMenu(m: Mark, anchorView: View) {
        val s = a.session ?: return
        val pm = PopupMenu(a, anchorView, Gravity.CENTER)
        val types = listOf(MarkType.HIGHLIGHT, MarkType.UNDERLINE, MarkType.STRIKEOUT, MarkType.SQUIGGLY)
        types.forEachIndexed { i, t -> pm.menu.add(0, i, i, (if (t == m.type) "✓ " else "") + t.label()) }
        pm.setOnMenuItemClickListener { it ->
            val cur = s.marks.firstOrNull { x -> x.id == m.id } ?: return@setOnMenuItemClickListener true
            s.update(cur, cur.copy(type = types[it.itemId])); a.showMarkBarPage(); true
        }
        pm.show()
    }

    // ================================================================== Markierung (Notiz, Farbe, Art)

    private fun typeButton(t: MarkType) = when (t) {
        MarkType.UNDERLINE, MarkType.SQUIGGLY -> R.id.typeUnderline
        MarkType.STRIKEOUT -> R.id.typeStrike
        else -> R.id.typeHighlight
    }

    private fun typeOf(id: Int) = when (id) {
        R.id.typeUnderline -> MarkType.UNDERLINE
        R.id.typeStrike -> MarkType.STRIKEOUT
        else -> MarkType.HIGHLIGHT
    }

    fun markSheet(mark: Mark) {
        val session = a.session ?: return
        fun latest() = session.marks.firstOrNull { it.id == mark.id }
        fun textOf(m: Mark) = if (m.noteAuto) {
            if (a.prefs.copyToNote) MarkText.of(session.rd, m).trim() else ""
        } else m.note

        fun edit(m: Mark) {
            val input = TextInputEditText(a).apply {
                id = R.id.note
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                gravity = Gravity.TOP or Gravity.START
                minLines = 7
                maxLines = 12
                hint = tr("Notiz")
                setText(textOf(m))
                setSelection(text?.length ?: 0)
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                setBackgroundColor(Xo.SEL)
            }
            val dialog = MaterialAlertDialogBuilder(a).setView(FrameLayout(a).apply {
                setPadding(dp(14f), dp(14f), dp(14f), 0)
                addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }).setNegativeButton(tr("Abbrechen"), null).setPositiveButton(tr("Speichern")) { _, _ ->
                latest()?.let { current ->
                    val next = input.text.toString().trimEnd()
                    if (next != textOf(current)) session.update(current, current.copy(note = next, noteAuto = false))
                }
            }.create()
            input.requestFocus()
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            dialog.show()
        }

        val current = latest() ?: return
        val text = textOf(current)
        if (text.isBlank()) { edit(current); return }
        lateinit var preview: androidx.appcompat.app.AlertDialog
        val body = Xo.text(a, text, 17f, lines = 0).apply {
            minHeight = dp(155f)
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            setBackgroundColor(Xo.SEL)
            setOnClickListener { preview.dismiss(); latest()?.let(::edit) }
            tooltipText = tr("Notiz bearbeiten")
            contentDescription = tr("Notiz bearbeiten")
        }
        preview = MaterialAlertDialogBuilder(a).setView(android.widget.ScrollView(a).apply {
            addView(body)
            setPadding(dp(14f), dp(14f), dp(14f), 0)
        }).setNeutralButton(tr("Löschen")) { _, _ ->
            latest()?.let { session.update(it, it.copy(note = "", noteAuto = false)) }
        }.setPositiveButton(tr("Schließen"), null).show()
        preview.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setTextColor(Xo.RED)
    }

    // ================================================================== Alle Anmerkungen (Liste, Filter, Mehrfachauswahl)

    private data class Row(val id: String, val page: Int, val y: Float, val x: Float, val color: Int, val kind: String, val text: String,
                           val note: String, val author: String, val mark: Mark?, val shape: Shape?)

    fun marksDialog() {
        val s = a.session ?: return
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        val v = a.layoutInflater.inflate(R.layout.dialog_marks, null).also { I18n.apply(it) }
        dlg.setContentView(v)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val tb = v.findViewById<MaterialToolbar>(R.id.marksToolbar)
        val list = v.findViewById<RecyclerView>(R.id.marksList)
        val empty = v.findViewById<TextView>(R.id.marksEmpty)
        list.layoutManager = LinearLayoutManager(a)
        var fType: String? = null; var fColor: Int? = null; var fAuthor: String? = null
        val picked = LinkedHashSet<String>()

        fun rows(): List<Row> {
            val out = ArrayList<Row>()
            for (m in s.marks) {
                val q = Geometry.quads(s.rd, m.start, m.end).entries.firstOrNull()
                out.add(Row(m.id, q?.key ?: s.rd.pageAt(m.start), q?.value?.firstOrNull()?.get(1) ?: 0f, q?.value?.firstOrNull()?.get(0) ?: 0f, m.color, m.type.label(),
                    MarkText.of(s.rd, m), if (!m.noteAuto) m.note else "", m.author, m, null))
            }
            for (sh in s.shapes) {
                val b = sh.bounds()
                val spoiler = open.pdfreader.ultimate.core.ShapeData.spoiler(sh)
                val txt = when {
                    spoiler -> open.pdfreader.ultimate.core.ShapeData.HIDDEN
                    else -> when (sh.kind) {
                    ShapeKind.AREA -> tr("(Bereich auf Seite {1})", sh.page + 1)
                    ShapeKind.INK -> "(${sh.pts.size} ${if (sh.pts.size == 1) tr("Strich") else tr("Striche")})"
                    else -> sh.text.ifBlank { "(${sh.kind.label})" }
                    }
                }
                out.add(Row(sh.id, sh.page, b[3], b[0], sh.color, open.pdfreader.ultimate.core.ShapeData.label(sh), txt,
                    if (spoiler || sh.kind == ShapeKind.FREETEXT || sh.kind == ShapeKind.NOTE || sh.kind == ShapeKind.CARET) "" else sh.text, sh.author, null, sh))
            }
            out.sortWith(compareBy<Row>({ it.page }, { -it.y }, { it.x }))
            return out
        }

        lateinit var build: () -> Unit
        fun chips(group: ChipGroup, items: List<Pair<String, Any?>>, sel: Any?, colorOf: (Any?) -> Int?, on: (Any?) -> Unit) {
            group.removeAllViews()
            if (items.size <= 2) { (group.parent as View).visibility = View.GONE; return }
            (group.parent as View).visibility = View.VISIBLE
            for ((lbl, key) in items) group.addView(Chip(a).apply {
                text = lbl; isCheckable = true; isChecked = key == sel
                colorOf(key)?.let { c -> chipIcon = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c or 0xFF000000.toInt()); setSize(40, 40) } }
                setOnClickListener { on(key); build() }
            })
        }

        build = {
            val all = rows()
            val shown = all.filter { (fType == null || it.kind == fType) && (fColor == null || (it.color and 0xFFFFFF) == fColor) && (fAuthor == null || it.author.ifBlank { "–" } == fAuthor) }
            picked.retainAll(all.map { it.id }.toSet())
            tb.title = if (picked.isNotEmpty()) tr("{1} ausgewählt", picked.size) else tr("Anmerkungen ({1})", all.size)
            tb.menu.clear()
            if (picked.isNotEmpty()) {
                tb.menu.add(0, 1, 0, tr("Alle sichtbaren auswählen"))
                tb.menu.add(0, 2, 1, tr("Löschen")).setIcon(R.drawable.ic_delete).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
                tb.menu.add(0, 3, 2, tr("Auswahl aufheben"))
            } else {
                tb.menu.add(0, 4, 0, tr("Mehrere auswählen"))
                tb.menu.add(0, 5, 1, tr("Alle Anmerkungen entfernen …"))
            }
            tb.setOnMenuItemClickListener { mi ->
                when (mi.itemId) {
                    1 -> { picked.addAll(shown.map { it.id }); build() }
                    2 -> MaterialAlertDialogBuilder(a).setTitle(tr("{1} Anmerkung(en) löschen?", picked.size)).setPositiveButton(tr("Löschen")) { _, _ ->
                        val n = picked.size; s.deleteMany(picked.toList()); picked.clear(); build()
                        a.readerNotice(list, tr("{1} gelöscht", n), 5000) { setAction(tr("Rückgängig")) { s.undo(); build() } }
                    }.setNegativeButton(tr("Abbrechen"), null).show()
                    3 -> { picked.clear(); build() }
                    4 -> { shown.firstOrNull()?.let { picked.add(it.id) }; build(); Toast.makeText(a, tr("Einträge antippen zum Auswählen"), Toast.LENGTH_SHORT).show() }
                    5 -> { dlg.dismiss(); clearAllDialog() }
                }
                true
            }
            tb.navigationIcon = a.getDrawable(R.drawable.ic_close)
            tb.setNavigationOnClickListener { if (picked.isNotEmpty()) { picked.clear(); build() } else dlg.dismiss() }
            chips(v.findViewById(R.id.filterType), listOf(tr("Alle Arten") to null) + all.groupingBy { it.kind }.eachCount().map { "${it.key} (${it.value})" to it.key }, fType, { null }) { fType = it as String? }
            chips(v.findViewById(R.id.filterChips), listOf(tr("Alle Farben") to null) + all.groupingBy { it.color and 0xFFFFFF }.eachCount().map { "${Prefs.colorName(it.key)} (${it.value})" to it.key }, fColor, { it as Int? }) { fColor = it as Int? }
            chips(v.findViewById(R.id.filterAuthor), listOf(tr("Alle Autoren") to null) + all.groupingBy { it.author.ifBlank { "–" } }.eachCount().map { "${it.key} (${it.value})" to it.key }, fAuthor, { null }) { fAuthor = it as String? }
            empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
            val items = ArrayList<Any>()
            var lastPage = -1
            for (r in shown) { if (r.page != lastPage) { items.add(tr("Seite {1}", r.page + 1)); lastPage = r.page }; items.add(r) }
            val sel = MaterialColors.getColor(list, com.google.android.material.R.attr.colorSecondaryContainer)
            list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemViewType(position: Int) = if (items[position] is String) 0 else 1
                override fun getItemCount() = items.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
                    LayoutInflater.from(parent.context).inflate(if (viewType == 0) R.layout.item_header else R.layout.item_mark, parent, false)) {}
                override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
                    val it = items[position]
                    if (it is String) { (h.itemView as TextView).text = it; return }
                    val r = it as Row
                    h.itemView.findViewById<View>(R.id.bar).setBackgroundColor(r.color or 0xFF000000.toInt())
                    h.itemView.findViewById<TextView>(R.id.text).text = r.text
                    val note = if (r.note.isNotBlank()) tr(" · Kommentar: {1}", r.note) else ""
                    h.itemView.findViewById<TextView>(R.id.meta).text = "${r.kind}${if (r.author.isNotBlank()) " · ${r.author}" else ""}$note"
                    if (r.id in picked) h.itemView.setBackgroundColor(sel) else h.itemView.setBackgroundResource(android.R.color.transparent)
                    h.itemView.setOnClickListener {
                        if (picked.isNotEmpty()) { if (!picked.add(r.id)) picked.remove(r.id); build(); return@setOnClickListener }
                        dlg.dismiss(); goTo(r)
                    }
                    h.itemView.setOnLongClickListener { if (!picked.add(r.id)) picked.remove(r.id); build(); true }
                }
            }
        }
        build()
        v.findViewById<View>(R.id.btnExport).setOnClickListener { dlg.dismiss(); exportDialog() }
        dlg.show()
    }

    /** V5: Sprung zu einer Markierung bzw. Form (Seitenleiste „Anmerkungen“). */
    fun goToMark(m: Mark) {
        val s = a.session ?: return
        val q = Geometry.quads(s.rd, m.start, m.end).entries.firstOrNull()
        goTo(Row(m.id, q?.key ?: s.rd.pageAt(m.start), 0f, 0f, m.color, "", "", "", "", m, null))
    }

    fun goToShape(sh: Shape) = goTo(Row(sh.id, sh.page, 0f, 0f, sh.color, "", "", "", "", null, sh))

    fun editTextPublic(ttl: String, value: String, on: (String) -> Unit) = editText(ttl, value, on)

    private fun goTo(r: Row) {
        r.mark?.let { m ->
            if (a.pageMode) { Geometry.quads(a.session!!.rd, m.start, m.end)[r.page]?.firstOrNull()?.let { q -> a.pages.scrollToUser(r.page, q[0], q[1]) }; a.pages.post { a.selectPageMark(m) } }
            else { a.scrollToMark(m); a.reader.postDelayed({ if (a.prefs.handleMode) a.selection.select(m) }, 300) }
        }
        r.shape?.let { sh ->
            if (!a.pageMode) a.setPageMode(true)
            a.pages.post { val b = sh.bounds(); a.pages.scrollToUser(sh.page, b[0], b[3]); a.pages.post { a.selectShape(sh) } }
        }
    }

    fun clearAllDialog() {
        val s = a.session ?: return
        val n = s.marks.size + s.shapes.size
        if (n == 0) { snack(tr("Keine Anmerkungen vorhanden.")).show(); return }
        MaterialAlertDialogBuilder(a).setTitle(tr("Alle {1} Anmerkungen entfernen?", n))
            .setMessage(tr("Entfernt alle Markierungen, Zeichnungen, Formen, Textfelder und Notizen dieses Dokuments (auch aus der PDF). Kann mit „Rückgängig“ zurückgeholt werden, solange das Dokument geöffnet ist."))
            .setPositiveButton(tr("Alle entfernen")) { _, _ ->
                s.clearAll(); a.clearAllSelections()
                a.readerNotice(anchor, tr("{1} Anmerkungen entfernt", n), 6000) { setAction(tr("Rückgängig")) { s.undo() } }
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    // ================================================================== Ansicht

    fun viewSheet() {
        val s = a.session ?: return
        val col = column()
        col.addView(title(tr("Ansicht")))
        var sheetRef: BottomSheetDialog? = null
        col.addView(toggle(listOf(tr("Lesemodus (Reflow)"), tr("Seitenansicht")), if (a.pageMode) 1 else 0) { i ->
            if (i == 0 && s.reflowReady && s.rd.length == 0) { Toast.makeText(a, tr("Keine Textebene – Lesemodus nicht möglich."), Toast.LENGTH_SHORT).show(); return@toggle }
            a.setPageMode(i == 1); sheetRef?.dismiss(); a.reader.postDelayed({ viewSheet() }, 250)
        })
        if (a.pageMode) {
            var c = a.pages.cfg
            fun upd(n: PageView.Cfg) { c = n; a.applyCfg(n) }
            col.addView(label(tr("Seiten")))
            col.addView(toggle(listOf(tr("Einzelseite"), tr("Doppelseite"), tr("Doppel + Titel")), c.spread - 1) { upd(c.copy(spread = it + 1)) })
            col.addView(label(tr("Blättern")))
            col.addView(toggle(listOf(tr("Fortlaufend"), tr("Seitenweise")), if (c.continuous) 0 else 1) { upd(c.copy(continuous = it == 0)) })
            col.addView(label(tr("Richtung")))
            col.addView(toggle(listOf(tr("Vertikal"), tr("Horizontal")), if (c.horizontal) 1 else 0) { upd(c.copy(horizontal = it == 1)) })
            col.addView(switch(tr("Leserichtung rechts nach links (RTL)"), c.rtl) { upd(c.copy(rtl = it)) })
            col.addView(label(tr("Einpassen")))
            col.addView(toggle(listOf(tr("Breite"), tr("Höhe"), tr("Ganze Seite")), c.fit) { upd(c.copy(fit = it)); a.pages.resetZoom() })
            col.addView(switch(tr("Zoom beim Seitenwechsel beibehalten"), c.keepZoom) { upd(c.copy(keepZoom = it)) })
            col.addView(label(tr("Zoom")))
            col.addView(row(button("−") { a.pages.zoomBy(1 / 1.25f) }, button("100 %") { a.pages.resetZoom() }, button("+") { a.pages.zoomBy(1.25f) }))
            col.addView(switch(tr("Tippen an den Rand blättert um"), a.prefs.tapTurn) { a.prefs.sp.edit().putBoolean("tap_turn", it).apply() })
            if (s.layers.isNotEmpty()) col.addView(button(tr("Ebenen ({1}) …", s.layers.size)) { sheetRef?.dismiss(); layersDialog() })
        } else {
            col.addView(label(tr("Schriftgröße")))
            col.addView(slider(10f, 48f, 1f, a.prefs.textSizeSp, { "${it.toInt()} sp" }) { a.prefs.textSizeSp = it; a.applyStyle(true) })
            // V42: Bilder im Lesemodus – anzeigen und Größe
            col.addView(label(tr("Bilder")))
            val sizes = ReaderImages.Size.entries
            val cur = ReaderImages.Size.of(a.prefs.readerImageSize)
            val pct = slider(10f, 400f, 10f, a.prefs.readerImagePercent.toFloat(), { "${it.toInt()} %" }) {
                a.prefs.sp.edit().putInt("reader_image_percent", it.toInt()).apply(); a.applyStyle(true)
            }.apply { visibility = if (a.prefs.readerImages && cur == ReaderImages.Size.PERCENT) View.VISIBLE else View.GONE }
            val sizeRow = toggle(sizes.map { it.label }, sizes.indexOf(cur)) { i ->
                a.prefs.sp.edit().putString("reader_image_size", sizes[i].key).apply()
                pct.visibility = if (sizes[i] == ReaderImages.Size.PERCENT) View.VISIBLE else View.GONE
                a.applyStyle(true)
            }.apply { visibility = if (a.prefs.readerImages) View.VISIBLE else View.GONE }
            col.addView(switch(tr("Bilder anzeigen"), a.prefs.readerImages) {
                a.prefs.sp.edit().putBoolean("reader_images", it).apply()
                sizeRow.visibility = if (it) View.VISIBLE else View.GONE
                pct.visibility = if (it && ReaderImages.Size.of(a.prefs.readerImageSize) == ReaderImages.Size.PERCENT) View.VISIBLE else View.GONE
                a.applyStyle(true)
            })
            col.addView(sizeRow)
            col.addView(pct)
            lastImageControls = Triple(col.getChildAt(col.childCount - 3) as MaterialSwitch, sizeRow as MaterialButtonToggleGroup, pct)
        }
        col.addView(label(tr("Allgemein")))
        col.addView(switch(tr("Bildschirm nicht ausschalten"), a.prefs.keepScreenOn) { a.prefs.sp.edit().putBoolean("keep_screen_on", it).apply(); a.applyStyle(true) })
        col.addView(switch(tr("Neue Dokumente in der Seitenansicht öffnen"), a.prefs.defaultView == "page") { a.prefs.sp.edit().putString("default_view", if (it) "page" else "reflow").apply() })
        col.addView(row(button(tr("Vollbild")) { sheetRef?.dismiss(); a.setFullscreen(true) }, button(tr("Gehe zu Seite …")) { sheetRef?.dismiss(); gotoDialog() }))
        sheetRef = sheet(col)
    }

    /** V42, für Tests: Bilder-Schalter, Größenwahl und Prozent-Regler im Blatt „Ansicht“. */
    var lastImageControls: Triple<MaterialSwitch, MaterialButtonToggleGroup, View>? = null
        private set

    fun gotoDialog() {
        // V40 (Video 9): derselbe Dialog wie beim Antippen der Seitenanzeige (wie Xodo)
        a.v40.gotoPageDialog(); return
    }

    // ================================================================== Seitenübersicht (Miniaturen)

    fun thumbsDialog() {
        val s = a.session ?: return
        val q = a.pages.queue
        if (q.rasterizer == null) {
            val bar = snack(tr("Miniaturen werden vorbereitet …"), Snackbar.LENGTH_INDEFINITE).also { it.show() }
            a.lifecycleScope.launch {
                val f = s.renderFile ?: s.buildRenderCopy()
                bar.dismiss()
                if (f == null) { snack(tr("Seitenvorschau nicht verfügbar.")).show(); return@launch }
                a.pages.setRasterizer(try { RasterizerFactory.create(f) } catch (_: Exception) { null })
                if (a.pages.queue.rasterizer != null) thumbsDialog()
            }
            return
        }
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(MaterialColors.getColor(a.toolbar, com.google.android.material.R.attr.colorSurface)) }
        val tb = MaterialToolbar(a).apply { title = tr("Seitenübersicht ({1})", s.pageBoxes.size); navigationIcon = a.getDrawable(R.drawable.ic_close); setNavigationOnClickListener { dlg.dismiss() } }
        root.addView(tb)
        val rv = RecyclerView(a)
        val cols = if (a.resources.configuration.screenWidthDp > 600) 5 else 3
        rv.layoutManager = GridLayoutManager(a, cols)
        root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dlg.setContentView(root)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        val cur = a.currentPage()
        val counts = IntArray(s.pageBoxes.size)
        for (m in s.marks) counts.getOrNull(s.rd.pageAt(m.start))?.let { counts[s.rd.pageAt(m.start)]++ }
        for (sh in s.shapes) if (sh.page in counts.indices) counts[sh.page]++
        val bmW = (a.resources.displayMetrics.widthPixels / cols * 0.9f).toInt().coerceIn(120, 600)
        val cache = HashMap<Int, Bitmap>()
        val overlay = PageOverlay(a, s)   // V24 (Video 1b): Anmerkungen und Werkzeug-Änderungen in den Miniaturen
        val accent = MaterialColors.getColor(a.toolbar, androidx.appcompat.R.attr.colorPrimary)
        // V14: Filter wie Xodo (Alle / Mit Anmerkungen / Mit Lesezeichen)
        val marked = s.bookmarks.map { it.page }.toSet()
        var shown: List<Int> = s.pageBoxes.indices.toList()
        val filters = listOf(tr("Alle Seiten"), tr("Seiten mit Anmerkungen"), tr("Seiten mit Lesezeichen"))
        var filter = 0
        tb.menu.add("Filter").apply {
            icon = LineIcon(a, Ic.FILTER, Xo.TEXT); setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener {
                MaterialAlertDialogBuilder(a).setTitle(tr("Seiten filtern")).setSingleChoiceItems(filters.toTypedArray(), filter) { d, i ->
                    filter = i
                    shown = s.pageBoxes.indices.filter { p -> when (i) { 1 -> counts[p] > 0; 2 -> p in marked; else -> true } }
                    tb.title = if (i == 0) tr("Seitenübersicht ({1})", s.pageBoxes.size) else "${filters[i]} (${shown.size})"
                    rv.adapter?.notifyDataSetChanged(); d.dismiss()
                }.show(); true
            }
        }
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = shown.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val cell = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(6f), dp(8f), dp(6f), dp(4f)) }
                val iv = ImageView(a).apply { id = android.R.id.icon; adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.WHITE) }
                cell.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                cell.addView(TextView(a).apply { id = android.R.id.text1; gravity = Gravity.CENTER })
                return object : RecyclerView.ViewHolder(cell) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val p = shown[pos]
                val box = s.pageBoxes[p]
                val iv = h.itemView.findViewById<ImageView>(android.R.id.icon)
                val ratio = box.dispH / box.dispW
                iv.minimumHeight = (bmW * ratio).toInt()
                iv.setImageBitmap(cache[p])
                iv.tag = p
                iv.foreground = if (p == cur) GradientDrawable().apply { setStroke(dp(3f), accent) } else null
                if (cache[p] == null) q.thumb(p, bmW, box.dispW, box.dispH) { raw -> if (raw != null) { val bm = overlay.paint(p, raw); cache[p] = bm; if (iv.tag == p) iv.setImageBitmap(bm) } }
                h.itemView.findViewById<TextView>(android.R.id.text1).text = "${p + 1}" + (if (counts[p] > 0) "  ✎${counts[p]}" else "") + (if (p in marked) "  🔖" else "")
                h.itemView.setOnClickListener { dlg.dismiss(); a.goToPage(p) }
            }
        }
        // V41: auf der aktuellen Seite öffnen (siehe scrollWhenLaidOut)
        scrollWhenLaidOut(rv, cur, (bmW * 1.45f).toInt())
        dlg.show()
    }

    // ================================================================== Gliederung + Lesezeichen

    private fun editText(ttl: String, value: String, on: (String) -> Unit) {
        val et = TextInputEditText(a).apply { setText(value); selectAll() }
        val til = TextInputLayout(a).apply { addView(et); setPadding(dp(20f), dp(8f), dp(20f), 0) }
        MaterialAlertDialogBuilder(a).setTitle(ttl).setView(til).setPositiveButton("OK") { _, _ -> et.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(on) }
            .setNegativeButton(tr("Abbrechen"), null).show()
        et.requestFocus()
    }

    fun addBookmark() {
        val s = a.session ?: return
        val p = a.currentPage()
        val def = s.rd.outline.lastOrNull { it.page in 0..p }?.title?.let { "$it (S. ${p + 1})" } ?: tr("Seite {1}", p + 1)
        editText(tr("Lesezeichen für Seite {1}", p + 1), def) { t -> s.addBookmark(p, t); a.readerNotice(anchor, tr("Lesezeichen gesetzt: {1}", t)) }
    }

    // ================================================================== Ebenen (OCG)

    fun layersDialog() {
        val s = a.session ?: return
        if (s.layers.isEmpty()) { snack(tr("Diese PDF hat keine Ebenen.")).show(); return }
        val names = s.layers.map { it.first }.toTypedArray()
        val checked = s.layers.map { it.first !in s.layersOff }.toBooleanArray()
        MaterialAlertDialogBuilder(a).setTitle(tr("Ebenen anzeigen")).setMultiChoiceItems(names, checked) { _, i, c -> checked[i] = c }
            .setPositiveButton(tr("Übernehmen")) { _, _ ->
                s.layersOff.clear()
                names.forEachIndexed { i, n -> if (!checked[i]) s.layersOff.add(n) }
                s.persistSidecarAsync()
                if (!a.pageMode) a.setPageMode(true)
                a.rebuildRenderCopy()
                snack(tr("Ebenen werden aktualisiert …")).show()
            }.setNeutralButton("Standard") { _, _ ->
                s.layersOff.clear(); s.layers.filter { !it.second }.forEach { s.layersOff.add(it.first) }; s.persistSidecarAsync(); a.rebuildRenderCopy()
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    // ================================================================== Suche: Ergebnisliste

    fun searchResults() {
        val hits = a.hits
        if (hits.isEmpty()) { snack(tr("Keine Treffer.")).show(); return }
        val dlg = BottomSheetDialog(a)
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(a).apply { text = tr("{1} Treffer", hits.size); setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium); setPadding(dp(20f), dp(16f), dp(20f), dp(8f)) })
        val rv = RecyclerView(a).apply { layoutManager = LinearLayoutManager(a) }
        root.addView(rv)
        val hl = Color.argb(160, 255, 200, 0)
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = hits.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_simple, parent, false)) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val x = hits[i]
                val sb = SpannableStringBuilder("…").append(x.before)
                val st = sb.length
                sb.append(x.match)
                sb.setSpan(StyleSpan(Typeface.BOLD), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(BackgroundColorSpan(hl), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(x.after).append("…")
                h.itemView.findViewById<TextView>(R.id.title).apply { text = sb; textSize = 14f; setPadding(0, 0, 0, 0) }
                h.itemView.findViewById<TextView>(R.id.side).text = "S. ${x.page + 1}"
                h.itemView.setBackgroundColor(if (i == a.hitIndex) Color.argb(40, 120, 120, 255) else Color.TRANSPARENT)
                h.itemView.setOnClickListener { dlg.dismiss(); a.showHit(i) }
            }
        }
        rv.scrollToPosition(a.hitIndex.coerceAtLeast(0))
        dlg.setContentView(root)
        dlg.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dlg.show()
    }

    // ================================================================== Markiermodus / Stift

    fun toolSheet() {
        val col = column()
        col.addView(title(tr("Markieren und Stift")))
        col.addView(label(tr("Markiermodus (Text)")))
        col.addView(toggle(listOf(tr("Anfasser (vormarkieren)"), tr("Strich (sofort)")), if (a.prefs.handleMode) 0 else 1) { i ->
            a.prefs.markMode = if (i == 0) "handles" else "stroke"
            if (!a.prefs.handleMode) a.clearAllSelections()
            DebugLog.i("Markiermodus: ${a.prefs.markMode}")
        })
        col.addView(hint(tr("Anfasser: Stift antippen = Wort vormarkieren (2× = Satz), Strich = Bereich; dann die blauen Anfasser ziehen. Mit dem Finger weiterscrollen beendet die Auswahl automatisch.")))
        col.addView(label(tr("Textmarker-Werkzeug")))
        val cur = when (a.prefs.toolType) { MarkType.UNDERLINE -> 1; MarkType.STRIKEOUT -> 2; MarkType.SQUIGGLY -> 3; else -> 0 }
        col.addView(toggle(listOf(tr("Marker"), tr("Unterstr."), tr("Durchstr."), tr("Welle")), cur) { i ->
            val t = listOf(Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY)[i]
            a.activeTool = if (a.activeTool?.isText == true || a.activeTool == null) t else a.activeTool
            a.syncTextTool(t); a.buildToolRow(); a.updateUi()
        })
        col.addView(colorRow(a.prefs.toolColor) { c -> if (c != null) {
            a.prefs.toolColor = c
            val t = listOf(Tool.HIGHLIGHT, Tool.UNDERLINE, Tool.STRIKEOUT, Tool.SQUIGGLY).first { it.markType == a.prefs.toolType }
            a.styles.set(t, a.styles.get(t).copy(color = c, opacity = a.prefs.opacityFor(c) ?: a.styles.get(t).opacity)); a.syncTextTool(t); a.buildToolRow(); a.updateUi()
        } })
        col.addView(label(tr("Stift")))
        col.addView(switch(tr("S-Pen markiert/zeichnet automatisch (Finger scrollt)"), a.prefs.penAuto) { a.prefs.sp.edit().putBoolean("pen_auto", it).apply(); a.updateUi() })
        val tools = Tool.entries.filter { it != Tool.SELECT && Modules.visible(it) }
        col.addView(switch(tr("Zuletzt gewähltes Werkzeug behalten (statt festem Standard)"), a.prefs.penToolLast) { a.prefs.sp.edit().putString("pen_tool_mode", if (it) "last" else "fixed").apply() })
        col.addView(label(tr("Werkzeug des Stifts (Seitenansicht)")))
        val cg = ChipGroup(a).apply { isSingleSelection = true }
        for (t in tools) cg.addView(Chip(a).apply { text = t.label; isCheckable = true; isChecked = a.prefs.defaultPenTool == t.name; setOnClickListener { a.prefs.defaultPenTool = t.name; a.updateUi() } })
        col.addView(cg)
        col.addView(switch(tr("Werkzeug bleibt aktiv (Daueranmerkungsmodus)"), a.prefs.continuousAnnot) { a.prefs.sp.edit().putBoolean("continuous_annot", it).apply() })
        col.addView(switch(tr("Mit dem Finger zeichnen, wenn ein Werkzeug gewählt ist (dann mit zwei Fingern scrollen)"), a.prefs.fingerDraw) { a.prefs.fingerDraw = it })
        col.addView(switch(tr("Linien/Pfeile in 15°-Schritten einrasten"), a.prefs.snapAngles) { a.prefs.sp.edit().putBoolean("snap_angles", it).apply() })
        col.addView(switch(tr("Finger lange drücken = Text auswählen (sonst: markieren)"), a.prefs.longPressSelect) { a.prefs.sp.edit().putString("longpress_action", if (it) "select" else "mark").apply() })
        col.addView(switch(tr("Handballen ignorieren, solange der Stift in der Nähe ist"), a.prefs.palmRejection) { a.prefs.sp.edit().putBoolean("palm_rejection", it).apply() })
        col.addView(hint(when (a.prefs.penButton) {
            "erase" -> tr("S-Pen-Taste gedrückt halten und über eine Anmerkung fahren = löschen.")
            "scroll" -> tr("S-Pen-Taste gedrückt halten = mit dem Stift scrollen.")
            else -> tr("S-Pen-Taste: keine Funktion (Einstellungen).")
        }))
        sheet(col)
    }

    // ================================================================== Schreibzugriff

    fun writeAccessDialog(s: DocSession) {
        val msg = tr("„{1}“ wurde ohne Schreibrecht geöffnet. Deine Anmerkungen sind in der App gesichert und werden in die PDF geschrieben, sobald der Zugriff besteht.\n\n• „Datei bestätigen“: dieselbe Datei einmal in der Dateiauswahl antippen (empfohlen).\n• „Alle Dateien“: Bei einer eindeutig zugeordneten lokalen Datei kann die App direkt speichern.", s.source.name)
        MaterialAlertDialogBuilder(a).setTitle(tr("PDF kann nicht überschrieben werden")).setMessage(msg)
            .setPositiveButton(tr("Datei bestätigen")) { _, _ ->
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf")
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI, s.source.uri)
                a.requestWriteGrant(s, i)
            }
            .setNeutralButton(tr("Alle Dateien")) { _, _ ->
                try { a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${a.packageName}"))) }
                catch (_: Exception) { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            }
            .setNegativeButton(tr("Später"), null).show()
    }

    // ================================================================== Reduzieren (Flatten)

    internal fun flattenSelected(ids: Set<String>) {
        val session = a.session ?: return
        if (ids.isEmpty()) return
        MaterialAlertDialogBuilder(a).setTitle(tr("Auswahl abflachen?"))
            .setMessage(tr("Die ausgewählten Elemente werden fest in die PDF-Seiten eingebettet."))
            .setNegativeButton(tr("Abbrechen"), null).setPositiveButton(tr("Abflachen")) { _, _ ->
                a.lifecycleScope.launch {
                    val count = session.flattenSelected(ids)
                    if (a.session !== session) return@launch
                    if (count > 0) {
                        a.clearAllSelections()
                        if (!a.pageMode) a.setPageMode(true)
                    } else snack(tr("Auswahl konnte nicht abgeflacht werden.")).show()
                }
            }.show()
    }

    fun flattenDialog() {
        val s = a.session ?: return
        // V33: Textmarkierungen erst dem Text zuordnen (Lesemodus vorbereiten)
        if (!s.reflowReady && s.unmappedAnnots > 0) { a.needReflow { flattenDialog() }; return }
        if (s.marks.isEmpty() && s.shapes.isEmpty()) { snack(tr("Keine Anmerkungen zum Reduzieren.")).show(); return }
        MaterialAlertDialogBuilder(a).setTitle(tr("Anmerkungen reduzieren (flatten)"))
            .setMessage(tr("Erstellt eine neue PDF, in der alle Anmerkungen fest in den Seiteninhalt eingebrannt sind – sie sehen gleich aus, lassen sich aber nicht mehr bearbeiten oder löschen. Die geöffnete Datei bleibt unverändert."))
            .setPositiveButton(tr("Neue PDF erstellen")) { _, _ ->
                a.createDocument("${s.source.baseName}_reduziert.pdf") { uri ->
                    a.lifecycleScope.launch {
                        val bar = snack(tr("PDF wird erstellt …"), Snackbar.LENGTH_INDEFINITE).also { it.show() }
                        try {
                            val n = withContext(Dispatchers.IO) { a.contentResolver.openOutputStream(uri, "wt")!!.use { o -> s.flattenTo(o) } }
                            bar.dismiss()
                            DebugLog.i("Reduziert: $n Anmerkungen → $uri")
                            snack(tr("{1} Anmerkungen eingebrannt", n), 8000).setAction(tr("Öffnen")) { openPdf(uri) }.show()
                        } catch (e: Exception) {
                            bar.dismiss(); DebugLog.e("Reduzieren fehlgeschlagen", e)
                            MaterialAlertDialogBuilder(a).setTitle(tr("Reduzieren fehlgeschlagen")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                        }
                    }
                }
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun openPdf(uri: Uri) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { a.startActivity(Intent.createChooser(i, tr("PDF öffnen"))) } catch (_: Exception) {}
    }

    // ================================================================== Export der Markierungen

    fun exportDialog() = summaryExport()

    internal fun summaryExport(ids: Set<String>? = null) {
        val session = a.session ?: return
        if (!session.reflowReady && session.unmappedAnnots > 0) { a.needReflow { summaryExport(ids) }; return }
        val entries = open.pdfreader.ultimate.core.AnnotationSummary.collect(session.rd, session.marks, session.shapes, ids)
        if (entries.isEmpty()) { snack(tr("Keine Anmerkungen zum Exportieren.")).show(); return }
        val name = TextInputEditText(a).apply { setText(session.source.baseName + a.prefs.exportSuffix); isSingleLine = true }
        val field = TextInputLayout(a).apply { hint = tr("Dateiname"); addView(name) }
        // V22: Gestaltung – die Auswahl wird gemerkt (auch unter Einstellungen › Anmerkungen)
        fun option(label: String, on: Boolean) = com.google.android.material.checkbox.MaterialCheckBox(a).apply { text = label; isChecked = on }
        val optTitle = option(tr("Überschrift „Summary of Annotations“"), a.prefs.summaryTitle)
        val optHeader = option(tr("Kopfzeile je Anmerkung („#1 Highlight“)"), a.prefs.summaryItemHeader)
        val optPages = option(tr("Nach Seitenzahlen unterteilen („Page 3“)"), a.prefs.summaryByPage)
        val form = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(20f), dp(8f), dp(20f), 0)
            addView(field)
            addView(TextView(a).apply { text = tr("Gestaltung"); setTextColor(Xo.TEXT2); setPadding(dp(4f), dp(14f), 0, dp(2f)) })
            addView(optTitle); addView(optHeader); addView(optPages)
        }
        var dlg: androidx.appcompat.app.AlertDialog? = null
        // V23: „Artikelformat“ als Verweis im Dialog – die dritte Taste unten ist jetzt „GPT“
        if (ids == null && session.marks.isNotEmpty()) form.addView(com.google.android.material.button.MaterialButton(a, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = tr("Stattdessen im Artikelformat exportieren …"); isAllCaps = false
            setOnClickListener { dlg?.dismiss(); exportArticles() }
        })
        /** Exportieren; mit [gpt] danach in der ChatGPT-App mit dem Färbe-Auftrag öffnen (V23, Punkt 4). */
        fun export(gpt: Boolean) {
            val base = name.text.toString().trim().removeSuffix(".pdf").ifBlank { session.source.baseName + a.prefs.exportSuffix }
                .map { if (it in "\\/:*?\"<>|") '_' else it }.joinToString("")
            val filename = "$base.pdf"
            a.prefs.summaryTitle = optTitle.isChecked; a.prefs.summaryItemHeader = optHeader.isChecked; a.prefs.summaryByPage = optPages.isChecked
            val opt = open.pdfreader.ultimate.core.AnnotationSummary.Options(optTitle.isChecked, optHeader.isChecked, optPages.isChecked)
            fun save(uri: Uri?, target: File? = null) {
                a.lifecycleScope.launch {
                    try {
                        val count = withContext(Dispatchers.IO) {
                            val out = target?.outputStream() ?: a.contentResolver.openOutputStream(requireNotNull(uri), "wt")
                            requireNotNull(out).use {
                                open.pdfreader.ultimate.core.AnnotationSummary.write(entries, { file -> a.assets.open("fonts/$file") }, it, opt)
                            }
                        }
                        DebugLog.i("Anmerkungsexport: $filename · $count Seiten")
                        // V23 (PDF 3): keine Meldung „… erstellt · n Seiten“ mehr
                        if (gpt) {
                            val copy = withContext(Dispatchers.IO) {
                                val f = File(File(a.cacheDir, "gpt").apply { mkdirs(); listFiles()?.forEach { it.delete() } }, filename)
                                (target?.inputStream() ?: a.contentResolver.openInputStream(requireNotNull(uri)))!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                                f
                            }
                            TextActions.sendToChatGpt(a, FileProvider.getUriForFile(a, "${a.packageName}.files", copy), filename, TextActions.PROMPT_ANNOTATIONS)
                        }
                    } catch (ex: Exception) {
                        DebugLog.e("Anmerkungsexport", ex)
                        MaterialAlertDialogBuilder(a).setTitle(tr("Export fehlgeschlagen")).setMessage(ex.message).setPositiveButton("OK", null).show()
                    }
                }
            }
            val folder = a.prefs.exportFolder?.takeIf { a.prefs.exportTarget == "folder" }?.let { DocumentFile.fromTreeUri(a, Uri.parse(it)) }
            val target = folder?.takeIf { it.canWrite() }?.let { it.findFile(filename)?.uri ?: it.createFile("application/pdf", base)?.uri }
            val parent = session.source.path?.takeIf { a.prefs.exportTarget == "beside" && DocSource.hasAllFiles() }?.let { File(it).parentFile }
            when {
                target != null -> save(target)
                parent != null && File(parent, filename).canonicalPath != File(session.source.path!!).canonicalPath -> save(null, File(parent, filename))
                else -> a.askDocument(filename) { uri -> save(uri) }
            }
        }
        dlg = MaterialAlertDialogBuilder(a).setTitle(tr("Anmerkungen exportieren")).setView(form)
            .setNegativeButton(tr("Abbrechen"), null)
            .apply { if (Modules.aiShare) setNeutralButton(tr("GPT")) { _, _ -> export(true) } }   // V48: nur mit dem Modul „PDF an KI-Apps senden“
            .setPositiveButton(tr("Exportieren")) { _, _ -> export(false) }
            .show()
    }

    private fun exportArticles() {
        val s = a.session ?: return
        if (s.marks.isEmpty()) { snack(if (s.shapes.isNotEmpty()) tr("Der Export sammelt markierten Text – Zeichnungen/Formen bitte über „Reduzieren“ sichern.") else tr("Noch keine Markierungen zum Exportieren."), 3500).show(); return }
        val v = a.layoutInflater.inflate(R.layout.dialog_export, null).also { I18n.apply(it) }
        val name = v.findViewById<TextInputEditText>(R.id.exName)
        name.setText(s.source.baseName + a.prefs.exportSuffix)
        val group = v.findViewById<ChipGroup>(R.id.exColors)
        val colors = s.marks.map { it.color and 0xFFFFFF }.distinct()
        val checked = HashSet(colors)
        for (c in colors) group.addView(Chip(a).apply {
            text = "${Prefs.colorName(c)} (${s.marks.count { (it.color and 0xFFFFFF) == c }})"
            isCheckable = true; isChecked = true
            chipIcon = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c or 0xFF000000.toInt()); setSize(40, 40) }
            setOnCheckedChangeListener { _, b -> if (b) checked.add(c) else checked.remove(c) }
        })
        if (colors.size < 2) { group.visibility = View.GONE; v.findViewById<View>(R.id.exColorsLabel).visibility = View.GONE }
        val p = a.prefs
        val byArticle = v.findViewById<CheckBox>(R.id.exByArticle).apply { isChecked = p.exByArticle }
        val newPage = v.findViewById<CheckBox>(R.id.exNewPage).apply { isChecked = p.exNewPage }
        val bars = v.findViewById<CheckBox>(R.id.exBars).apply { isChecked = p.exColorBars }
        val notes = v.findViewById<CheckBox>(R.id.exNotes).apply { isChecked = p.exNotes }
        val pages = v.findViewById<CheckBox>(R.id.exPages).apply { isChecked = p.exPages }
        v.findViewById<TextView>(R.id.exTarget).text = when (p.exportTarget) {
            "folder" -> tr("Speicherort: fester Exportordner (Einstellungen)")
            "beside" -> tr("Speicherort: neben der Original-PDF") + (if (s.source.path == null || !DocSource.hasAllFiles()) tr(" – nicht möglich, Ort wird abgefragt") else "")
            else -> tr("Speicherort wird nach „Exportieren“ abgefragt.")
        }
        MaterialAlertDialogBuilder(a).setTitle(tr("Markierungen als PDF exportieren")).setView(v)
            .setPositiveButton(tr("Exportieren")) { _, _ ->
                p.exByArticle = byArticle.isChecked; p.exNewPage = newPage.isChecked; p.exColorBars = bars.isChecked
                p.exNotes = notes.isChecked; p.exPages = pages.isChecked
                if (checked.isEmpty()) { snack(tr("Keine Farbe ausgewählt.")).show(); return@setPositiveButton }
                val opt = Exporter.Options(
                    byArticle = byArticle.isChecked, newPagePerArticle = newPage.isChecked, colorBars = bars.isChecked,
                    includeNotes = notes.isChecked, includePages = pages.isChecked,
                    colors = if (checked.size == colors.size) null else checked.toSet(), sourceName = s.source.baseName,
                )
                val fileName = (name.text?.toString()?.trim()?.removeSuffix(".pdf")?.ifBlank { null } ?: (s.source.baseName + p.exportSuffix))
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                startExport(fileName, opt)
            }
            .setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun startExport(name: String, opt: Exporter.Options) {
        val s = a.session ?: return
        when (a.prefs.exportTarget) {
            "folder" -> {
                val dir = a.prefs.exportFolder?.let { DocumentFile.fromTreeUri(a, Uri.parse(it)) }
                if (dir != null && dir.canWrite()) {
                    val uri = dir.findFile("$name.pdf")?.uri ?: dir.createFile("application/pdf", name)?.uri
                    if (uri != null) { doExport(uri, name, opt); return }
                }
                snack(tr("Exportordner nicht verfügbar – bitte Ort wählen.")).show()
            }
            "beside" -> {
                val p = s.source.path
                if (p != null && DocSource.hasAllFiles()) { doExportFile(File(File(p).parentFile, "$name.pdf"), name, opt); return }
            }
        }
        a.askDocument("$name.pdf") { uri -> doExport(uri, name, opt) }
    }

    private fun doExport(uri: Uri, name: String, opt: Exporter.Options) {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            val bar = snack(tr("PDF wird erstellt …"), Snackbar.LENGTH_INDEFINITE).also { it.show() }
            try {
                val r = withContext(Dispatchers.IO) { a.contentResolver.openOutputStream(uri, "wt")!!.use { s.export(opt, it) } }
                DebugLog.i("Export: $name.pdf → $uri ($r)")
                bar.dismiss(); exported(uri, name, r)
            } catch (e: Exception) {
                DebugLog.e("Export fehlgeschlagen", e); bar.dismiss()
                MaterialAlertDialogBuilder(a).setTitle(tr("Export fehlgeschlagen")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
            }
        }
    }

    private fun doExportFile(f: File, name: String, opt: Exporter.Options) {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { f.outputStream().use { s.export(opt, it) } }
                android.media.MediaScannerConnection.scanFile(a, arrayOf(f.path), arrayOf("application/pdf"), null)
                DebugLog.i("Export: ${f.path} ($r)")
                exported(FileProvider.getUriForFile(a, "${a.packageName}.files", f), name, r)
            } catch (e: Exception) {
                DebugLog.e("Export fehlgeschlagen", e)
                MaterialAlertDialogBuilder(a).setTitle(tr("Export fehlgeschlagen")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
            }
        }
    }

    private fun exported(uri: Uri, name: String, r: Exporter.Result) {
        val txt = tr("„{1}.pdf“ erstellt: {2} {3}", name, r.marks, if (r.marks == 1) tr("Stelle") else tr("Stellen")) +
            (if (r.articles > 1) tr(" aus {1} Artikeln", r.articles) else "") + ", ${r.pages} ${if (r.pages == 1) tr("Seite") else tr("Seiten")}"
        snack(txt, 8000).setAction(tr("Öffnen")) { openPdf(uri) }.show()
    }
}
