package open.pdfreader.ultimate.io

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Zuletzt geöffnete PDFs (Startseite). */
object Recents {
    data class Entry(val source: DocSource, val opened: Long, val marks: Int)

    private fun sp(ctx: Context) = ctx.getSharedPreferences("recents", Context.MODE_PRIVATE)

    fun list(ctx: Context): List<Entry> = try {
        val arr = JSONArray(sp(ctx).getString("list", "[]"))
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Entry(DocSource.fromJson(o.getJSONObject("source")), o.optLong("opened"), o.optInt("marks"))
        }
    } catch (_: Exception) { emptyList() }

    fun touch(ctx: Context, src: DocSource, marks: Int) {
        val rest = list(ctx).filterNot { it.source.isSameDocument(src) }
        write(ctx, (listOf(Entry(src, System.currentTimeMillis(), marks)) + rest).take(25))
    }

    fun remove(ctx: Context, src: DocSource) {
        write(ctx, list(ctx).filterNot { it.source.isSameDocument(src) })
    }

    fun clear(ctx: Context) {
        sp(ctx).edit().remove("list").apply()
    }

    /** Metadaten aktualisieren, wenn der Verlauf den Eintrag noch enthält. */
    fun update(ctx: Context, src: DocSource, marks: Int, previousUri: android.net.Uri = src.uri) {
        val entries = list(ctx)
        if (entries.none { it.source.uri == previousUri || it.source.isSameDocument(src) }) return
        write(ctx, entries.map { entry ->
            if (entry.source.uri == previousUri || entry.source.isSameDocument(src)) entry.copy(source = src, marks = marks)
            else entry
        })
    }

    private fun write(ctx: Context, entries: List<Entry>) {
        val arr = JSONArray()
        entries.forEach { arr.put(JSONObject().put("source", it.source.toJson()).put("opened", it.opened).put("marks", it.marks)) }
        sp(ctx).edit().putString("list", arr.toString()).apply()
    }
}
