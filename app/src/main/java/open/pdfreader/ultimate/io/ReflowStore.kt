package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import open.pdfreader.ultimate.core.ReflowDoc
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * V33 (Punkt 4): Ablage der Lesemodus-Fassungen (Text, Zeichenpositionen, Absätze – je Datei, erkannt am Seiteninhalt).
 * Standard ist der interne App-Speicher; in den Einstellungen lässt sich ein eigener Ordner wählen. Gelesen wird zuerst
 * aus dem gewählten Ordner, dann aus dem App-Speicher (Daten aus der Zeit vor dem Ordnerwechsel bleiben nutzbar).
 *
 * Je Datei: `<Schlüssel>.bin` (gzip) und bei unvollständiger Fassung `<Schlüssel>.note` mit dem Hinweistext.
 */
class ReflowStore(context: Context) {
    private val ctx = context.applicationContext
    private val prefs = Prefs(ctx)

    data class Entry(val doc: ReflowDoc, val note: String?, val where: String)

    val internalDir: File get() = File(ctx.filesDir, "reflow").apply { mkdirs() }

    /** Gewählter Ordner (nur, wenn noch beschreibbar). */
    fun folder(): DocumentFile? = prefs.reflowFolder?.let { u ->
        try { DocumentFile.fromTreeUri(ctx, Uri.parse(u))?.takeIf { it.isDirectory && it.canWrite() } } catch (_: Exception) { null }
    }

    /** Anzeigename des Ordners für die Einstellungen. */
    fun folderLabel(): String {
        val u = prefs.reflowFolder ?: return tr("App-Speicher (Standard)")
        val f = folder() ?: return tr("Ordner nicht erreichbar – es wird der App-Speicher verwendet")
        return tr("Ordner: {1}", f.name ?: u)
    }

    fun load(key: String): Entry? {
        folder()?.let { dir ->
            val bin = try { dir.findFile("$key.bin") } catch (_: Exception) { null }
            if (bin != null) {
                val doc = read { ctx.contentResolver.openInputStream(bin.uri) }
                if (doc != null) {
                    val note = try { dir.findFile("$key.note")?.let { n -> ctx.contentResolver.openInputStream(n.uri)?.use { String(it.readBytes()) } } } catch (_: Exception) { null }
                    return Entry(doc, note?.takeIf { it.isNotBlank() }, tr("Ordner"))
                }
            }
        }
        val f = File(internalDir, "$key.bin")
        if (!f.exists()) return null
        val doc = read { f.inputStream() } ?: return null
        f.setLastModified(System.currentTimeMillis())
        val note = File(internalDir, "$key.note").takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
        return Entry(doc, note, tr("App-Speicher"))
    }

    private fun read(open: () -> InputStream?): ReflowDoc? = try {
        open()?.use { DataInputStream(GZIPInputStream(it.buffered())).use { d -> ReflowDoc.read(d) } }
    } catch (e: Exception) { DebugLog.w("Lesemodus-Daten unlesbar: $e"); null }

    /** Speichern – in den gewählten Ordner, sonst (oder wenn das fehlschlägt) in den App-Speicher. */
    fun save(key: String, r: ReflowDoc, note: String?) {
        val dir = folder()
        if (dir != null) {
            try {
                writeDoc(dir, "$key.bin") { out -> DataOutputStream(GZIPOutputStream(out.buffered())).use { r.write(it) } }
                if (note != null) writeDoc(dir, "$key.note") { it.write(note.toByteArray()) } else dir.findFile("$key.note")?.delete()
                // ältere Kopie im App-Speicher ist überflüssig
                File(internalDir, "$key.bin").delete(); File(internalDir, "$key.note").delete()
                prune(dir)
                return
            } catch (e: Exception) { DebugLog.w("Lesemodus-Daten im Ordner nicht schreibbar ($e) – App-Speicher") }
        }
        try {
            val f = File(internalDir, "$key.bin")
            DataOutputStream(GZIPOutputStream(f.outputStream().buffered())).use { r.write(it) }
            val n = File(internalDir, "$key.note")
            if (note != null) n.writeText(note) else n.delete()
            pruneInternal()
        } catch (e: Exception) { DebugLog.w("Zwischenspeicher nicht schreibbar: $e") }
    }

    private fun writeDoc(dir: DocumentFile, name: String, body: (OutputStream) -> Unit) {
        val f = dir.findFile(name) ?: dir.createFile("application/octet-stream", name) ?: throw java.io.IOException(tr("Datei nicht anlegbar"))
        if (f.name != name) f.renameTo(name)
        (ctx.contentResolver.openOutputStream(f.uri, "wt") ?: throw java.io.IOException(tr("nicht beschreibbar"))).use(body)
    }

    fun delete(key: String) {
        File(internalDir, "$key.bin").delete(); File(internalDir, "$key.note").delete()
        folder()?.let { d -> try { d.findFile("$key.bin")?.delete(); d.findFile("$key.note")?.delete() } catch (_: Exception) {} }
    }

    /** Alles löschen (App-Speicher und gewählter Ordner); Rückgabe: Anzahl gelöschter Fassungen. */
    fun clear(): Int {
        var n = internalDir.listFiles()?.count { it.name.endsWith(".bin") } ?: 0
        internalDir.deleteRecursively()
        folder()?.let { d ->
            for (f in d.listFiles()) if (f.name?.endsWith(".bin") == true || f.name?.endsWith(".note") == true) {
                if (f.name!!.endsWith(".bin")) n++
                f.delete()
            }
        }
        return n
    }

    /** Vorhandene Fassungen aus dem App-Speicher in den gewählten Ordner verschieben. */
    fun moveInternalToFolder(): Int {
        val dir = folder() ?: return 0
        var n = 0
        for (f in internalDir.listFiles().orEmpty().filter { it.name.endsWith(".bin") }) {
            val key = f.name.removeSuffix(".bin")
            try {
                if (dir.findFile(f.name) == null) writeDoc(dir, f.name) { out -> f.inputStream().use { it.copyTo(out) } }
                File(internalDir, "$key.note").takeIf { it.exists() }?.let { nf -> writeDoc(dir, nf.name) { out -> out.write(nf.readBytes()) } }
                f.delete(); File(internalDir, "$key.note").delete()
                n++
            } catch (e: Exception) { DebugLog.w("Verschieben ${f.name}: $e"); break }
        }
        return n
    }

    private fun pruneInternal() {
        internalDir.listFiles()?.filter { it.name.endsWith(".bin") }?.sortedByDescending { it.lastModified() }?.drop(KEEP_INTERNAL)?.forEach {
            it.delete(); File(internalDir, it.name.removeSuffix(".bin") + ".note").delete()
        }
    }

    private fun prune(dir: DocumentFile) {
        val bins = dir.listFiles().filter { it.name?.endsWith(".bin") == true }
        if (bins.size <= KEEP_FOLDER) return
        for (f in bins.sortedByDescending { it.lastModified() }.drop(KEEP_FOLDER)) {
            val key = f.name!!.removeSuffix(".bin")
            f.delete(); dir.findFile("$key.note")?.delete()
        }
    }

    companion object {
        /** bis V32: 40 Dateien */
        const val KEEP_INTERNAL = 60
        const val KEEP_FOLDER = 300
    }
}
