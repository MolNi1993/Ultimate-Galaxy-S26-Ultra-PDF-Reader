package open.pdfreader.ultimate.i18n

import android.content.Context
import android.os.Build
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.DialogPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.TwoStatePreference
import open.pdfreader.ultimate.BuildConfig

/**
 * V48: Oberflächensprache. Die deutschen Texte im Quellcode sind die Schlüssel; je Sprache liegt unter
 * assets/i18n/<Code>.txt eine Datei, deren Zeile n die Übersetzung von Zeile n aus keys.txt ist.
 * Fehlt eine Übersetzung, gilt Englisch, danach der deutsche Ausgangstext.
 *
 * Die Sprache des Systems (Locale) wird bewusst nicht umgestellt: Zahlen in PDF-Inhalten und Dateinamen
 * bleiben so unabhängig von der gewählten Oberflächensprache.
 */
object I18n {
    data class Lang(val code: String, val native: String, val rtl: Boolean = false)

    val LANGS = listOf(
        Lang("de", "Deutsch"), Lang("en", "English"), Lang("zh", "中文（简体）"), Lang("hi", "हिन्दी"),
        Lang("es", "Español"), Lang("fr", "Français"), Lang("ar", "العربية", true), Lang("bn", "বাংলা"),
        Lang("pt", "Português"), Lang("ru", "Русский"), Lang("ur", "اردو", true),
    )
    const val CONTEXT_SEPARATOR = "\u001f"
    const val PREF = "ui_language"
    const val PREF_CHOSEN = "ui_language_chosen"
    /** Sprachen, deren Schrift die eingebetteten PDF-Schriften (Liberation, Helvetica) darstellen können. */
    private val LATIN = setOf("de", "en", "es", "fr", "pt")

    @Volatile var lang: String = "de"; private set
    @Volatile private var table: Map<String, String> = emptyMap()
    @Volatile private var pdfTable: Map<String, String> = emptyMap()
    @Volatile private var loaded = false

    val isRtl: Boolean get() = LANGS.firstOrNull { it.code == lang }?.rtl == true
    /** Unter Robolectric laufen die Tests gegen die deutschen Ausgangstexte. */
    val underTest: Boolean get() = Build.FINGERPRINT == "robolectric" || Build.FINGERPRINT == null

    fun stored(ctx: Context): String {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        val def = if (underTest) "de" else BuildConfig.DEFAULT_LANGUAGE
        return sp.getString(PREF, null)?.takeIf { c -> LANGS.any { it.code == c } } ?: def
    }

    fun init(ctx: Context) {
        if (loaded) return
        load(ctx.applicationContext ?: ctx, stored(ctx))
    }

    /** Sprache speichern und laden. Bereits angelegte Texte (statische Listen) wechseln erst nach einem Neustart der App. */
    fun setLanguage(ctx: Context, code: String) {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString(PREF, code).putBoolean(PREF_CHOSEN, true).commit()
        load(ctx.applicationContext ?: ctx, code)
    }

    fun languageChosen(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(PREF_CHOSEN, false)
    fun markLanguageChosen(ctx: Context) { PreferenceManager.getDefaultSharedPreferences(ctx).edit().putBoolean(PREF_CHOSEN, true).commit() }

    @Synchronized
    fun load(ctx: Context, code: String) {
        val keys = try { read(ctx, "keys") } catch (_: Exception) { emptyList() }
        fun map(name: String): Map<String, String> {
            val v = try { read(ctx, name) } catch (_: Exception) { return emptyMap() }
            val m = HashMap<String, String>(keys.size * 2)
            for (i in keys.indices) { val t = v.getOrNull(i); if (!t.isNullOrEmpty()) m[keys[i]] = t }
            return m
        }
        val publicDe = if (BuildConfig.PUBLIC_EDITION && !underTest) map("de_public") else emptyMap()
        val en by lazy { map("en") }
        table = when (code) {
            "de" -> publicDe
            "en" -> en
            else -> HashMap(en).apply { putAll(map(code)) }
        }
        pdfTable = if (code in LATIN) table else en
        lang = code
        loaded = true
    }

    /** Nur für Tests: Tabelle direkt setzen. */
    fun setForTest(code: String, t: Map<String, String>, pdf: Map<String, String> = t) { lang = code; table = t; pdfTable = pdf; loaded = true }
    fun resetForTest() { lang = "de"; table = emptyMap(); pdfTable = emptyMap(); loaded = false }

    private fun read(ctx: Context, name: String): List<String> =
        ctx.assets.open("i18n/$name.txt").bufferedReader(Charsets.UTF_8).useLines { seq -> seq.map(::unescape).toList() }

    fun unescape(s: String): String {
        if (s.indexOf('\\') < 0) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); '\\' -> sb.append('\\'); else -> { sb.append(c); sb.append(s[i + 1]) } }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    fun text(s: String): String = table[s] ?: s
    fun contextText(context: String, s: String): String = table[context + CONTEXT_SEPARATOR + s] ?: text(s)
    fun pdfText(s: String): String = pdfTable[s] ?: s

