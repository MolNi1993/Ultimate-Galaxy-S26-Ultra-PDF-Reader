package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import open.pdfreader.ultimate.i18n.trp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.LruCache
import org.json.JSONArray
import open.pdfreader.ultimate.core.StampLook
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Stempel: Titel (z. B. „GENEHMIGT“), optionale zweite Zeile mit Platzhaltern {datum}, {zeit}, {autor}. */
data class StampSpec(
    val id: String, val title: String, val sub: String, val color: Int, val builtin: Boolean = false,
    /** V17 (Xodo): Form 0 Kasten, 1 Spitze links, 2 Spitze rechts; Grundfarbe; Datum/Zeit als zweite Zeile; Zeichen (check/cross). */
    val form: Int = 0, val bg: Int? = null, val date: Boolean = false, val time: Boolean = false, val glyph: String = "",
) {
    fun json(): JSONObject = JSONObject().put("id", id).put("title", title).put("sub", sub).put("color", color)
        .put("form", form).put("bg", bg ?: JSONObject.NULL).put("date", date).put("time", time).put("glyph", glyph)

    /** Zweite Zeile mit eingesetzten Werten (V17: Datum/Zeit wie Xodo, deutsch formatiert). */
    fun subResolved(author: String, now: Long = System.currentTimeMillis()): String {
        val dt = listOfNotNull(
            if (date) SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(now)) else null,
            if (time) SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(now)) else null,
        ).joinToString(", ")
        val base = sub
            .replace("{datum}", SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(now)))
            .replace("{zeit}", SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(now)))
            .replace("{autor}", author.ifBlank { "" })
            .replace(Regex("""\s+"""), " ").trim()
            .removePrefix("·").removeSuffix("·").trim()
        return listOf(base, dt).filter { it.isNotBlank() }.joinToString(" · ")
    }

    fun glyphLabel() = when (glyph) { "check" -> tr("Häkchen"); "cross" -> tr("Kreuz"); else -> title }

    /** Breite der Vorschau (Pixel) zu einer Höhe: lange Texte breiter, Zeichen quadratisch. */
    fun previewWidth(maxPx: Int): Int = if (glyph.isNotEmpty()) (maxPx * 0.32f).toInt() else
        (maxPx * (0.45f + 0.55f * (title.length.coerceAtMost(22) / 22f)) + (if (form != 0) maxPx * 0.12f else 0f)).toInt().coerceAtMost(maxPx)

    /** Breite auf der Seite (pt) zu einer Höhe. */
    fun previewWidthPt(h: Float): Float = (h * (1.6f + title.length * 0.42f) + (if (form != 0) h * 0.45f else 0f)).coerceIn(h * 1.8f, h * 9f)

    companion object {
        fun from(o: JSONObject) = StampSpec(o.optString("id", UUID.randomUUID().toString()), o.optString("title"), o.optString("sub"), o.optInt("color", Color.RED),
            form = o.optInt("form", 0), bg = if (o.has("bg") && !o.isNull("bg")) o.optInt("bg") else null, date = o.optBoolean("date"), time = o.optBoolean("time"),
            glyph = o.optString("glyph"))
    }
}

/**
 * Unterschrift: gezeichnet (Striche, normiert auf 0..1 im Kasten w×h, y nach unten) oder getippt (Text + Schrift).
 */
