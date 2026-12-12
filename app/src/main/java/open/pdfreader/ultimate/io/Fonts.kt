package open.pdfreader.ultimate.io

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** Schriften für Textfelder: eingebaut (Sans, Serif, Mono) und eigene (TTF/OTF, in den App-Dateien). */
object Fonts {
    val BUILTIN = linkedMapOf("Sans" to "LiberationSans-Regular.ttf", "Serif" to "LiberationSerif-Regular.ttf", "Mono" to "LiberationMono-Regular.ttf",
        "Sans fett" to "LiberationSans-Bold.ttf", "Sans kursiv" to "LiberationSans-Italic.ttf", "Serif kursiv" to "LiberationSerif-Italic.ttf")
    private val typefaces = HashMap<String, Typeface>()

    fun dir(ctx: Context) = File(ctx.filesDir, "fonts").apply { mkdirs() }

    fun names(ctx: Context): List<String> = BUILTIN.keys.toList() + (dir(ctx).listFiles()?.map { it.name }?.sorted() ?: emptyList())

    fun open(ctx: Context, name: String): InputStream? {
        BUILTIN[name]?.let { return ctx.assets.open("fonts/$it") }
        val f = File(dir(ctx), name)
        return if (f.exists()) f.inputStream() else ctx.assets.open("fonts/" + BUILTIN["Sans"])
    }

    fun typeface(ctx: Context, name: String): Typeface = typefaces.getOrPut(name) {
        try {
            BUILTIN[name]?.let { Typeface.createFromAsset(ctx.assets, "fonts/$it") }
                ?: File(dir(ctx), name).takeIf { it.exists() }?.let { Typeface.createFromFile(it) }
                ?: Typeface.SANS_SERIF
        } catch (_: Exception) { Typeface.SANS_SERIF }
    }

    /** Eigene Schrift aus der Dateiauswahl übernehmen. Rückgabe: Name oder null. */
    fun import(ctx: Context, uri: Uri, displayName: String): String? {
        val name = displayName.replace(Regex("[^A-Za-z0-9._ -]"), "_").let { if (it.lowercase().endsWith(".ttf") || it.lowercase().endsWith(".otf")) it else "$it.ttf" }
        val f = File(dir(ctx), name)
        ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { i.copyTo(it) } } ?: return null
        return try { Typeface.createFromFile(f); typefaces.remove(name); name } catch (_: Exception) { f.delete(); null }
    }
}

object ShapeJson {
    fun to(s: Shape): JSONObject = JSONObject()
        .put("id", s.id).put("kind", s.kind.name).put("page", s.page)
        .put("pts", JSONArray().apply { s.pts.forEach { a -> put(JSONArray().apply { a.forEach { put(it.toDouble()) } }) } })
        .put("color", s.color).put("fill", s.fill ?: JSONObject.NULL).put("opacity", s.opacity.toDouble()).put("width", s.width.toDouble())
        .put("text", s.text).put("font", s.font).put("fontSize", s.fontSize.toDouble()).put("textColor", s.textColor)
        .put("author", s.author).put("created", s.created).put("modified", s.modified).put("highlighter", s.highlighter)
        .put("irt", s.irt ?: JSONObject.NULL).put("data", s.data)

    fun from(o: JSONObject): Shape? = try {
        val pa = o.getJSONArray("pts")
        Shape(
            o.getString("id"), ShapeKind.valueOf(o.getString("kind")), o.getInt("page"),
            List(pa.length()) { i -> val a = pa.getJSONArray(i); FloatArray(a.length()) { a.getDouble(it).toFloat() } },
            o.getInt("color"), if (o.isNull("fill")) null else o.getInt("fill"), o.optDouble("opacity", 1.0).toFloat(), o.optDouble("width", 1.5).toFloat(),
            o.optString("text"), o.optString("font", "Sans"), o.optDouble("fontSize", 12.0).toFloat(), o.optInt("textColor", 0xFF000000.toInt()),
            o.optString("author"), o.optLong("created"), o.optLong("modified"), o.optBoolean("highlighter"),
            if (o.isNull("irt")) null else o.optString("irt"), o.optString("data"),
        )
    } catch (_: Exception) { null }
}
