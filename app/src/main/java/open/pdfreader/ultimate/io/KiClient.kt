package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * V46/V47: KI-Assistent – Chat-Schnittstelle von Mistral und (V47) Google Gemini (OpenAI-kompatibler Endpunkt).
 * Gesendet wird nur Text (Auszüge aus der PDF und die Frage), nie die PDF-Datei.
 *
 * Anbieter („ki_provider“): „Automatisch“ = Mistral, bei Ablehnung Gemini; oder nur Mistral bzw. nur Gemini.
 * - Mistral: Modell „Automatisch“ = Large, dann Medium, dann Small. Lehnt Mistral ein Modell ab (400/401/403/404, z. B.
 *   „This model is not available in your subscription tier.“), versucht die App das nächstkleinere; das erste
 *   funktionierende wird 3 Tage gemerkt. Fehler 402 (kostenloses Monatskontingent aufgebraucht) betrifft das ganze Konto:
 *   dann gleich Gemini, und Mistral wird für 6 Stunden übersprungen.
 * - Gemini: Flash-Modelle (kostenloser Tarif von Google AI Studio), bei Ablehnung bzw. Kontingent das nächste.
 * - Abstand zwischen Anfragen (Mistral 1,1 s, Gemini 2 s); bei 429/5xx bis zu drei Wiederholungen mit Wartezeit.
 * - [chat] mit onDelta: Antwort wird gestreamt (Server-Sent Events).
 */
object KiClient {
    const val URL_CHAT = "https://api.mistral.ai/v1/chat/completions"
    const val URL_GEMINI = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"

    const val MISTRAL = "mistral"
    const val GEMINI = "gemini"
    /** Modell bzw. Anbieter automatisch wählen. */
    const val AUTO = "auto"

