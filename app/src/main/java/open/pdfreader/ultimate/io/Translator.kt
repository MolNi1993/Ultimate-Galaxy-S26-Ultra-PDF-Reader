package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * V23: Übersetzen (online, ausdrücklich gewünscht).
 * Standard: Google Übersetzer – kostenlos, ohne Schlüssel, sehr gute Qualität für Französisch ↔ Deutsch.
 * Optional: DeepL mit eigenem kostenlosem API-Schlüssel (DeepL API Free, 500 000 Zeichen im Monat).
 * V31: Mistral (KI-Übersetzung aus Frankreich) mit kostenlosem Schlüssel ohne Kreditkarte; erster Ersatz vor Google.
 * Reihenfolge: gewählter Anbieter → Mistral → Google (DeepL → Mistral → Google). Anbieter ohne Schlüssel werden
 * übersprungen; schlägt einer fehl (Kontingent, Netz, Schlüssel), übernimmt der nächste.
 * Übertragen wird nur der ausgewählte Text – nie die PDF.
 */
object Translator {
    /** [fallbackNote]: warum ein früherer Anbieter nicht verwendet wurde (null = gewählter Anbieter hat übersetzt). */
    data class Result(val text: String, val source: String?, val provider: String, val fallbackNote: String? = null)

    /** HTTP-Fehler mit Statuscode (für die Ersatzreihenfolge). */
    class HttpError(val code: Int, message: String) : IllegalStateException(message)

    const val MISTRAL_MODEL = "mistral-large-latest"
    const val MISTRAL_MODEL_FALLBACK = "mistral-small-latest"

    private val ENGLISH = mapOf("de" to "German", "fr" to "French", "en" to "English", "lb" to "Luxembourgish",
        "pt" to "European Portuguese", "it" to "Italian", "es" to "Spanish", "nl" to "Dutch",
        "zh" to "Simplified Chinese", "hi" to "Hindi", "ar" to "Arabic", "bn" to "Bengali", "ru" to "Russian", "ur" to "Urdu")

    /** V48: Sprachen, die DeepL nicht anbietet – dort übernimmt der nächste Anbieter. */
    private val NO_DEEPL = setOf("lb", "hi", "bn", "ur")

    fun providerName(p: String) = when (p) { "deepl" -> "DeepL"; "mistral" -> "Mistral"; else -> "Google Übersetzer" }

    /** V31: Anbieter in der Reihenfolge, in der sie versucht werden (ohne Schlüssel bzw. nicht unterstützte Sprache: übersprungen). */
    fun order(provider: String, target: String, deeplKey: String, mistralKey: String): List<String> {
        val chain = when (provider) { "deepl" -> listOf("deepl", "mistral", "google"); "mistral" -> listOf("mistral", "google"); else -> listOf("google", "mistral") }
        return chain.filter { p -> when (p) {
            "deepl" -> deeplKey.isNotBlank() && target !in NO_DEEPL
            "mistral" -> mistralKey.isNotBlank() && target != "lb"   // Luxemburgisch: Google
            else -> true
        } }
    }

    val LANGUAGES = listOf("de" to tr("Deutsch"), "fr" to tr("Französisch"), "en" to tr("Englisch"), 
        "pt" to tr("Portugiesisch"), "it" to tr("Italienisch"), "es" to tr("Spanisch"), "nl" to tr("Niederländisch"),
        "zh" to tr("Chinesisch"), "hi" to tr("Hindi"), "ar" to tr("Arabisch"), "bn" to tr("Bengalisch"), "ru" to tr("Russisch"), "ur" to tr("Urdu"), "lb" to tr("Luxemburgisch"))

    fun languageName(code: String?) = LANGUAGES.firstOrNull { it.first.equals(code, true) }?.second ?: code?.uppercase() ?: "?"

    /** HTTP-POST (für Tests austauschbar): URL, Kopfzeilen, Formular → Antworttext. */
    var transport: (String, Map<String, String>, String) -> String = { url, headers, body -> post(url, headers, body) }

