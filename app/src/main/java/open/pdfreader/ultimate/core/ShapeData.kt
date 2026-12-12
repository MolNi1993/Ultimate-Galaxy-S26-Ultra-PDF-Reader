package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import org.json.JSONObject

/** V16: Zusatzangaben einer Form im JSON-Feld [Shape.data] (Notizsymbol, Textausrichtung, Druck, Legende …). */
object ShapeData {
    fun obj(data: String): JSONObject = try { if (data.isBlank()) JSONObject() else JSONObject(data) } catch (_: Exception) { JSONObject() }
    fun str(data: String, key: String): String? = obj(data).optString(key, "").takeIf { it.isNotEmpty() }
    fun int(data: String, key: String, def: Int = 0): Int = obj(data).optInt(key, def)
    fun with(data: String, vararg kv: Pair<String, Any?>): String {
        val o = obj(data)
        for ((k, v) in kv) if (v == null) o.remove(k) else o.put(k, v)
        return if (o.length() == 0) "" else o.toString()
    }

    fun noteIcon(s: Shape) = str(s.data, "icon") ?: "Comment"

    /**
     * V34 (Punkt 3): Spoiler – ein Rechteck, dessen Text (z. B. die Lösung einer Aufgabe) verdeckt ist und erst beim
     * Antippen erscheint. In der PDF: /Square mit /Contents = Lösung, /Subj „Spoiler“ und LMData {"spoiler":1}.
     */
    fun spoiler(s: Shape) = s.kind == ShapeKind.RECT && int(s.data, "spoiler") == 1
    fun asSpoiler(data: String) = with(data, "spoiler" to 1)
    /** Bezeichnung einer Form in Listen und Meldungen. */
    fun label(s: Shape) = when {
        spoiler(s) -> "Spoiler"
        s.kind == ShapeKind.INK && s.highlighter -> tr("Marker (Freihand)")
        else -> s.kind.label
    }
    /** V34: Spoiler-Text in Listen nicht verraten. */
    val HIDDEN: String get() = tr("(Lösung verborgen)")
    fun hAlign(s: Shape) = int(s.data, "ha")
    fun vAlign(s: Shape) = int(s.data, "va")

    /** Breitenfaktor für einen Druckwert 0..1 (mittlerer Druck ≈ normale Breite). */
    fun pressureFactor(p: Float) = 0.35f + 1.3f * p.coerceIn(0f, 1f)

    /** Druckwerte je Strich (0..1) oder null. */
    fun pressure(s: Shape): List<FloatArray>? {
        val a = obj(s.data).optJSONArray("pr") ?: return null
        return List(a.length()) { i -> a.optJSONArray(i)?.let { r -> FloatArray(r.length()) { r.optDouble(it, 0.5).toFloat() } } ?: FloatArray(0) }
    }
    fun withPressure(data: String, pr: List<FloatArray>?): String =
        with(data, "pr" to pr?.let { l -> org.json.JSONArray().apply { l.forEach { st -> put(org.json.JSONArray().apply { st.forEach { put((it * 1000).toInt() / 1000.0) } }) } } })

    /** Legende: Pfeilspitze, Knick (Benutzerraum) oder null. */
    fun callout(s: Shape): FloatArray? {
        val a = obj(s.data).optJSONArray("callout") ?: return null
        if (a.length() < 4) return null
        return FloatArray(a.length()) { a.optDouble(it).toFloat() }
    }
    fun withCallout(data: String, pts: FloatArray?): String =
        with(data, "callout" to pts?.let { p -> org.json.JSONArray().apply { p.forEach { put(it.toDouble()) } } })

    // ------------------------------------------------------------------ V17 (Xodo „Zeichnen“, „Ausfüllen und Unterschreiben“)

    /** Strichstil: 0 durchgezogen, 1 gestrichelt (PDF /BS /S /D). */
    fun dash(s: Shape) = int(s.data, "dash")
    /** Wolkenrand bei Rechteck/Ellipse (PDF /BE /S /C); Polygone mit Wolkenrand sind [ShapeKind.CLOUD]. */
    fun cloudy(s: Shape) = s.kind == ShapeKind.CLOUD || int(s.data, "cloud") == 1

    /** PDF-Linienenden (/LE). */
    val LINE_ENDS = listOf("None", "OpenArrow", "ClosedArrow", "ROpenArrow", "RClosedArrow", "Butt", "Circle", "Diamond", "Square", "Slash")
    fun lineStart(s: Shape): String = str(s.data, "ls") ?: "None"
    fun lineEnd(s: Shape): String = str(s.data, "le") ?: if (s.kind == ShapeKind.ARROW) "OpenArrow" else "None"

    /** Text mit Zeichenabstand (Xodo „Abstandstext“): zusätzlicher Abstand je Zeichen in pt, oder null. */
    fun spacing(s: Shape): Float? = obj(s.data).takeIf { it.has("spacing") }?.optDouble("spacing", 0.0)?.toFloat()
    /** Datumsfeld: Muster (SimpleDateFormat) bzw. Zeitpunkt. */
    fun dateFormat(s: Shape): String? = str(s.data, "date")
    fun dateMillis(s: Shape): Long = obj(s.data).optLong("ts", 0L)
    /** Erweitertes Textformat: fett/kursiv/unterstrichen. */
    fun bold(s: Shape) = int(s.data, "b") == 1
    fun italic(s: Shape) = int(s.data, "i") == 1
    fun underline(s: Shape) = int(s.data, "u") == 1
    fun rich(s: Shape) = int(s.data, "rich") == 1

    /** Ausfüllzeichen (Xodo/Acrobat FILL_CHECK, FILL_CROSS, FILL_DOT): "check", "cross", "dot" oder null. */
    fun fillMark(s: Shape): String? = if (s.kind == ShapeKind.STAMP) str(s.data, "fill") else null
    val FILL_MARKS = listOf("check", "cross", "dot")
}
