package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.Prefs
import java.io.File

/**
 * V20 (4b): Standardspeicherort für alle neuen Dateien außer dem Export der Markierungen
 * (der behält seinen eigenen Speicherort, Einstellungen › Anmerkungen).
 * „Jedes Mal fragen“ | „Fester Ordner“ | „Neben der Original-PDF“.
 */
object SaveTarget {

    /** Datei direkt am Standardort anlegen; null = Ort abfragen. [besidePath] = Pfad der Original-PDF (falls bekannt). */
    fun direct(ctx: Context, name: String, besidePath: String?): Uri? {
        val p = Prefs(ctx)
        val base = name.removeSuffix(".pdf")
        val uri = try {
            when (p.saveTarget) {
                "folder" -> folder(ctx)?.createFile("application/pdf", base)?.uri
                "beside" -> besideDir(besidePath)?.let { Uri.fromFile(unique(it, base)) }
                else -> return null
            }
        } catch (e: Exception) { DebugLog.w("Standardspeicherort: $e"); null }
        if (uri == null) Toast.makeText(ctx, if (p.saveTarget == "folder") tr("Standardordner nicht verfügbar – bitte Ort wählen.") else tr("Neben der Original-PDF nicht möglich – bitte Ort wählen."), Toast.LENGTH_LONG).show()
        else DebugLog.i("Standardspeicherort: $uri")
        return uri
    }

    /** Ordner für mehrere Dateien (PDF aufteilen); null = Ordner abfragen. */
    fun directDir(ctx: Context, besidePath: String?): DocumentFile? = try {
        when (Prefs(ctx).saveTarget) {
            "folder" -> folder(ctx)
            "beside" -> besideDir(besidePath)?.let { DocumentFile.fromFile(it) }
            else -> null
        }
    } catch (_: Exception) { null }

    fun describe(ctx: Context): String = when (Prefs(ctx).saveTarget) {
        "folder" -> Prefs(ctx).saveFolder?.let { DocumentFile.fromTreeUri(ctx, Uri.parse(it))?.name }?.let { tr("Ordner „{1}“", it) } ?: tr("fester Ordner (noch nicht gewählt)")
        "beside" -> tr("neben der Original-PDF")
        else -> tr("wird abgefragt")
    }

    private fun folder(ctx: Context): DocumentFile? =
        Prefs(ctx).saveFolder?.let { DocumentFile.fromTreeUri(ctx, Uri.parse(it)) }?.takeIf { it.canWrite() }

    private fun besideDir(path: String?): File? =
        path?.takeIf { DocSource.hasAllFiles() }?.let { File(it).parentFile }?.takeIf { it.canWrite() }

    private fun unique(dir: File, base: String): File {
        var f = File(dir, "$base.pdf"); var k = 2
        while (f.exists()) { f = File(dir, "$base ($k).pdf"); k++ }
        return f
    }
}
