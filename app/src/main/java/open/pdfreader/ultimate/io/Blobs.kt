package open.pdfreader.ultimate.io

import android.content.Context
import java.io.File
import java.util.UUID

/**
 * V38: Dateien neuer Anhänge und Audioaufnahmen im App-Speicher, bis sie beim Speichern in die PDF eingebettet sind.
 * Danach liegen sie in der PDF; die Kopie bleibt einige Tage für „Rückgängig“ und wird dann aufgeräumt.
 */
object Blobs {
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "blobs").apply { mkdirs() }

    fun file(ctx: Context, name: String): File? = name.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+")) }?.let { File(dir(ctx), it) }

    /** Neue Datei anlegen; [write] füllt sie. Gibt den Blob-Namen zurück. */
    fun create(ctx: Context, ext: String, write: (File) -> Unit): String {
        cleanup(ctx)
        val name = "${UUID.randomUUID()}.${ext.filter { it.isLetterOrDigit() }.take(8).ifEmpty { "bin" }}"
        val f = File(dir(ctx), name)
        try { write(f) } catch (e: Exception) { f.delete(); throw e }
        return name
    }

    /** Kopien älter als 30 Tage löschen. */
    private fun cleanup(ctx: Context) {
        val old = System.currentTimeMillis() - 30L * 86_400_000L
        dir(ctx).listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
    }
}