    fun format(s: String, a: Array<out Any?>): String {
        if (a.isEmpty() || s.indexOf('{') < 0) return s
        val sb = StringBuilder(s.length + 16 * a.size)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '{') {
                val e = s.indexOf('}', i + 1)
                val n = if (e in (i + 2)..(i + 3)) s.substring(i + 1, e).toIntOrNull() else null
                if (n != null && n in 1..a.size) { sb.append(a[n - 1]); i = e + 1; continue }
            }
            sb.append(c); i++
        }
        return sb.toString()
    }

    /** Ist [text] eine Ausprägung des (übersetzten) Musters [key] mit Platzhaltern {1}, {2} …? Unabhängig von der Sprache. */
    fun matches(s: String, key: String): Boolean {
        val rx = Regex("\\{\\d\\}").split(text(key)).joinToString(".*") { Regex.escape(it) }
        return Regex(rx, RegexOption.DOT_MATCHES_ALL).containsMatchIn(s)
    }

    // ------------------------------------------------------------------ Texte aus XML (Layouts, Menüs, Einstellungen)

    private val active: Boolean get() = table.isNotEmpty()

    /** Übersetzt die festen Texte eines aus XML erzeugten Ansichtsbaums. */
    fun apply(v: View?): View? {
        if (v == null || !active) return v
        if (v is TextView) {
            v.text?.toString()?.takeIf { it.isNotEmpty() }?.let { s -> table[s]?.let { v.text = it } }
            v.hint?.toString()?.takeIf { it.isNotEmpty() }?.let { s -> table[s]?.let { v.hint = it } }
        }
        v.contentDescription?.toString()?.takeIf { it.isNotEmpty() }?.let { s -> table[s]?.let { v.contentDescription = it } }
        if (v is ViewGroup) for (i in 0 until v.childCount) apply(v.getChildAt(i))
        return v
    }

    fun apply(m: Menu?) {
        if (m == null || !active) return
        for (i in 0 until m.size()) {
            val it = m.getItem(i)
            it.title?.toString()?.let { s -> table[s]?.let { t -> it.title = t } }
            it.contentDescription?.toString()?.let { s -> table[s]?.let { t -> it.contentDescription = t } }
            if (it.hasSubMenu()) apply(it.subMenu)
        }
    }

    fun apply(p: Preference?) {
        if (p == null || !active) return
        p.title?.toString()?.let { s -> table[s]?.let { p.title = it } }
        if (p.summaryProvider == null) p.summary?.toString()?.let { s -> table[s]?.let { p.summary = it } }
        if (p is DialogPreference) {
            p.dialogTitle?.toString()?.let { s -> table[s]?.let { p.dialogTitle = it } }
            p.dialogMessage?.toString()?.let { s -> table[s]?.let { p.dialogMessage = it } }
            p.positiveButtonText?.toString()?.let { s -> table[s]?.let { p.positiveButtonText = it } }
            p.negativeButtonText?.toString()?.let { s -> table[s]?.let { p.negativeButtonText = it } }
        }
        if (p is ListPreference) p.entries?.let { e -> p.entries = Array(e.size) { i -> text(e[i].toString()) } }
        if (p is MultiSelectListPreference) p.entries?.let { e -> p.entries = Array(e.size) { i -> text(e[i].toString()) } }
        if (p is TwoStatePreference) {
            p.summaryOn?.toString()?.let { s -> table[s]?.let { p.summaryOn = it } }
            p.summaryOff?.toString()?.let { s -> table[s]?.let { p.summaryOff = it } }
        }
        if (p is PreferenceGroup) for (i in 0 until p.preferenceCount) apply(p.getPreference(i))
    }

    /** Übersetzte Fassung eines String-Arrays aus den Ressourcen (z. B. Beschriftungen von Auswahllisten). */
    fun array(ctx: Context, id: Int): Array<String> = ctx.resources.getStringArray(id).let { a -> Array(a.size) { i -> text(a[i]) } }
}

/** Übersetzt einen Oberflächentext; der deutsche Text ist der Schlüssel. */
fun tr(s: String): String = I18n.text(s)

/**
 * Wie [tr] für Wörter, die je nach Zusammenhang verschieden übersetzt werden (z. B. „Stift“ als Zeichenwerkzeug oder
 * als Eingabestift). Der Schlüssel ist „Zusammenhang␟Text“; fehlt er, gilt die Übersetzung des Textes allein.
 */
fun trc(context: String, s: String): String = I18n.contextText(context, s)

/** Wie [tr], mit Platzhaltern {1}, {2} … */
fun tr(s: String, vararg a: Any?): String = I18n.format(I18n.text(s), a)

/** Text, der mit den eingebetteten Schriften in eine PDF geschrieben wird: nur Sprachen in lateinischer Schrift, sonst Englisch. */
fun trp(s: String): String = I18n.pdfText(s)

fun trp(s: String, vararg a: Any?): String = I18n.format(I18n.pdfText(s), a)
