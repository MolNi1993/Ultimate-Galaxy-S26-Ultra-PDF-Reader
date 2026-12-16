package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import androidx.preference.PreferenceManager
import open.pdfreader.ultimate.BuildConfig
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.Prefs
import java.io.File

/**
 * V49 (Punkt 13): eigene Speicherorte für Dateien, die Werkzeuge erzeugen (Konvertieren, Ausschnitt, Bildschirmaufnahme).
 * Je Werkzeug: „Wie neue Dateien“ (Standardspeicherort unter Allgemein), „Jedes Mal fragen“, „Neben der Original-PDF“,
 * „Fester Ordner“ oder – bei Bildern und Videos – „Galerie“ (Bilder bzw. Filme/<App-Ordner>).
 */
object StorePlaces {
    const val DEFAULT = "default"; const val ASK = "ask"; const val BESIDE = "beside"; const val FOLDER = "folder"; const val MEDIA = "media"

    /** Werkzeuge mit eigenem Speicherort, in der Reihenfolge der Einstellungen. */
    val TOOLS = listOf(Tool.TO_WORD, Tool.TO_PPT, Tool.TO_EXCEL, Tool.TO_JPG, Tool.TO_PNG, Tool.TO_PDFA, Tool.TO_HTML,
        Tool.SNAPSHOT, Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF, Tool.SCREEN_REC)

    fun key(t: Tool) = "store_${t.name}"
    fun folderKey(t: Tool) = "store_folder_${t.name}"

    /** Bilder und Videos können in die Galerie. */
    fun mediaOk(t: Tool) = t == Tool.TO_JPG || t == Tool.TO_PNG || t == Tool.SNAPSHOT || t == Tool.SNAPSHOT_PNG || t == Tool.SCREEN_REC

    /** Bisheriges Verhalten als Standard: Ausschnitte und Aufnahmen in die Galerie, alles andere wie neue Dateien. */
    fun defaultValue(t: Tool) = if (t == Tool.SNAPSHOT || t == Tool.SNAPSHOT_PNG || t == Tool.SCREEN_REC) MEDIA else DEFAULT

    fun values(t: Tool) = listOf(DEFAULT, ASK, BESIDE, FOLDER) + if (mediaOk(t)) listOf(MEDIA) else emptyList()

    fun label(v: String, t: Tool? = null): String = when (v) {
        DEFAULT -> tr("Wie neue Dateien (Allgemein)")
        ASK -> tr("Jedes Mal fragen")
        BESIDE -> tr("Neben der Original-PDF")
        FOLDER -> tr("Fester Ordner")
        else -> if (t == Tool.SCREEN_REC) tr("Galerie (Filme/{1})", BuildConfig.FOLDER_NAME) else tr("Galerie (Bilder/{1})", BuildConfig.FOLDER_NAME)
    }

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun value(ctx: Context, t: Tool): String = sp(ctx).getString(key(t), null)?.takeIf { it in values(t) } ?: defaultValue(t)
    fun set(ctx: Context, t: Tool, v: String) = sp(ctx).edit().putString(key(t), v).apply()

    fun folderUri(ctx: Context, t: Tool): String? = sp(ctx).getString(folderKey(t), null)
    fun setFolder(ctx: Context, t: Tool, uri: String?) = sp(ctx).edit().putString(folderKey(t), uri).apply()

    /** Wirksame Art: „Wie neue Dateien“ aufgelöst nach dem Standardspeicherort (ask, folder, beside). */
    fun mode(ctx: Context, t: Tool): String = value(ctx, t).let { if (it == DEFAULT) Prefs(ctx).saveTarget.takeIf { s -> s in setOf(ASK, FOLDER, BESIDE) } ?: ASK else it }

    /** Zielordner (fester Ordner des Werkzeugs bzw. Standardordner). */
    fun folder(ctx: Context, t: Tool): DocumentFile? {
        val raw = if (value(ctx, t) == DEFAULT) Prefs(ctx).saveFolder else folderUri(ctx, t)
        return try { raw?.let { DocumentFile.fromTreeUri(ctx, Uri.parse(it)) }?.takeIf { it.canWrite() } } catch (_: Exception) { null }
    }

