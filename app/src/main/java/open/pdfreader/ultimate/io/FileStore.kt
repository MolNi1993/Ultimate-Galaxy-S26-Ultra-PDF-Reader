package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Lokaler Dateibrowser: Ordner, Suche, Dateioperationen, Favoritenlisten, verarbeitete Dateien. */
object FileStore {

    enum class Filter(val label: String, val ext: Set<String>?) {
        PDF("PDF", setOf("pdf", "djvu", "djv")),   // V32: DjVu-Dateien öffnet der Leser ebenfalls
        DOCS(tr("Dokumente"), setOf("pdf", "djvu", "djv", "doc", "docx", "odt", "rtf", "txt", "md", "xls", "xlsx", "ods", "ppt", "pptx", "odp", "epub")),
        IMAGES(tr("Bilder"), setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")),
        ALL(tr("Alle Dateien"), null);
        fun accepts(f: File) = f.isDirectory || ext == null || f.extension.lowercase(Locale.ROOT) in ext
    }

    enum class Sort(val label: String) { NAME_ASC(tr("Name A–Z")), NAME_DESC(tr("Name Z–A")), DATE_DESC(tr("Neueste zuerst")), DATE_ASC(tr("Älteste zuerst")), SIZE_DESC(tr("Größte zuerst")) }

    /** Wurzel (in Tests ersetzbar). */
    var rootOverride: File? = null
    fun root(): File = rootOverride ?: Environment.getExternalStorageDirectory()

    fun canBrowse() = rootOverride != null || DocSource.hasAllFiles()

    private val skip = setOf("Android")

    fun list(dir: File, filter: Filter, sort: Sort, hidden: Boolean = false): List<File> {
        val all = (dir.listFiles() ?: emptyArray()).filter { (hidden || !it.name.startsWith(".")) && filter.accepts(it) }
        val dirs = all.filter { it.isDirectory }; val files = all.filter { !it.isDirectory }
        return sortFiles(dirs, sort) + sortFiles(files, sort)
    }

