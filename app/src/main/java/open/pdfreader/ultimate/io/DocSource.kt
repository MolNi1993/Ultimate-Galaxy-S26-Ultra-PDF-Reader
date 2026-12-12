package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Die geöffnete PDF-Datei: Inhalts-URI (Dateiauswahl, „Öffnen mit“) und – wenn ermittelbar – der echte Pfad.
 * Liest die Datei in eine Arbeitskopie und schreibt Änderungen zurück (direkt über die URI, sonst über den Pfad,
 * wenn „Zugriff auf alle Dateien“ erteilt ist).
 */
class DocSource(var uri: Uri, var path: String?, val name: String) {

    class NoWriteAccess(msg: String) : Exception(msg)

    data class Stat(val size: Long, val modified: Long, val hash: String?)

    val baseName get() = name.removeSuffix(".pdf").removeSuffix(".PDF")

    fun copyTo(ctx: Context, dest: File) {
        val inp = open(ctx) ?: throw java.io.FileNotFoundException(tr("Datei nicht lesbar: {1}", name))
        inp.use { i -> FileOutputStream(dest).use { o -> i.copyTo(o) } }
    }

    private fun open(ctx: Context) = try {
        ctx.contentResolver.openInputStream(uri)
    } catch (e: Exception) {
        DebugLog.w("URI nicht lesbar ($e), versuche Pfad")
        path?.let { p -> File(p).takeIf { it.canRead() }?.inputStream() }
    }

    fun stat(ctx: Context): Stat? {
        path?.let { p ->
            val f = File(p)
            if (f.exists() && hasAllFiles()) return Stat(f.length(), f.lastModified(), null)
        }
        return try {
            var size = -1L
            var mod = 0L
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { size = c.getLong(it) }
                    c.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED).takeIf { it >= 0 && !c.isNull(it) }?.let { mod = c.getLong(it) }
                }
            }
            if (mod > 0) Stat(size, mod, null) else Stat(size, 0, hash(ctx))
        } catch (e: Exception) {
            DebugLog.w("Dateistatus nicht ermittelbar: $e"); null
        }
    }

    fun hash(ctx: Context): String? = try {
        val md = MessageDigest.getInstance("SHA-1")
        val stream = open(ctx) ?: throw IOException(tr("Datei nicht lesbar: {1}", name))
        stream.use { i ->
            val buf = ByteArray(65536)
            while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Exception) { null }

    fun isSameDocument(candidate: DocSource): Boolean {
        if (uri == candidate.uri) return true
        val originalPath = path ?: return false
        val candidatePath = candidate.path ?: return false
        return runCatching {
            File(originalPath).canonicalFile == File(candidatePath).canonicalFile
        }.getOrDefault(false)
    }

    /** Arbeitsergebnis zurückschreiben. Wirft [NoWriteAccess], wenn weder URI noch Pfad beschreibbar sind. */
    fun writeFrom(ctx: Context, file: File): String {
        val errors = ArrayList<String>()
        val target = path?.let(::File)
        if (target != null && target.isFile && target.canWrite()) {
            try {
                val tmp = File.createTempFile(".pdf-reader-", ".tmp", target.absoluteFile.parentFile)
                try {
                    file.inputStream().use { input ->
                        FileOutputStream(tmp).use { output -> input.copyTo(output); output.fd.sync() }
                    }
                    if (!tmp.renameTo(target)) throw IOException(tr("Datei konnte nicht atomar ersetzt werden."))
                } finally {
                    tmp.delete()
                }
                try { android.media.MediaScannerConnection.scanFile(ctx, arrayOf(target.path), null, null) } catch (_: Exception) {}
                return tr("Pfad")
            } catch (e: Exception) {
                throw NoWriteAccess(tr("Pfad: {1}", e.message))
            }
        }
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            // nur kürzende Modi: „w“ allein kürzt bei manchen Anbietern nicht → Datenmüll am Dateiende
            for (mode in arrayOf("wt", "rwt")) {
                try {
                    val out = ctx.contentResolver.openOutputStream(uri, mode) ?: continue
                    out.use { o -> file.inputStream().use { it.copyTo(o) } }
                    val size = stat(ctx)?.size ?: -1
                    if (size > 0 && size != file.length()) DebugLog.w("Größe nach dem Schreiben $size ≠ ${file.length()} (Anbieter meldet evtl. alten Wert)")
                    return tr("URI ({1})", mode)
                } catch (e: Exception) {
                    errors.add("$mode: ${e.javaClass.simpleName}: ${e.message}")
                    if (e is SecurityException) break
                }
            }
        }
        throw NoWriteAccess(errors.joinToString("; ").ifEmpty { tr("keine Schreibberechtigung") })
    }

    fun toJson() = org.json.JSONObject().put("uri", uri.toString()).put("path", path).put("name", name)

    companion object {
        fun hasAllFiles() = try { Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() } catch (_: Exception) { false }

        fun fromJson(o: org.json.JSONObject) = DocSource(Uri.parse(o.getString("uri")), o.optString("path").takeIf { it.isNotEmpty() && it != "null" }, o.getString("name"))

        fun from(ctx: Context, uri: Uri): DocSource {
            var name = "Dokument.pdf"
            var size = -1L
            try {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getString(0)?.let { name = it }
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
            } catch (_: Exception) {}
            if (uri.scheme == ContentResolver.SCHEME_FILE) uri.path?.let { name = File(it).name; size = File(it).length() }
            if (name == "Dokument.pdf") uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { name = it }
            val path = resolvePath(ctx, uri, size)
            DebugLog.i("Quelle: $uri → Name „$name“, ${size} B, Pfad ${path ?: "unbekannt"}")
            return DocSource(uri, path, name)
        }

        /** Versucht, den echten Dateipfad zu ermitteln (nur nötig/brauchbar mit „Zugriff auf alle Dateien“). */
        fun resolvePath(ctx: Context, uri: Uri, size: Long): String? {
            if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.path
            fun ok(p: String?) = p != null && File(p).let { it.isFile && (size < 0 || it.length() == size) }
            // Only the system MediaStore is trusted to supply local paths.
            if (uri.authority == "media") try {
                ctx.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getString(0)?.let { if (ok(it)) return it }
                }
            } catch (_: Exception) {}
            // 2) Speicher-Anbieter (Dateiauswahl): Dokument-ID „primary:Download/x.pdf“
            try {
                if (DocumentsContract.isDocumentUri(ctx, uri) && uri.authority == "com.android.externalstorage.documents") {
                    val id = DocumentsContract.getDocumentId(uri)
                    val vol = id.substringBefore(':'); val rel = id.substringAfter(':', "")
                    val base = if (vol.equals("primary", true)) Environment.getExternalStorageDirectory().path else "/storage/$vol"
                    "$base/$rel".let { if (ok(it)) return it }
                }
            } catch (_: Exception) {}
            return null
        }

        fun persist(ctx: Context, uri: Uri) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            } catch (_: Exception) {
                try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            }
        }
    }
}