    /** Blockierend – nur außerhalb des Hauptthreads aufrufen. */
    fun translate(text: String, target: String, provider: String = "google", deeplKey: String = "", mistralKey: String = ""): Result {
        val t = text.trim()
        require(t.isNotEmpty()) { tr("Kein Text") }
        val parts = chunks(t, 4500)
        val chain = order(provider, target, deeplKey, mistralKey)
        val skipped = ArrayList<String>()
        if (provider != chain.first()) skipped.add("${providerName(provider)}: " + if (target == "lb") tr("kein Luxemburgisch") else if (provider == "deepl" && target in NO_DEEPL) tr("Sprache nicht unterstützt") else tr("kein Schlüssel"))
        var last: Exception? = null
        for (p in chain) {
            try {
                var src: String? = null
                val out = StringBuilder()
                for (part in parts) {
                    val r = when (p) { "deepl" -> deepl(part, target, deeplKey); "mistral" -> mistral(part, target, mistralKey); else -> google(part, target) }
                    if (out.isNotEmpty()) out.append('\n')
                    out.append(r.text); if (src == null) src = r.source
                }
                return Result(out.toString(), src, providerName(p), skipped.takeIf { it.isNotEmpty() }?.joinToString("; "))
            } catch (e: Exception) {
                last = e
                skipped.add("${providerName(p)}: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        throw last ?: IllegalStateException(tr("Kein Anbieter verfügbar"))
    }

    private fun form(vararg kv: Pair<String, String>) = kv.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }

    private fun google(text: String, target: String): Result {
        val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=${if (target == "zh") "zh-CN" else target}&dt=t"
        val body = transport(url, mapOf("Content-Type" to "application/x-www-form-urlencoded;charset=UTF-8"), form("q" to text))
        val root = JSONArray(body)
        val segs = root.getJSONArray(0)
        val sb = StringBuilder()
        for (i in 0 until segs.length()) segs.optJSONArray(i)?.optString(0)?.takeIf { it != "null" }?.let(sb::append)
        return Result(sb.toString(), root.optString(2).takeIf { it.isNotBlank() && it != "null" }, tr("Google Übersetzer"))
    }

    private fun deepl(text: String, target: String, key: String): Result {
        val host = if (key.endsWith(":fx")) "api-free.deepl.com" else "api.deepl.com"
        val body = transport("https://$host/v2/translate",
            mapOf("Authorization" to "DeepL-Auth-Key $key", "Content-Type" to "application/x-www-form-urlencoded"),
            form("text" to text, "target_lang" to if (target == "en") "EN-GB" else if (target == "pt") "PT-PT" else target.uppercase()))
        val tr = JSONObject(body).getJSONArray("translations").getJSONObject(0)
        return Result(tr.getString("text"), tr.optString("detected_source_language").lowercase().ifBlank { null }, "DeepL")
    }

    /**
     * V31: Mistral (OpenAI-kompatible Chat-Schnittstelle). Antwort als JSON mit erkannter Ausgangssprache und Übersetzung.
     * Kostenloser Schlüssel: console.mistral.ai (Telefonnummer, keine Kreditkarte).
     */
    private fun mistral(text: String, target: String, key: String): Result {
        val lang = ENGLISH[target] ?: target
        val system = "You are a professional translator. Translate the user's text into $lang. Keep the meaning, tone, line breaks and " +
            "formatting; translate everything, add nothing, explain nothing. If the text is already in $lang, return it unchanged. " +
            "Reply only with a JSON object: {\"source\": \"<ISO 639-1 code of the source language>\", \"translation\": \"<the translation>\"}."
        fun call(model: String): String {
            val body = JSONObject().put("model", model).put("temperature", 0.2)
                .put("response_format", JSONObject().put("type", "json_object"))
                .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", text)))
            return transport("https://api.mistral.ai/v1/chat/completions",
                mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json", "Accept" to "application/json"), body.toString())
        }
        // V47: Large → Medium → Small (im kostenlosen Plan ist Large meist nicht freigegeben); 402 = Kontingent leer → nächster Anbieter
        val models = KiClient.chain(KiClient.AUTO)
        var resp: String? = null
        for ((i, m) in models.withIndex()) {
            try { resp = call(m); KiClient.worked(m, KiClient.MISTRAL); break }
            catch (e: HttpError) { if (e.code in setOf(400, 401, 403, 404) && i + 1 < models.size) continue else throw e }
        }
        val answer = resp ?: throw HttpError(500, tr("Keine Antwort"))
        val content = JSONObject(answer).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
        val json = content.removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return try {
            val o = JSONObject(json)
            val tr = o.getString("translation").trim()
            require(tr.isNotEmpty())
            Result(tr, o.optString("source").lowercase().take(2).ifBlank { null }, "Mistral")
        } catch (_: Exception) {
            if (content.isBlank()) throw IllegalStateException(tr("Leere Antwort"))
            Result(content, null, "Mistral")
        }
    }

    /** Lange Texte an Absatz- bzw. Satzgrenzen teilen. */
    fun chunks(t: String, max: Int): List<String> {
        if (t.length <= max) return listOf(t)
        val out = ArrayList<String>(); var rest = t
        while (rest.length > max) {
            val cut = maxOf(rest.lastIndexOf('\n', max), rest.lastIndexOf(". ", max) + 1, rest.lastIndexOf(' ', max)).takeIf { it > max / 3 } ?: max
            out.add(rest.substring(0, cut).trim()); rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out
    }

    private fun post(url: String, headers: Map<String, String>, body: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) PDFReader/" + open.pdfreader.ultimate.BuildConfig.VERSION_NAME)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw HttpError(code, when (code) {
                401, 403 -> tr("Zugriff verweigert (Schlüssel prüfen)")
                402 -> tr("Kostenloses Kontingent aufgebraucht")
                429 -> tr("Zu viele Anfragen bzw. Kontingent erschöpft")
                456 -> tr("Monatskontingent von DeepL aufgebraucht")
                else -> tr("Fehler {1}", code)
            })
            return text
        } finally { c.disconnect() }
    }
}
