package open.pdfreader.ultimate.io

import android.content.Context
import androidx.preference.PreferenceManager
import open.pdfreader.ultimate.i18n.I18n

/**
 * V48: Sprachabhängige Voreinstellungen. Zielsprache von „Übersetzen“, Antwortsprache des KI-Assistenten und
 * Vorlesesprache folgen der Oberflächensprache, solange sie niemand von Hand geändert hat.
 */
object LangDefaults {
    private const val KEY = "lang_defaults_for"
    private val KEYS = listOf("translate_target", "ki_lang", "tts_lang")

    fun apply(ctx: Context, lang: String = I18n.lang) {
        if (I18n.underTest) return
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val prev = sp.getString(KEY, null)
        if (prev == lang) return
        val e = sp.edit()
        for (k in KEYS) {
            val cur = sp.getString(k, null)
            // nie gesetzt (in der privaten Ausführung galt dann Deutsch) oder noch der automatisch gesetzte Wert
            if (cur == null) { if (prev != null || lang != "de") e.putString(k, lang) }
            else if (prev != null && cur == prev) e.putString(k, lang)
        }
        e.putString(KEY, lang).apply()
    }

    /** Google-Adresse der Websuche passend zur Oberflächensprache. */
    fun searchHost(): String = if (I18n.lang == "de") "www.google.de" else "www.google.com"
}