    fun besideDir(path: String?): File? = path?.takeIf { DocSource.hasAllFiles() }?.let { File(it).parentFile }?.takeIf { it.canWrite() }

    /** Zusammenfassung für die Einstellungen. */
    fun summary(ctx: Context, t: Tool): String {
        val v = value(ctx, t)
        if (v != FOLDER) return label(v, t)
        val n = folderUri(ctx, t)?.let { try { DocumentFile.fromTreeUri(ctx, Uri.parse(it))?.name } catch (_: Exception) { null } }
        return if (n != null) tr("Fester Ordner: {1}", n) else tr("Fester Ordner (noch nicht gewählt)")
    }

    /** Für Tests: Ausgabe in diese Datei statt an den gewählten Ort. */
    var testOutput: ((String) -> File)? = null

    /**
     * Neue Datei [name] (mit Endung) für das Werkzeug [t] anlegen. [cb] bekommt die Adresse; bei „Jedes Mal fragen“ (oder wenn
     * der Ort nicht erreichbar ist) erst nach der Dateiauswahl. Liefert sofort false, wenn abgefragt wird.
     */
    fun create(a: ReaderActivity, t: Tool, name: String, mime: String, cb: (Uri) -> Unit) {
        testOutput?.let { f -> cb(Uri.fromFile(f(name))); return }
        val uri = direct(a, t, name, mime, a.session?.source?.path)
        if (uri != null) { cb(uri); return }
        a.createAnyDocument(name, mime, cb)
    }

    /** Wie [create], aber ohne Dateiauswahl: null = muss abgefragt werden. */
    fun direct(ctx: Context, t: Tool, name: String, mime: String, besidePath: String?): Uri? = try {
        when (mode(ctx, t)) {
            MEDIA -> media(ctx, name, mime)
            FOLDER -> folder(ctx, t)?.createFile(mime, name)?.uri
            BESIDE -> besideDir(besidePath)?.let { Uri.fromFile(unique(it, name)) }
            else -> null
        }
    } catch (e: Exception) { DebugLog.w("Speicherort ${t.name}: $e"); null }

    /** Ordner für mehrere Dateien (PDF zu JPG/PNG): null = Ordner abfragen; MEDIA = Galerie. */
    fun directDir(ctx: Context, t: Tool, besidePath: String?): DocumentFile? = try {
        when (mode(ctx, t)) {
            FOLDER -> folder(ctx, t)
            BESIDE -> besideDir(besidePath)?.let { DocumentFile.fromFile(it) }
            else -> null
        }
    } catch (_: Exception) { null }

    /** Galerie: Bilder/<Ordner> bzw. Filme/<Ordner> (MediaStore). Die Datei bleibt „ausstehend“, bis [finishMedia]. */
    fun media(ctx: Context, name: String, mime: String): Uri? {
        val video = mime.startsWith("video/")
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/" + BuildConfig.FOLDER_NAME)
        }
        val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return ctx.contentResolver.insert(base, v)
    }

    fun isMedia(uri: Uri) = uri.authority == MediaStore.AUTHORITY

    /** Kurzer Ortsname für Meldungen. */
    fun where(ctx: Context, t: Tool): String = when (mode(ctx, t)) {
        MEDIA -> if (t == Tool.SCREEN_REC) tr("Filme/{1}", BuildConfig.FOLDER_NAME) else tr("Bilder/{1}", BuildConfig.FOLDER_NAME)
        FOLDER -> folder(ctx, t)?.name ?: ""
        BESIDE -> tr("neben der Original-PDF")
        else -> ""
    }

    private fun unique(dir: File, name: String): File {
        val base = name.substringBeforeLast('.'); val ext = name.substringAfterLast('.', "")
        var f = File(dir, name); var k = 2
        while (f.exists()) { f = File(dir, "$base ($k)" + if (ext.isNotEmpty()) ".$ext" else ""); k++ }
        return f
    }
}
