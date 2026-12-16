package open.pdfreader.ultimate.ui

import android.content.Context
import androidx.preference.PreferenceManager
import open.pdfreader.ultimate.BuildConfig
import open.pdfreader.ultimate.i18n.I18n

/**
 * V48: Zusatzmodule. Spezialfunktionen, die nicht jeder braucht, lassen sich als Ganzes ein- und ausschalten
 * (Einstellungen › Individuelle Anpassung › Zusatzmodule). Ausgeschaltet erscheinen sie in keiner Leiste und in keinem Menü;
 * vorhandene Anmerkungen bleiben sichtbar und bearbeitbar.
 */
object Modules {
    /** Sprachlern-Werkzeuge: Vokabel-, Original- und Ausdruck-Textmarker, Umwandeln in Vokabel/Originaltext, Spoiler. */
    const val LEARN = "module_learn"
    /** PDF mit gespeichertem Auftrag an eine KI-App übergeben (Menü ⋮, Anmerkungsexport). */
    const val AI_SHARE = "module_ai_share"

    private val LEARN_TOOLS = setOf(Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION, Tool.SPOILER, Tool.F_VOCAB)

    @Volatile var learn = true; private set
    @Volatile var aiShare = true; private set

    /** Beim App-Start: fehlende Einstellungen mit dem Standard der Ausführung anlegen und laden. */
    fun init(ctx: Context) {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val def = BuildConfig.MODULES_DEFAULT_ON || I18n.underTest
        if (!sp.contains(LEARN) || !sp.contains(AI_SHARE)) {
            val e = sp.edit()
            if (!sp.contains(LEARN)) e.putBoolean(LEARN, def)
            if (!sp.contains(AI_SHARE)) e.putBoolean(AI_SHARE, def)
            e.apply()
        }
        reload(ctx)
    }

    fun reload(ctx: Context) {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        learn = sp.getBoolean(LEARN, true)
        aiShare = sp.getBoolean(AI_SHARE, true)
    }

    fun set(ctx: Context, key: String, on: Boolean) {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putBoolean(key, on).apply()
        reload(ctx)
    }

    /** Erscheint das Werkzeug in Leisten, Listen und Menüs? */
    fun visible(t: Tool) = learn || t !in LEARN_TOOLS
    fun visible(l: List<Tool>) = if (learn) l else l.filter { it !in LEARN_TOOLS }
}