    const val DEFAULT_MODEL = "mistral-large-latest"
    const val MEDIUM_MODEL = "mistral-medium-latest"
    const val FALLBACK_MODEL = "mistral-small-latest"
    /** Mistral vom größten zum kleinsten Modell. */
    val CHAIN = listOf(DEFAULT_MODEL, MEDIUM_MODEL, FALLBACK_MODEL)
    /** Gemini: aktuelles Flash, dann feste Flash- und Flash-Lite-Modelle (kostenloser Tarif). */
    val GEMINI_CHAIN = listOf("gemini-flash-latest", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite")

    val MODELS = listOf(
        AUTO to tr("Automatisch (bestes verfügbares Modell)"),
        DEFAULT_MODEL to tr("Mistral Large (beste Qualität)"),
        MEDIUM_MODEL to tr("Mistral Medium (ausgewogen)"),
        FALLBACK_MODEL to tr("Mistral Small (am schnellsten)"),
    )

    fun label(model: String?): String = when {
        model == null -> tr("KI")
        model == DEFAULT_MODEL -> "Mistral Large"; model == MEDIUM_MODEL -> "Mistral Medium"; model == FALLBACK_MODEL -> "Mistral Small"
        model.startsWith("gemini") -> "Gemini " + model.removePrefix("gemini-").removeSuffix("-latest").replace('-', ' ')
            .split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        else -> model
    }

    /** Einstellungen für eine Anfrage. */
    data class Config(
        val mistralKey: String,
        val mistralModel: String = AUTO,
        val geminiKey: String = "",
        val geminiModel: String = AUTO,
        val provider: String = AUTO,
    )

    data class Msg(val role: String, val content: String)

    /** [detail] = Originaltext des Anbieters (falls vorhanden). */
    class KiError(message: String, val code: Int = 0, val detail: String? = null) : IOException(message)

    /** Testhaken: ersetzt die Netzwerkanfrage (Anfrage-JSON → Antworttext des Modells); [lastUrl] nennt den Anbieter. */
    @JvmStatic var testTransport: ((JSONObject) -> String)? = null
    /** Zuletzt gesendete Anfrage und Adresse (für Tests). */
    @Volatile var lastRequest: JSONObject? = null
        private set
    @Volatile var lastUrl: String? = null
        private set
    /** Modell und Anbieter, die die letzte Anfrage beantwortet haben. */
    @Volatile var lastModel: String? = null
        private set
    @Volatile var lastProvider: String? = null
        private set
    /** Warum der bevorzugte Anbieter nicht geantwortet hat (z. B. „Mistral: Kontingent aufgebraucht“), sonst null. */
    @Volatile var lastSwitchNote: String? = null
        private set

    @Volatile private var lastCall = 0L
    private val lock = Any()

    // ------------------------------------------------------------------ Gemerktes (Modell, übersprungener Anbieter)

    private var sp: SharedPreferences? = null
    private const val REMEMBER_MS = 3L * 24 * 3600 * 1000
    private const val SKIP_MS = 6L * 3600 * 1000

    /** Einstellungen anhängen (gemerktes Modell, vorübergehend übersprungener Anbieter). */
    fun attach(prefs: SharedPreferences) { sp = prefs }

    private fun keyOk(provider: String) = if (provider == GEMINI) "ki_model_ok_gemini" else "ki_model_ok"

    /** Zuletzt funktionierendes Modell des Anbieters (höchstens 3 Tage alt), sonst null. */
    fun remembered(provider: String = MISTRAL, now: Long = System.currentTimeMillis()): String? {
        val v = sp?.getString(keyOk(provider), null) ?: return null
        val m = v.substringBefore('|'); val t = v.substringAfter('|', "0").toLongOrNull() ?: 0L
        val list = if (provider == GEMINI) GEMINI_CHAIN else CHAIN
        return m.takeIf { it in list && now - t in 0 until REMEMBER_MS }
    }

    /** Modell hat geantwortet – merken. */
    fun worked(model: String, provider: String = if (model.startsWith("gemini")) GEMINI else MISTRAL) {
        sp?.edit()?.putString(keyOk(provider), "$model|${System.currentTimeMillis()}")?.apply()
    }

    /** Mistral wird bis zu diesem Zeitpunkt übersprungen (nach Fehler 402), 0 = nicht. */
    fun mistralSkippedUntil(): Long = sp?.getLong("ki_skip_mistral_until", 0L) ?: 0L
    private fun skipMistral() { sp?.edit()?.putLong("ki_skip_mistral_until", System.currentTimeMillis() + SKIP_MS)?.apply() }
    fun clearSkip() { sp?.edit()?.remove("ki_skip_mistral_until")?.apply() }

    /** Reihenfolge der Mistral-Modelle: gewähltes, dann die kleineren; „Automatisch“ beginnt beim gemerkten. */
    fun chain(model: String): List<String> {
        val start = if (model.isBlank() || model == AUTO) remembered(MISTRAL) ?: DEFAULT_MODEL else model
        val i = CHAIN.indexOf(start)
        return if (i < 0) listOf(start) + CHAIN else CHAIN.drop(i)
    }

    /** Reihenfolge der Gemini-Modelle. */
    fun geminiChain(model: String): List<String> {
        val start = if (model.isBlank() || model == AUTO) remembered(GEMINI) ?: GEMINI_CHAIN.first() else model
        val i = GEMINI_CHAIN.indexOf(start)
        return if (i < 0) listOf(start) + GEMINI_CHAIN else GEMINI_CHAIN.drop(i)
    }

    /** Anbieter in der Reihenfolge der Versuche (nur mit Schlüssel). */
    fun providers(cfg: Config, now: Long = System.currentTimeMillis()): List<String> = when (cfg.provider) {
        MISTRAL -> listOf(MISTRAL)
        GEMINI -> listOf(GEMINI)
        else -> {
            val m = cfg.mistralKey.isNotBlank(); val g = cfg.geminiKey.isNotBlank()
            when {
                m && g && mistralSkippedUntil() > now -> listOf(GEMINI, MISTRAL)
                m && g -> listOf(MISTRAL, GEMINI)
                g -> listOf(GEMINI)
                else -> listOf(MISTRAL)
            }
        }
    }

    /** Fehlertext des Anbieters ({"message": …}, {"detail": …}, {"error": {"message": …}}, auch als Liste), sonst null. */
    fun errorText(body: String): String? = try {
        val t = body.trim()
        val o: JSONObject = if (t.startsWith("[")) JSONArray(t).optJSONObject(0) ?: JSONObject() else JSONObject(t)
        val e = o.optJSONObject("error")
        val d = e?.opt("message") ?: o.opt("message") ?: o.opt("detail")
        when (d) {
            is String -> d
            is JSONArray -> (0 until d.length()).mapNotNull { d.optJSONObject(it)?.optString("msg")?.takeIf { s -> s.isNotBlank() } ?: d.optString(it) }.joinToString("; ")
            is JSONObject -> d.optString("message").ifBlank { d.toString() }
            else -> null
        }?.trim()?.take(240)?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) { body.trim().take(160).takeIf { it.isNotEmpty() && !it.startsWith("<") } }

    /** V46: alte Form (nur Mistral). */
    fun chat(
        key: String, model: String, messages: List<Msg>, json: Boolean = false, temperature: Double = 0.3, maxTokens: Int? = null,
        cancel: AtomicBoolean? = null, onDelta: ((String) -> Unit)? = null,
    ): String = chat(Config(mistralKey = key, mistralModel = model, provider = MISTRAL), messages, json, temperature, maxTokens, cancel, onDelta)

    /**
     * Anfrage an das Modell; Rückgabe = Antworttext. [json] = Antwort als JSON-Objekt (Mistral erzwingt es, Gemini über
     * die Anweisung). [cancel] bricht ab (auch während des Streamens) – dann [KiError] „Abgebrochen“.
     */
    fun chat(
        cfg: Config,
        messages: List<Msg>,
        json: Boolean = false,
        temperature: Double = 0.3,
        maxTokens: Int? = null,
        cancel: AtomicBoolean? = null,
        onDelta: ((String) -> Unit)? = null,
    ): String {
        val order = providers(cfg)
        val notes = ArrayList<String>()
        var last: KiError? = null
        lastSwitchNote = null
        for ((pi, p) in order.withIndex()) {
            val key = if (p == GEMINI) cfg.geminiKey else cfg.mistralKey
            if (key.isBlank()) {
                if (order.size == 1) throw KiError(if (p == GEMINI) tr("Kein Gemini-Schlüssel eingetragen.") else tr("Kein Mistral-Schlüssel eingetragen."), 401)
                continue
            }
            try {
                val r = withProvider(p, key, if (p == GEMINI) cfg.geminiModel else cfg.mistralModel, messages, json, temperature, maxTokens, cancel, onDelta)
                lastSwitchNote = notes.takeIf { it.isNotEmpty() }?.joinToString("; ")
                if (p == MISTRAL) clearSkip()
                return r
            } catch (e: KiError) {
                if (e.code == 0 || cancel?.get() == true) throw e   // Netzwerk, Abbruch: anderer Anbieter hilft nicht
                last = e
                val name = if (p == GEMINI) "Gemini" else "Mistral"
                notes.add("$name: " + when (e.code) { 402 -> tr("Kontingent aufgebraucht"); 401, 403 -> "abgelehnt"; 429 -> tr("zu viele Anfragen"); else -> tr("Fehler {1}", e.code) })
                if (p == MISTRAL && e.code == 402) skipMistral()
                if (pi + 1 < order.size) DebugLog.w("KI: $name nicht verfügbar (${e.code}: ${e.detail ?: e.message}) → ${order[pi + 1]}")
            }
        }
        val e = last ?: throw KiError(tr("Kein KI-Schlüssel eingetragen."), 401)
        if (order.size > 1) throw KiError(tr("Kein KI-Anbieter hat geantwortet ({1}). {2}", notes.joinToString("; "), e.message), e.code, e.detail)
        throw e
    }

    /** Ein Anbieter mit seiner Modellreihenfolge. */
    private fun withProvider(
        p: String, key: String, model: String, messages: List<Msg>, json: Boolean, temperature: Double, maxTokens: Int?,
        cancel: AtomicBoolean?, onDelta: ((String) -> Unit)?,
    ): String {
        val gemini = p == GEMINI
        val url = if (gemini) URL_GEMINI else URL_CHAT
        fun body(m: String) = JSONObject().put("model", m).put("temperature", temperature)
            .put("messages", JSONArray().apply { messages.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) } })
            .apply {
                // Gemini (OpenAI-kompatibel): JSON nur über die Anweisung; „json_object“ ist dort nicht zugesichert
                if (json && !gemini) put("response_format", JSONObject().put("type", "json_object"))
                if (maxTokens != null) put("max_tokens", maxTokens)
                if (onDelta != null && testTransport == null) put("stream", true)
            }
        val models = if (gemini) geminiChain(model) else chain(model)
        var i = 0
        var attempt = 0
        var first: KiError? = null
        while (true) {
            if (cancel?.get() == true) throw KiError(tr("Abgebrochen"))
            val m = models[i]
            val b = body(m)
            lastRequest = b; lastUrl = url
            try {
                val r = testTransport?.let { t -> t(b).also { onDelta?.invoke(it) } }
                    ?: run { pace(gemini); if (onDelta != null) stream(url, key, b, cancel, onDelta) else parse(post(url, key, b, cancel)) }
                lastModel = m; lastProvider = p
                if (model.isBlank() || model == AUTO || i > 0) worked(m, p)
                if (i > 0) DebugLog.i("KI: beantwortet von $m (${models.take(i).joinToString()} nicht verfügbar)")
                return r
            } catch (e: KiError) {
                when {
                    e.code == 402 -> throw e   // Konto ohne Guthaben/Kontingent: kleineres Modell hilft nicht
                    // Modell nicht verfügbar bzw. abgelehnt (bei Gemini auch Kontingent je Modell) → nächstes Modell
                    (e.code in setOf(400, 401, 403, 404) || (gemini && e.code == 429 && attempt >= 1)) && i + 1 < models.size -> {
                        if (first == null) first = e
                        DebugLog.w("KI: $m abgelehnt (${e.code}: ${e.detail ?: e.message}) → ${models[i + 1]}")
                        i++; attempt = 0
                    }
                    (e.code == 429 || e.code in 500..599) && attempt < 3 -> {
                        val wait = (if (gemini) 4000L else 2000L) shl attempt
                        DebugLog.w("KI: ${e.code}, neuer Versuch in $wait ms")
                        var waited = 0L
                        while (waited < wait) { if (cancel?.get() == true) throw KiError(tr("Abgebrochen")); Thread.sleep(200); waited += 200 }
                        attempt++
                    }
                    (e.code == 401 || e.code == 403) && models.size > 1 -> {
                        val name = if (gemini) "Gemini" else "Mistral"
                        throw KiError(tr("{1} lehnt die Anfrage für alle Modelle ab ({2}", name, e.code) + ((e.detail ?: first?.detail)?.let { ": $it" } ?: "") +
                            tr("). Schlüssel und Tarif prüfen."), e.code, e.detail ?: first?.detail)
                    }
                    else -> throw e
                }
            }
        }
    }

    private fun pace(gemini: Boolean) = synchronized(lock) {
        val minGap = if (gemini) 2000L else 1100L
        val gap = System.currentTimeMillis() - lastCall
        if (gap < minGap) Thread.sleep(minGap - gap)
        lastCall = System.currentTimeMillis()
    }

    private fun parse(resp: String): String {
        val o = try { JSONObject(resp) } catch (_: Exception) { throw KiError(tr("Unerwartete Antwort der KI"), 500) }
        val content = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
        if (content.isBlank()) throw KiError(tr("Leere Antwort der KI"), 500)
        return content.trim()
    }

    private fun open(url: String, key: String, body: JSONObject, stream: Boolean): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 15_000; c.readTimeout = if (stream) 90_000 else 180_000
        c.setRequestProperty("Authorization", "Bearer $key")
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", if (stream) "text/event-stream" else "application/json")
        c.setRequestProperty("User-Agent", "PDFReader/" + open.pdfreader.ultimate.BuildConfig.VERSION_NAME)
        try {
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        } catch (e: UnknownHostException) { c.disconnect(); throw KiError(tr("Keine Internetverbindung.")) }
        catch (e: SocketTimeoutException) { c.disconnect(); throw KiError(tr("Zeitüberschreitung beim Senden.")) }
        catch (e: IOException) { c.disconnect(); throw KiError(tr("Verbindung fehlgeschlagen: {1}", e.message)) }
        return c
    }

    private fun check(c: HttpURLConnection) {
        val code = try { c.responseCode } catch (e: IOException) { throw KiError(tr("Keine Antwort der KI ({1}).", e.message)) }
        if (code in 200..299) return
        val err = c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val gemini = c.url.host.contains("googleapis")
        val name = if (gemini) "Gemini" else "Mistral"
        DebugLog.w("KI: $name HTTP $code ${err.take(300)}")
        val text = errorText(err)
        throw KiError(when (code) {
            401, 403 -> tr("{1} lehnt die Anfrage ab ({2}", name, code) + (text?.let { ": $it" } ?: "") + ")."
            402 -> tr("{1}: kostenloses Kontingent aufgebraucht bzw. kein Guthaben (402)", name) + (text?.let { ": $it" } ?: "") + "."
            429 -> tr("{1}: zu viele Anfragen bzw. Kontingent erschöpft – bitte kurz warten", name) + (text?.let { " ($it)" } ?: "") + "."
            413 -> tr("Der Text ist zu lang für eine Anfrage.")
            400, 404, 422 -> tr("{1} hat die Anfrage abgelehnt ({2}", name, code) + (text?.let { ": $it" } ?: "") + ")."
            else -> tr("{1} meldet Fehler {2}", name, code) + (text?.let { ": $it" } ?: "") + "."
        }, code, text)
    }

    private fun post(url: String, key: String, body: JSONObject, cancel: AtomicBoolean?): String {
        val c = open(url, key, body, false)
        try {
            check(c)
            if (cancel?.get() == true) throw KiError(tr("Abgebrochen"))
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: SocketTimeoutException) { throw KiError(tr("Zeitüberschreitung – die KI antwortet nicht.")) }
        finally { c.disconnect() }
    }

    /** Server-Sent Events: „data: {…}“-Zeilen mit choices[0].delta.content, Ende „data: [DONE]“. */
    private fun stream(url: String, key: String, body: JSONObject, cancel: AtomicBoolean?, onDelta: (String) -> Unit): String {
        val c = open(url, key, body, true)
        val sb = StringBuilder()
        try {
            check(c)
            c.inputStream.bufferedReader(Charsets.UTF_8).use { r ->
                while (true) {
                    if (cancel?.get() == true) throw KiError(tr("Abgebrochen"))
                    val line = r.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.substring(5).trim()
                    if (data == "[DONE]") break
                    val o = try { JSONObject(data) } catch (_: Exception) { continue }
                    val d = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta")?.optString("content").orEmpty()
                    if (d.isNotEmpty()) { sb.append(d); onDelta(sb.toString()) }
                }
            }
        } catch (e: SocketTimeoutException) {
            if (sb.isEmpty()) throw KiError(tr("Zeitüberschreitung – die KI antwortet nicht."))
        } finally { c.disconnect() }
        if (sb.isBlank()) throw KiError(tr("Leere Antwort der KI"), 500)
        return sb.toString().trim()
    }
}