    fun sortFiles(l: List<File>, sort: Sort): List<File> = when (sort) {
        Sort.NAME_ASC -> l.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        Sort.NAME_DESC -> l.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.name })
        Sort.DATE_DESC -> l.sortedByDescending { it.lastModified() }
        Sort.DATE_ASC -> l.sortedBy { it.lastModified() }
        Sort.SIZE_DESC -> l.sortedByDescending { if (it.isDirectory) -1L else it.length() }
    }

    /** Rekursive Suche nach Dateinamen (ohne Android/data, versteckte Ordner). */
    fun search(dir: File, query: String, filter: Filter, limit: Int = 500, cancelled: () -> Boolean = { false }): List<File> {
        val q = query.trim().lowercase(Locale.ROOT)
        val out = ArrayList<File>()
        fun walk(d: File, depth: Int) {
            if (depth > 12 || out.size >= limit || cancelled()) return
            val kids = d.listFiles() ?: return
            for (f in kids) {
                if (f.name.startsWith(".") || (depth == 0 && f.name in skip)) continue
                if (f.isDirectory) walk(f, depth + 1)
                else if (filter.accepts(f) && (q.isEmpty() || f.name.lowercase(Locale.ROOT).contains(q))) { out.add(f); if (out.size >= limit) return }
            }
        }
        walk(dir, 0)
        return out
    }

    // ---------------------------------------------------------------- Dateioperationen

    fun safeName(n: String) = n.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()

    fun newFolder(dir: File, name: String): File? = File(dir, safeName(name)).takeIf { !it.exists() && it.mkdirs() }

    fun rename(f: File, name: String): File? {
        var n = safeName(name)
        if (!f.isDirectory && f.extension.isNotEmpty() && !n.contains('.')) n += "." + f.extension
        val t = File(f.parentFile, n)
        return if (!t.exists() && f.renameTo(t)) t else null
    }

    fun uniqueTarget(dir: File, name: String): File {
        var t = File(dir, name)
        if (!t.exists()) return t
        val base = name.substringBeforeLast('.'); val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var k = 1
        while (t.exists()) { t = File(dir, if (k == 1) tr("{1} (Kopie){2}", base, ext) else tr("{1} (Kopie {2}){3}", base, k, ext)); k++ }
        return t
    }

    fun duplicate(f: File): File? {
        val t = uniqueTarget(f.parentFile ?: return null, f.name)
        return if (copyForTransfer(f, t)) t else null
    }

    fun move(f: File, dir: File): File? {
        val insideSource = runCatching { dir.canonicalFile.toPath().startsWith(f.canonicalFile.toPath()) }.getOrDefault(true)
        if (!dir.isDirectory || insideSource) return null
        val t = uniqueTarget(dir, f.name)
        if (f.renameTo(t)) return t
        if (!copyForTransfer(f, t)) return null
        if (delete(f)) return t
        // A recursive deletion may already have removed some of the source. Keep the complete copy.
        if (!f.isDirectory) t.delete()
        return null
    }

    private fun copyForTransfer(source: File, target: File): Boolean = try {
        val parent = requireNotNull(target.absoluteFile.parentFile)
        val staging = java.nio.file.Files.createTempDirectory(parent.toPath(), ".pdf-reader-").toFile()
        try {
            val copy = File(staging, target.name)
            if (source.isDirectory) check(source.copyRecursively(copy)) else source.copyTo(copy)
            java.nio.file.Files.move(copy.toPath(), target.toPath())
            true
        } finally {
            staging.deleteRecursively()
        }
    } catch (_: Exception) { false }

    fun delete(f: File): Boolean = if (f.isDirectory) f.deleteRecursively() else f.delete()

    fun sizeText(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.GERMANY, "%.0f KB", n / 1024.0)
        else -> String.format(Locale.GERMANY, "%.1f MB", n / 1048576.0)
    }

    // ---------------------------------------------------------------- Favoritenlisten

    const val DEFAULT_LIST = "Favoriten"
    private fun sp(ctx: Context) = ctx.getSharedPreferences("files", Context.MODE_PRIVATE)

    /** Liste → Einträge (DocSource-JSON). */
    fun favoriteLists(ctx: Context): LinkedHashMap<String, MutableList<DocSource>> {
        val out = LinkedHashMap<String, MutableList<DocSource>>()
        try {
            val o = JSONObject(sp(ctx).getString("fav_lists", "{}") ?: "{}")
            for (k in o.keys()) { val a = o.getJSONArray(k); out[k] = MutableList(a.length()) { DocSource.fromJson(a.getJSONObject(it)) } }
        } catch (_: Exception) {}
        if (DEFAULT_LIST !in out) { val m = LinkedHashMap<String, MutableList<DocSource>>(); m[DEFAULT_LIST] = ArrayList(); m.putAll(out); return m }
        return out
    }

    fun saveFavoriteLists(ctx: Context, m: Map<String, List<DocSource>>) {
        val o = JSONObject()
        for ((k, l) in m) o.put(k, JSONArray().apply { l.forEach { put(it.toJson()) } })
        sp(ctx).edit().putString("fav_lists", o.toString()).apply()
    }

    private fun same(a: DocSource, b: DocSource) = a.uri == b.uri || (a.path != null && a.path == b.path)

    fun isFavorite(ctx: Context, s: DocSource) = favoriteLists(ctx).values.any { l -> l.any { same(it, s) } }
    fun listsOf(ctx: Context, s: DocSource) = favoriteLists(ctx).filterValues { l -> l.any { same(it, s) } }.keys

    fun setInList(ctx: Context, list: String, s: DocSource, on: Boolean) {
        val m = favoriteLists(ctx)
        val l = m.getOrPut(list) { ArrayList() }
        l.removeAll { same(it, s) }
        if (on) l.add(0, s)
        saveFavoriteLists(ctx, m)
    }

    fun renameList(ctx: Context, old: String, new: String) {
        val m = favoriteLists(ctx)
        val out = LinkedHashMap<String, MutableList<DocSource>>()
        for ((k, v) in m) out[if (k == old) new else k] = v
        saveFavoriteLists(ctx, out)
    }

    fun deleteList(ctx: Context, name: String) { val m = favoriteLists(ctx); m.remove(name); saveFavoriteLists(ctx, m) }

    /** Nach Umbenennen/Verschieben Verweise mitziehen. */
    fun relink(ctx: Context, from: File, to: File) {
        val m = favoriteLists(ctx)
        var changed = false
        for (l in m.values) for (i in l.indices) if (l[i].path == from.path) { l[i] = DocSource(android.net.Uri.fromFile(to), to.path, to.name); changed = true }
        if (changed) saveFavoriteLists(ctx, m)
    }

    // ---------------------------------------------------------------- Verarbeitete Dateien

    data class Processed(val source: DocSource, val label: String, val time: Long)

    fun processed(ctx: Context): List<Processed> = try {
        val a = JSONArray(sp(ctx).getString("processed", "[]"))
        List(a.length()) { i -> val o = a.getJSONObject(i); Processed(DocSource.fromJson(o.getJSONObject("source")), o.optString("label"), o.optLong("time")) }
    } catch (_: Exception) { emptyList() }

    fun addProcessed(ctx: Context, s: DocSource, label: String) {
        val l = listOf(Processed(s, label, System.currentTimeMillis())) + processed(ctx).filter { !same(it.source, s) }
        sp(ctx).edit().putString("processed", JSONArray().apply {
            l.take(100).forEach { put(JSONObject().put("source", it.source.toJson()).put("label", it.label).put("time", it.time)) }
        }.toString()).apply()
    }

    /** V49 (Punkt 2): „Verarbeitet“ leeren (die Dateien selbst bleiben). */
    fun clearProcessed(ctx: Context) { sp(ctx).edit().putString("processed", "[]").apply() }

    /** V49 (Punkt 2): mehrere Einträge auf einmal aus „Verarbeitet“ entfernen. */
    fun removeProcessed(ctx: Context, l: Collection<DocSource>) {
        sp(ctx).edit().putString("processed", JSONArray().apply {
            processed(ctx).filter { p -> l.none { same(it, p.source) } }.forEach { put(JSONObject().put("source", it.source.toJson()).put("label", it.label).put("time", it.time)) }
        }.toString()).apply()
    }

    /**
     * V49 (Punkt 18): Gibt es die Datei noch? true/false; null = nicht sicher feststellbar (dann bleibt der Eintrag).
     * [quick] = nur Prüfungen ohne Anbieter-Abfrage (Pfad, file://).
     */
    fun exists(ctx: Context, s: DocSource, quick: Boolean = false): Boolean? {
        if (s.uri.scheme == "file") return s.uri.path?.let { File(it).exists() }
        s.path?.takeIf { DocSource.hasAllFiles() }?.let { p -> val f = File(p); if (f.exists()) return true; if (s.uri.scheme != "content") return false }
        if (quick || s.uri.scheme != "content") return null
        return try {
            ctx.contentResolver.query(s.uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> c.moveToFirst() } ?: false
        } catch (_: java.io.FileNotFoundException) { false }
        catch (_: IllegalArgumentException) { false }
        catch (_: SecurityException) { null }
        catch (_: Exception) { null }
    }

    fun removeProcessed(ctx: Context, s: DocSource) {
        sp(ctx).edit().putString("processed", JSONArray().apply {
            processed(ctx).filter { !same(it.source, s) }.forEach { put(JSONObject().put("source", it.source.toJson()).put("label", it.label).put("time", it.time)) }
        }.toString()).apply()
    }

    // ---------------------------------------------------------------- Ansicht

    var Context.browserGrid: Boolean
        get() = sp(this).getBoolean("grid", false)
        set(v) = sp(this).edit().putBoolean("grid", v).apply()
    var Context.thumbSize: Int
        get() = sp(this).getInt("thumb", 1)          // 0 klein, 1 mittel, 2 groß
        set(v) = sp(this).edit().putInt("thumb", v).apply()
    var Context.browserSort: Sort
        get() = try { Sort.valueOf(sp(this).getString("sort", Sort.NAME_ASC.name)!!) } catch (_: Exception) { Sort.NAME_ASC }
        set(v) = sp(this).edit().putString("sort", v.name).apply()
    var Context.browserFilter: Filter
        get() = try { Filter.valueOf(sp(this).getString("filter", Filter.PDF.name)!!) } catch (_: Exception) { Filter.PDF }
        set(v) = sp(this).edit().putString("filter", v.name).apply()
}
