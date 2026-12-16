package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.io.Blobs
import open.pdfreader.ultimate.io.DebugLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * V49 (Punkt 16): „Video aufnehmen“ – nach dem Vorbild von „Audio aufnehmen“: Stelle antippen, die Kamera-App nimmt das
 * Video auf, es wird als Anhang (Filmsymbol) an der Stelle eingebettet.
 * V49 (Punkt 18): „Audio“ und „Video“ (Leiste „Einfügen“) – nach dem Vorbild von „Bild“: Stelle antippen und eine Datei
 * vom Gerät wählen; sie wird als Anhang (Lautsprecher bzw. Filmsymbol) eingebettet.
 */
internal class MediaInsert(private val a: ReaderActivity) {
    private var pending: Triple<Tool, Int, FloatArray>? = null
    private var captureFile: File? = null

    companion object {
        /** Für Tests: Datei statt Kamera bzw. Dateiauswahl. */
        var testPick: ((Tool) -> Uri?)? = null
    }

    fun place(tool: Tool, page: Int, at: FloatArray) {
        pending = Triple(tool, page, at)
        testPick?.let { f -> f(tool)?.let { insert(it, tool, page, at) }; return }
        when (tool) {
            Tool.VIDEO_REC -> {
                val dir = File(a.cacheDir, "video_aufnahme").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                val f = File(dir, "video_${System.currentTimeMillis()}.mp4")
                captureFile = f
                val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
                try { a.captureVideo.launch(uri) }
                catch (e: Exception) { DebugLog.w("Video aufnehmen: $e"); Toast.makeText(a, tr("Keine Kamera-App für Videos gefunden."), Toast.LENGTH_LONG).show() }
            }
            else -> {
                a.filePicked = { uri -> insert(uri, tool, page, at) }
                a.pickFile.launch(arrayOf(if (tool == Tool.AUDIO_FILE) "audio/*" else "video/*"))
            }
        }
    }

    /** Ergebnis der Kamera-App. */
    fun onVideo(ok: Boolean) {
        val (tool, page, at) = pending ?: return
        val f = captureFile
        if (!ok || f == null || !f.exists() || f.length() == 0L) { f?.delete(); DebugLog.i("Video aufnehmen: abgebrochen"); return }
        insert(Uri.fromFile(f), tool, page, at)
    }

    private fun insert(uri: Uri, tool: Tool, page: Int, at: FloatArray) {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                try {
                    var name = when (tool) {
                        Tool.VIDEO_REC -> tr("Video") + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date()) + ".mp4"
                        Tool.AUDIO_FILE -> tr("Audio")
                        else -> tr("Video")
                    }
                    if (uri.scheme != "file") a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
                    val mime = (if (uri.scheme == "file") null else a.contentResolver.getType(uri))
                        ?: if (tool == Tool.AUDIO_FILE) "audio/" + name.substringAfterLast('.', "mpeg").lowercase(Locale.ROOT) else "video/mp4"
                    val ext = name.substringAfterLast('.', if (tool == Tool.AUDIO_FILE) "m4a" else "mp4")
                    val blob = Blobs.create(a, ext) { f -> (if (uri.scheme == "file") File(uri.path!!).inputStream() else a.contentResolver.openInputStream(uri)!!).use { i -> f.outputStream().use { i.copyTo(it) } } }
                    if (uri.scheme == "file") File(uri.path!!).delete()
                    Triple(blob, name, mime)
                } catch (e: Exception) { DebugLog.e(tool.label, e); null }
            }
            if (info == null || a.session !== s) { Toast.makeText(a, tr("Datei konnte nicht gelesen werden."), Toast.LENGTH_LONG).show(); return@launch }
            val (blob, name, mime) = info
            a.v38.addMedia(s, Tool.ATTACH, page, at, ShapeData.with("", "lmk" to "attach", "blob" to blob, "file" to name, "mime" to mime), name)
            DebugLog.i("${tool.label}: $name ($mime) S.${page + 1}")
        }
    }
}
