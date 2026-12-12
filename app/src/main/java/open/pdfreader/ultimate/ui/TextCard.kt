package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * V16: Texteingabe wie Xodo – dunkle Karte oben, mehrzeiliges Feld („Schreiben Sie hier etwas Text …“), unten links
 * ein Symbol (z. B. Notizfarbe/Stil), rechts ABBRECHEN und SPEICHERN. Für Notizen, Textfelder, Legenden, Kommentare
 * und Einfüge-/Ersetzungshinweise.
 */
object TextCard {
    /** Für Tests: zuletzt geöffnete Karte. */
    var last: Dialog? = null
        private set
    var lastField: EditText? = null
        private set
    val TO_PAGE_DESC: String get() = tr("Direkt auf der Seite schreiben")

    fun show(
        a: ReaderActivity, initial: String, hint: String = tr("Schreiben Sie hier etwas Text …"), title: String? = null,
        icon: Drawable? = null, onIcon: ((String) -> Unit)? = null, font: android.graphics.Typeface? = null,
        onSave: (String) -> Unit, onCancel: () -> Unit = {}, toPage: ((String) -> Unit)? = null,
    ): Dialog {
        val d = a.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val dlg = Dialog(a)
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(Xo.SURFACE); cornerRadius = 10 * d }
            setPadding(dp(16f), dp(12f), dp(8f), dp(6f))
        }
        if (title != null) card.addView(Xo.text(a, title, 13f, Xo.TEXT2, medium = false, lines = 2).apply { setPadding(0, 0, dp(8f), dp(6f)) })
        val et = EditText(a).apply {
            setText(initial); this.hint = hint; setHintTextColor(Xo.TEXT2); setTextColor(Xo.TEXT); textSize = 19f
            background = null; gravity = Gravity.TOP or Gravity.START; minLines = 6; maxLines = 12
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            if (font != null) this.typeface = font
            setSelection(text.length)
        }
        card.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        var saved = false
        val bar = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        // V36 (Xodo): unten links ↙ – Karte schließen und direkt auf der Seite weiterschreiben (Modus wird gemerkt)
        if (toPage != null) bar.addView(ImageView(a).apply {
            setImageDrawable(LineIcon(a, Ic.TO_PAGE, Xo.ACCENT, 24f)); contentDescription = TO_PAGE_DESC; tooltipText = TO_PAGE_DESC
            background = Xo.ripple(a, borderless = true); setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            setOnClickListener { saved = true; dlg.dismiss(); toPage(et.text.toString()) }
        }, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        if (icon != null) bar.addView(ImageView(a).apply {
            setImageDrawable(icon); contentDescription = tr("Stil"); background = Xo.ripple(a, borderless = true)
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            if (onIcon != null) setOnClickListener { saved = true; dlg.dismiss(); onIcon(et.text.toString()) }
        }, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        bar.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        fun btn(t: String, color: Int, on: () -> Unit) = TextView(a).apply {
            setText(t); setTextColor(color); textSize = 15f; typeface = Xo.MEDIUM; letterSpacing = 0.04f
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f)); background = Xo.ripple(a, radiusDp = 6f); setOnClickListener { on() }
        }
        bar.addView(btn(tr("ABBRECHEN"), Xo.ACCENT) { dlg.dismiss() })
        val save = btn(tr("SPEICHERN"), Xo.ACCENT) { saved = true; dlg.dismiss(); onSave(et.text.toString()) }
        bar.addView(save)
        card.addView(bar)
        dlg.setContentView(card)
        dlg.setOnDismissListener { if (!saved) onCancel(); if (last === dlg) { last = null; lastField = null } }
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.TOP)
            setLayout((a.resources.displayMetrics.widthPixels - dp(16f)).coerceAtMost(dp(640f)), ViewGroup.LayoutParams.WRAP_CONTENT)
            attributes = attributes.apply { y = dp(8f) }
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            setDimAmount(0.35f)
        }
        dlg.show()
        et.requestFocus()
        last = dlg; lastField = et
        return dlg
    }
}
