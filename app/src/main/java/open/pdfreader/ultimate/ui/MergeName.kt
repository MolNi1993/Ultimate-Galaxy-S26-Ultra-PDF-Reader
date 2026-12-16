package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Activity
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.Prefs

/**
 * V49 (Punkt 1): Vor dem Zusammenführen nach dem Dateinamen fragen (Einstellungen › Zusammenführen; Standard).
 * Wird der Speicherort ohnehin jedes Mal abgefragt, nennt die Dateiauswahl des Systems den Namen – dann keine eigene Frage.
 */
object MergeName {
    const val KEY = "merge_name"
    const val ASK = "ask"
    const val DIRECT = "direct"

    /** Für Tests: zuletzt angebotener Name. */
    var lastOffered: String? = null

    fun asks(a: Activity) = PreferenceManager.getDefaultSharedPreferences(a).getString(KEY, ASK) != DIRECT && Prefs(a).saveTarget != "ask"

    /** [go] bekommt den Dateinamen ohne „.pdf“. */
    fun ask(a: Activity, default: String, go: (String) -> Unit) {
        if (!asks(a)) { go(default); return }
        lastOffered = default
        val d = a.resources.displayMetrics.density
        val et = EditText(a).apply {
            setText(default); setSelection(0, default.length); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_DONE
            hint = tr("Dateiname")
        }
        val box = FrameLayout(a).apply { setPadding((22 * d).toInt(), (6 * d).toInt(), (22 * d).toInt(), 0); addView(et) }
        val dlg = MaterialAlertDialogBuilder(a).setTitle(tr("Name der zusammengeführten PDF")).setView(box)
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Zusammenführen")) { _, _ -> go(clean(et.text.toString(), default)) }
            .create()
        et.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { dlg.dismiss(); go(clean(et.text.toString(), default)); true } else false }
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        et.requestFocus()
    }

    fun clean(name: String, default: String): String =
        FileStore.safeName(name.trim().removeSuffix(".pdf").removeSuffix(".PDF")).trim().trimEnd('.').ifBlank { default }
}
