package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.graphics.Typeface
import android.text.InputFilter
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.FieldWidget
import open.pdfreader.ultimate.core.FormField
import open.pdfreader.ultimate.core.Forms
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * V38 (Video 2): Formular-Textfeld wie in Xodo direkt im Feld ausfüllen – Tastatur auf, Text erscheint im Feld
 * (Schrift, Größe, Farbe aus der Vorgabe des Feldes). Woanders tippen, Zurück oder ein Werkzeugwechsel speichert;
 * „Weiter“ auf der Tastatur springt zum nächsten Feld.
 */
internal class InlineField(private val a: ReaderActivity) {
    private var et: EditText? = null
    private var target: FormField? = null
    private var widget: FieldWidget? = null
    private var ses: DocSession? = null
    private val d get() = a.resources.displayMetrics.density
    private val area: FrameLayout get() = a.findViewById(R.id.documentArea)

    val active get() = et != null
    val editText: EditText? get() = et
    val fieldName: String? get() = target?.name

    private val areaListener = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
        if (bottom - top != oldBottom - oldTop) { place(); ensureVisible() }
    }

    fun start(f: FormField, w: FieldWidget): Boolean {
        if (active) commit()
        if (a.inlineText.active) a.inlineText.commit()
        if (!a.pageMode || !a.pages.isShown || a.pages.userToScreen(w.page) == null) return false
        val s = a.session ?: return false
        ses = s; target = f; widget = w
        a.clearPageSelection()
        val (font, _, color) = Forms.styleOf(f)
        val e = EditText(a).apply {
            setText(s.fieldValue(f))
            background = null
            includeFontPadding = false
            setTextColor(color)
            typeface = when (font) { "Serif" -> Typeface.SERIF; "Mono" -> Typeface.MONOSPACE; else -> Typeface.SANS_SERIF }
            gravity = if (f.multiline) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or (if (f.multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or (if (f.multiline) 0 else EditorInfo.IME_ACTION_NEXT)
            if (!f.multiline) isSingleLine = true
            if (f.maxLen > 0) filters = arrayOf(InputFilter.LengthFilter(f.maxLen))
            contentDescription = tr("Feld {1} ausfüllen", f.label.ifBlank { f.name })
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_NEXT) { val cur = target; commit(); a.v4.nextField(cur); true } else false
            }
            setSelection(text.length)
        }
        area.addView(e, FrameLayout.LayoutParams(1, 1))
        et = e
        a.pages.activeField = f.name
        a.pages.hiddenFieldText = f.name
        a.pages.touchGate = { commit(); true }
        area.addOnLayoutChangeListener(areaListener)
        place()
        e.requestFocus()
        e.post {
            if (et === e) (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(e, InputMethodManager.SHOW_IMPLICIT)
            ensureVisible()
        }
        DebugLog.i("Feld direkt ausfüllen: ${f.name}")
        return true
    }

    fun move() = place()

    /** Wert übernehmen (ein Rückgängig-Schritt) und schließen. */
    fun commit(): Boolean {
        val e = et ?: return false
        val txt = e.text.toString()
        val f = target; val s = ses
        close()
        if (f != null && s != null) s.setField(f, txt)
        return true
    }

    private fun close() {
        val e = et ?: return
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(e.windowToken, 0)
        area.removeOnLayoutChangeListener(areaListener)
        area.removeView(e)
        et = null; target = null; widget = null; ses = null
        a.pages.activeField = null
        a.pages.hiddenFieldText = null
        a.pages.touchGate = null
    }

    private fun place() {
        val e = et ?: return
        val w = widget ?: return
        val f = target ?: return
        val m = a.pages.userToScreen(w.page) ?: return
        val p = floatArrayOf(w.rect[0], w.rect[1], w.rect[2], w.rect[3]); m.mapPoints(p)
        val l = min(p[0], p[2]); val t = min(p[1], p[3]); val r = max(p[0], p[2]); val b = max(p[1], p[3])
        val sc = m.mapRadius(1f)
        val size = if (f.fontSize > 0f) f.fontSize * sc else if (f.multiline) 11f * sc else (b - t) * 0.65f
        e.setTextSize(TypedValue.COMPLEX_UNIT_PX, size.coerceIn(6f, 120f))
        val pad = (2f * sc).roundToInt().coerceAtLeast(1)
        if (e.paddingLeft != pad) e.setPadding(pad, 0, pad, 0)
        val lp = e.layoutParams
        val ww = (r - l).roundToInt().coerceAtLeast((24 * d).roundToInt()); val hh = (b - t).roundToInt().coerceAtLeast((16 * d).roundToInt())
        if (lp.width != ww || lp.height != hh) { lp.width = ww; lp.height = hh; e.layoutParams = lp }
        e.x = a.pages.x + l; e.y = a.pages.y + t
    }

    /** Feld über der Tastatur halten. */
    private fun ensureVisible() {
        val e = et ?: return
        val h = area.height
        if (h <= 0) return
        val bottom = e.y + max(e.height, e.layoutParams.height) + 12 * d
        var dy = 0f
        if (bottom > h) dy = min(bottom - h, e.y - 8 * d) else if (e.y < 8 * d) dy = e.y - 8 * d
        if (abs(dy) > 1f) a.pages.panBy(dy)
    }
}
