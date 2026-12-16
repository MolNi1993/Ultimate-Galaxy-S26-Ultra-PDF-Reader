package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.Fonts
import open.pdfreader.ultimate.io.DocSession
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * V36 (Xodo): Text direkt auf der Seite schreiben. Statt der Eingabekarte liegt ein Eingabefeld genau über dem Text
 * (Schrift, Größe, Farbe, Ausrichtung wie auf der Seite); daneben ein kleiner Knopf ↖ zurück zur Karte. Antippen
 * irgendwo sonst auf der Seite, ein Werkzeugwechsel oder Zurück speichert. Ein neuer, leer gebliebener Text wird verworfen.
 */
internal class InlineText(private val a: ReaderActivity) {
    private var et: EditText? = null
    private var btn: ImageView? = null
    private var id: String? = null
    private var ses: DocSession? = null
    private var isNew = false
    private var remember = true
    private var bgKey = ""
    private val d get() = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).roundToInt()
    private val area: FrameLayout get() = a.findViewById(R.id.documentArea)

    val active get() = et != null
    /** Für Tests und Anzeige. */
    val field: EditText? get() = et
    val toggle: View? get() = btn
    val shapeId: String? get() = id

    private val areaListener = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if (bottom - top != oldBottom - oldTop) { place(); ensureVisible() }
    }

    companion object {
        /** Nur gewöhnliche Texte/Textfelder – keine Kammfelder, Datumsfelder oder Legenden (die behalten die Karte). */
        fun capable(sh: Shape) = sh.kind == ShapeKind.FREETEXT && ShapeData.spacing(sh) == null &&
            ShapeData.dateFormat(sh) == null && ShapeData.callout(sh) == null
        val TO_CARD_DESC: String get() = tr("Zur Eingabekarte wechseln")
    }

    fun start(sh: Shape, isNew: Boolean, initial: String = sh.text, remember: Boolean = true): Boolean {
        if (active) commit()
        // nur in der sichtbaren Seitenansicht – sonst bleibt es bei der Karte
        if (!capable(sh) || !a.pages.isShown || a.pages.shapeScreenRect(sh) == null) return false
        a.clearPageSelection()
        ses = a.session; id = sh.id; this.isNew = isNew; this.remember = remember; bgKey = ""
        val e = EditText(a).apply {
            setText(initial)
            includeFontPadding = false
            setLineSpacing(0f, 1.05f)
            gravity = Gravity.TOP or when (ShapeData.hAlign(sh)) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            setHorizontallyScrolling(false)
            contentDescription = tr("Text direkt auf der Seite")
            var tf = Fonts.typeface(a, sh.font)
            val b = ShapeData.bold(sh); val i = ShapeData.italic(sh)
            if (b || i) tf = Typeface.create(tf, when { b && i -> Typeface.BOLD_ITALIC; b -> Typeface.BOLD; else -> Typeface.ITALIC })
            typeface = tf
            if (ShapeData.underline(sh)) paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            setTextColor(alpha(sh.textColor, sh.opacity))
            setHintTextColor(alpha(sh.textColor, 0.35f))
            hint = "Text"
            setSelection(text.length)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, before: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { post { placeButton(); ensureVisible() } }
            })
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeButton() }
        }
        val b = ImageView(a).apply {
            setImageDrawable(LineIcon(a, Ic.TO_CARD, Xo.ACCENT, 24f))
            contentDescription = TO_CARD_DESC; tooltipText = TO_CARD_DESC
            background = GradientDrawable().apply { setColor(0xFFE6E6E6.toInt()); cornerRadius = 8 * d }
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            elevation = 3 * d
            setOnClickListener { toCard() }
        }
        area.addView(e, FrameLayout.LayoutParams(dp(60f), ViewGroup.LayoutParams.WRAP_CONTENT))
        area.addView(b, FrameLayout.LayoutParams(dp(40f), dp(40f)))
        et = e; btn = b
        a.pages.hiddenShapeId = sh.id
        a.pages.touchGate = { commit(); true }
        area.addOnLayoutChangeListener(areaListener)
        place()
        e.requestFocus()
        e.post {
            if (et === e) (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(e, InputMethodManager.SHOW_IMPLICIT)
            ensureVisible()
        }
        DebugLog.i("Text direkt auf der Seite: S.${sh.page + 1}${if (isNew) " (neu)" else ""}")
        return true
    }

    /** Ansicht verschoben oder gezoomt → Eingabefeld mitführen. */
    fun move() = place()

    /** Text übernehmen und Eingabefeld schließen. */
    fun commit(): Boolean {
        val e = et ?: return false
        val txt = e.text.toString()
        val s = ses; val sid = id; val wasNew = isNew
        close()
        val cur = s?.shape(sid) ?: return true
        if (wasNew && txt.isBlank()) { s.deleteShape(cur); DebugLog.i("Text direkt: leer – verworfen"); return true }
        if (txt != cur.text) s.updateShape(cur, a.dialogs.fitTextBox(cur.copy(text = txt)))
        DebugLog.i("Text direkt gespeichert (${txt.length} Zeichen)")
        return true
    }

    /** ↖: zurück zur Eingabekarte (für „Text einfügen“ wird die Karte wieder zum Standard). */
    fun toCard() {
        val e = et ?: return
        val txt = e.text.toString()
        val sid = id; val wasNew = isNew; val rem = remember
        close()
        if (rem) a.prefs.textInline = false
        val sh = a.session?.shape(sid) ?: return
        a.dialogs.textDialog(sh, wasNew, inline = false, initial = txt, remember = rem)
    }

    private fun close() {
        val e = et ?: return
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(e.windowToken, 0)
        area.removeOnLayoutChangeListener(areaListener)
        area.removeView(e); btn?.let { area.removeView(it) }
        et = null; btn = null; id = null; ses = null
        a.pages.hiddenShapeId = null
        a.pages.touchGate = null
    }

    private fun place() {
        val e = et ?: return
        val sh = ses?.shape(id) ?: return
        val m = a.pages.userToScreen(sh.page) ?: return
        val r = a.pages.shapeScreenRect(sh) ?: return
        val sc = m.mapRadius(1f)
        e.setTextSize(TypedValue.COMPLEX_UNIT_PX, max(1f, sh.fontSize * sc))
        val pad = ((3f + sh.width) * sc).roundToInt()
        val padTop = (pad * 0.7f).roundToInt()
        if (e.paddingLeft != pad || e.paddingTop != padTop) e.setPadding(pad, padTop, pad, padTop)
        val minH = r.height().roundToInt()
        if (e.minHeight != minH) e.minHeight = minH
        val w = r.width().roundToInt().coerceAtLeast(dp(24f))
        val lp = e.layoutParams
        if (lp != null && lp.width != w) { lp.width = w; e.layoutParams = lp }
        e.x = a.pages.x + r.left
        e.y = a.pages.y + r.top
        // Rahmen und Hintergrund eines Textfelds wie auf der Seite (bei „Text einfügen“ unsichtbar)
        val key = "${(sh.width * sc).roundToInt()}"
        if (key != bgKey) {
            bgKey = key
            e.background = if (sh.width <= 0f && sh.fill == null) null else GradientDrawable().apply {
                setColor(sh.fill?.let { alpha(it, sh.opacity) } ?: Color.TRANSPARENT)
                if (sh.width > 0f) setStroke(max(1, (sh.width * sc).roundToInt()), alpha(sh.color, sh.opacity))
            }
        }
        placeButton()
    }

    /**
     * Knopf ↖ (zur Eingabekarte). V49 (Punkt 5): nicht mehr direkt neben der Schreibstelle, sondern links unterhalb des
     * Eingabefelds mit 1 cm Abstand; ist links kein Platz, 1 cm über dem Eingabefeld.
     */
    private fun placeButton() {
        val e = et ?: return
        val b = btn ?: return
        val size = dp(40f)
        val cm = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_MM, 10f, a.resources.displayMetrics)
        val h = max(e.height, e.minHeight).toFloat()
        var x = e.x - cm - size
        var y = e.y + h + cm
        if (x < dp(4f)) {
            // links kein Platz: über dem Eingabefeld (linksbündig)
            x = e.x.coerceIn(dp(4f).toFloat(), max(dp(4f).toFloat(), area.width - size - dp(4f).toFloat()))
            y = e.y - cm - size
            if (y < dp(4f)) y = e.y + h + cm
        }
        if (area.height > 0 && y + size > area.height - dp(4f)) y = max(dp(4f).toFloat(), min(e.y - cm - size, area.height - size - dp(4f).toFloat()))
        b.x = x
        b.y = y
    }

    /** Eingabefeld über der Tastatur halten. */
    private fun ensureVisible() {
        val e = et ?: return
        val h = area.height
        if (h <= 0) return
        val bottom = e.y + max(e.height, e.minHeight) + dp(12f)
        var dy = 0f
        if (bottom > h) dy = min(bottom - h, e.y - dp(8f))
        else if (e.y < dp(8f)) dy = e.y - dp(8f)
        if (abs(dy) > 1f) a.pages.panBy(dy)
    }

    private fun alpha(c: Int, op: Float) = (c and 0xFFFFFF) or ((op.coerceIn(0f, 1f) * 255).roundToInt() shl 24)
}