data class SignatureSpec(
    val id: String, val strokes: List<FloatArray>, val w: Float, val h: Float,
    val text: String = "", val font: String = "Serif kursiv", val color: Int = Color.rgb(13, 71, 161), val width: Float = 1.6f,
    val image: String = "",
) {
    val typed get() = strokes.isEmpty() && text.isNotBlank()
    val aspect get() = if (h > 0f) w / h else 3f

    fun json(): JSONObject = JSONObject().put("id", id).put("w", w.toDouble()).put("h", h.toDouble()).put("text", text).put("font", font)
        .put("color", color).put("width", width.toDouble()).put("signatureImage", image)
        .put("strokes", JSONArray().apply { strokes.forEach { a -> put(JSONArray().apply { a.forEach { put(it.toDouble()) } }) } })

    companion object {
        fun from(o: JSONObject): SignatureSpec? = try {
            val sa = o.optJSONArray("strokes") ?: JSONArray()
            SignatureSpec(o.optString("id", UUID.randomUUID().toString()),
                List(sa.length()) { i -> val a = sa.getJSONArray(i); FloatArray(a.length()) { a.getDouble(it).toFloat() } },
                o.optDouble("w", 3.0).toFloat(), o.optDouble("h", 1.0).toFloat(), o.optString("text"), o.optString("font", "Serif kursiv"),
                o.optInt("color", Color.rgb(13, 71, 161)), o.optDouble("width", 1.6).toFloat(), o.optString("signatureImage"))
        } catch (_: Exception) { null }
    }
}

/** Stempel- und Unterschriftenbibliothek sowie eingefügte Bilder (App-Speicher). */
object Library {
    /** V17: Standardstempel wie Xodo (deutsche Beschriftung, Reihenfolge der Stempelseite). */
    val BUILTIN_STAMPS = run {
        val g = StampLook.GREEN; val b = StampLook.BLUE; val r = StampLook.RED
        listOf(
            StampSpec("x-approved", trp("GENEHMIGT"), "", g, true), StampSpec("x-asis", trp("UNVERÄNDERT"), "", b, true),
            StampSpec("x-completed", trp("ABGESCHLOSSEN"), "", g, true), StampSpec("x-confidential", trp("VERTRAULICH"), "", b, true),
            StampSpec("x-departmental", trp("ABTEILUNGS"), "", b, true), StampSpec("x-draft", trp("ENTWURF"), "", b, true),
            StampSpec("x-experimental", trp("EXPERIMENTELL"), "", b, true), StampSpec("x-expired", trp("ABGELAUFEN"), "", r, true),
            StampSpec("x-final", trp("FINAL"), "", g, true), StampSpec("x-forcomment", trp("ZUM KOMMENTIEREN"), "", b, true),
            StampSpec("x-forpublic", trp("FÜR DIE ÖFFENTLICHE VERÖFFENTLICHUNG"), "", b, true), StampSpec("x-info", trp("NUR ZUR INFORMATION"), "", b, true),
            StampSpec("x-notapproved", trp("ABGELEHNT"), "", r, true), StampSpec("x-notforpublic", trp("NICHT FÜR DIE ÖFFENTLICHE VERÖFFENTLICHUNG"), "", b, true),
            StampSpec("x-prelim", trp("VORLÄUFIGE ERGEBNISSE"), "", b, true), StampSpec("x-sold", trp("VERKAUFT"), "", b, true),
            StampSpec("x-topsecret", trp("TOP SECRET"), "", b, true), StampSpec("x-void", trp("UNGÜLTIG"), "", r, true),
            StampSpec("x-signhere", trp("HIER UNTERSCHREIBEN"), "", 0xFFFFFFFF.toInt(), true, form = 1, bg = 0xFFD9433A.toInt()),
            StampSpec("x-witness", trp("GESEHEN"), "", 0xFF2E3A00.toInt(), true, form = 1, bg = 0xFFF4E838.toInt()),
            StampSpec("x-initial", trp("HIER ABZEICHNEN"), "", 0xFFFFFFFF.toInt(), true, form = 1, bg = 0xFF6A5ACD.toInt()),
            StampSpec("x-check", "", "", 0xFF2E9D3A.toInt(), true, glyph = "check"),
            StampSpec("x-cross", "", "", 0xFFE53935.toInt(), true, glyph = "cross"),
        )
    }

