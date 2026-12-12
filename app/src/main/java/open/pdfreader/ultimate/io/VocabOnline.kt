package open.pdfreader.ultimate.io

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * V27: Online-Rückgriff für „Zu Vokabel umwandeln“, wenn ein Wort im Offline-Wörterbuch fehlt:
 * französisches Wiktionary (fr.wiktionary.org, kostenlos, ohne Schlüssel). Gesendet wird nur das Wort.
 * Erkannt werden Flexionsseiten („''Pluriel de'' [[attribution]]“, „{{fr-verbe-flexion|étaler|…}}“);
 * hat das Wort einen eigenen Eintrag (Nomen, Verb …), ist es selbst die Grundform.
 */
object VocabOnline {
    /** Austauschbar für Tests: URL → Antworttext. */
    var transport: (String) -> String = { url ->
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 7000
        c.setRequestProperty("User-Agent", "PDFReader/" + open.pdfreader.ultimate.BuildConfig.VERSION_NAME + " (Android; dictionary form lookup)")
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("Wiktionary: HTTP ${c.responseCode}")
            c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    fun url(word: String) = "https://fr.wiktionary.org/w/api.php?action=parse&format=json&formatversion=2&prop=wikitext&redirects=1&page=" +
        URLEncoder.encode(word, "UTF-8")

    /** Grundform oder null (unbekannt/kein Netz). */
    fun lemma(word: String): String? {
        for (w in listOf(word, word.lowercase()).distinct()) {
            val json = JSONObject(transport(url(w)))
            if (json.has("error")) continue
            val wt = json.optJSONObject("parse")?.optString("wikitext").orEmpty()
            parse(wt, w)?.let { DebugLog.i("Vokabel online: $w → $it"); return it }
        }
        return null
    }

    private val SECTION = Regex("""==\s*\{\{langue\|fr\}\}\s*==""")
    private val NEXT_LANG = Regex("""\n==\s*\{\{langue\|""")
    private val VERB_FLEXION = Regex("""\{\{fr-verbe-flexion\|(?:[^|}=]*=[^|}]*\|)*([^|}=]+)""")
    private val DEF_OF = Regex("""^#\s*''[^\n]*?(?:\bde|\bd[’'])\s*''\s*\[\[([^\]|#]+)""", RegexOption.MULTILINE)
    private val OWN_ENTRY = Regex("""===\s*\{\{S\|(nom|verbe|adjectif|adverbe|locution[^|}]*|préposition|conjonction|pronom|interjection)\|fr(\|num=\d+)?\}\}""")

    /** Wikitext einer Wiktionary-Seite auswerten (nur der französische Abschnitt). */
    fun parse(wikitext: String, word: String): String? {
        val m = SECTION.find(wikitext) ?: return null
        val rest = wikitext.substring(m.range.last + 1)
        val fr = NEXT_LANG.find(rest)?.let { rest.substring(0, it.range.first) } ?: rest
        VERB_FLEXION.find(fr)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        DEF_OF.find(fr)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        if (OWN_ENTRY.containsMatchIn(fr)) return word
        return null
    }
}
