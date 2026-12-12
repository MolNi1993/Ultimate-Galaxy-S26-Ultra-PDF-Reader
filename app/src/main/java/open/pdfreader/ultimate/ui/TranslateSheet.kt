package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.Translator

/**
 * V23: Übersetzung des ausgewählten Textes in der App (Blatt am unteren Rand).
 * [toNote] (bei Markierungen): Übersetzung als Anmerkung „Original = Übersetzung“ übernehmen.
 */
class TranslateSheet(private val a: AppCompatActivity, private val original: String, private val toNote: ((String) -> Unit)? = null) {
    private val ui = UiKit(a)
    private val prefs = Prefs(a)
    private val result = TextView(a).apply { textSize = 17f; setTextIsSelectable(true); setPadding(0, ui.dp(6f), 0, ui.dp(6f)) }
    private val info = TextView(a).apply { textSize = 12f; alpha = 0.7f }
    private val progress = ProgressBar(a).apply { isIndeterminate = true }
    private var current: String? = null
    lateinit var dialog: BottomSheetDialog
        private set

    fun show(): TranslateSheet {
        val col = ui.column()
        col.addView(ui.title(tr("Übersetzen")))
        col.addView(TextView(a).apply { text = original.trim(); maxLines = 6; ellipsize = android.text.TextUtils.TruncateAt.END; alpha = 0.75f; setTypeface(typeface, Typeface.ITALIC) })
        val langs = ChipGroup(a).apply { isSingleSelection = true; isSingleLine = true }
        for ((code, name) in Translator.LANGUAGES) langs.addView(ui.chip(name, code == prefs.translateTarget) { prefs.translateTarget = code; run() })
        col.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(langs) })
        col.addView(progress)
        col.addView(result)
        col.addView(info)
        val buttons = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(8f), 0, 0) }
        buttons.addView(ui.button(tr("Kopieren")) {
            current?.let { (a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("Übersetzung"), it)) }
        })
        toNote?.let { cb -> buttons.addView(ui.button(tr("Als Anmerkung (Original = Übersetzung)"), outlined = false) { current?.let { cb(it); dialog.dismiss() } }) }
        col.addView(buttons)
        dialog = ui.sheet(ui.scroll(col))
        last = this
        run()
        return this
    }

    private fun run() {
        val target = prefs.translateTarget
        progress.visibility = View.VISIBLE; result.text = ""; info.text = ""; current = null
        a.lifecycleScope.launch {
            val r = try {
                withContext(Dispatchers.IO) { Translator.translate(original, target, prefs.translateProvider, prefs.deeplKey, prefs.mistralKey) }
            } catch (e: Exception) {
                DebugLog.w("Übersetzen: $e")
                progress.visibility = View.GONE
                result.text = tr("Übersetzung nicht möglich – {1}.", e.message ?: tr("keine Verbindung"))
                return@launch
            }
            if (target != prefs.translateTarget) return@launch
            progress.visibility = View.GONE
            current = r.text
            result.text = r.text
            info.text = "${Translator.languageName(r.source)} → ${Translator.languageName(target)} · ${r.provider}" +
                (r.fallbackNote?.let { tr("\n(Ersatz – {1})", it) } ?: "")
            if (r.fallbackNote != null) DebugLog.i("Übersetzen mit ${r.provider} statt gewähltem Anbieter: ${r.fallbackNote}")
        }
    }

    /** Text der fertigen Übersetzung (für Tests). */
    val translation get() = current

    companion object {
        var last: TranslateSheet? = null
        /** Anmerkung im Muster der Exporte: Original, Gleichheitszeichen, Übersetzung. */
        fun noteText(original: String, translation: String) = original.trim() + "\n=\n" + translation.trim()
    }
}