    private fun sp(ctx: Context) = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)

    // ---------------------------------------------------------------- Stempel

    fun customStamps(ctx: Context): List<StampSpec> = try {
        val a = JSONArray(sp(ctx).getString("stamps", "[]")); List(a.length()) { StampSpec.from(a.getJSONObject(it)) }
    } catch (_: Exception) { emptyList() }

    fun saveCustomStamps(ctx: Context, l: List<StampSpec>) = sp(ctx).edit().putString("stamps", JSONArray().apply { l.forEach { put(it.json()) } }.toString()).apply()

    fun allStamps(ctx: Context) = customStamps(ctx) + BUILTIN_STAMPS

    fun putStamp(ctx: Context, s: StampSpec) {
        val l = customStamps(ctx).toMutableList()
        val i = l.indexOfFirst { it.id == s.id }
        if (i >= 0) l[i] = s.copy(builtin = false) else l.add(0, s.copy(builtin = false))
        saveCustomStamps(ctx, l)
    }

    fun deleteStamp(ctx: Context, id: String) = saveCustomStamps(ctx, customStamps(ctx).filter { it.id != id })

    fun duplicateStamp(ctx: Context, s: StampSpec): StampSpec {
        val n = s.copy(id = UUID.randomUUID().toString(), title = s.title, builtin = false)
        val l = customStamps(ctx).toMutableList()
        val i = l.indexOfFirst { it.id == s.id }
        l.add(if (i >= 0) i + 1 else 0, n)
        saveCustomStamps(ctx, l)
        return n
    }

    // ---------------------------------------------------------------- Unterschriften

    private fun sigFile(ctx: Context) = File(ctx.filesDir, "signatures.json")

    fun signatures(ctx: Context): List<SignatureSpec> = try {
        val f = sigFile(ctx)
        if (!f.exists()) emptyList() else JSONArray(f.readText()).let { a -> (0 until a.length()).mapNotNull { SignatureSpec.from(a.getJSONObject(it)) } }
    } catch (_: Exception) { emptyList() }

    fun saveSignatures(ctx: Context, l: List<SignatureSpec>) = sigFile(ctx).writeText(JSONArray().apply { l.forEach { put(it.json()) } }.toString())

    fun addSignature(ctx: Context, s: SignatureSpec) = saveSignatures(ctx, listOf(s) + signatures(ctx).filter { it.id != s.id })
    fun deleteSignature(ctx: Context, id: String) = saveSignatures(ctx, signatures(ctx).filter { it.id != id })

    // ---------------------------------------------------------------- Bilder

    fun imageDir(ctx: Context) = File(ctx.filesDir, "images").apply { mkdirs() }

    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Bild aus der Auswahl übernehmen (max. 2400 px Kantenlänge). Rückgabe: Dateiname. */
    fun importImage(ctx: Context, uri: Uri): String? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        if (opts.outWidth <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > 2400 || opts.outHeight / sample > 2400) sample *= 2
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        return storeImage(ctx, bmp)
    }

    fun storeImage(ctx: Context, bmp: Bitmap): String {
        val alpha = bmp.hasAlpha()
        val name = UUID.randomUUID().toString() + if (alpha) ".png" else ".jpg"
        File(imageDir(ctx), name).outputStream().use { bmp.compress(if (alpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, it) }
        cache.put(name, bmp)
        return name
    }

    fun imageFile(ctx: Context, name: String) = File(imageDir(ctx), name)

    fun image(ctx: Context, name: String): Bitmap? = cache.get(name) ?: imageFile(ctx, name).takeIf { it.exists() }?.let { f ->
        BitmapFactory.decodeFile(f.path)?.also { cache.put(name, it) }
    }

    /** Seitenverhältnis (Breite/Höhe) eines gespeicherten Bildes. */
    fun imageAspect(ctx: Context, name: String): Float {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imageFile(ctx, name).path, o)
        return if (o.outHeight > 0) o.outWidth.toFloat() / o.outHeight else 1f
    }
}
