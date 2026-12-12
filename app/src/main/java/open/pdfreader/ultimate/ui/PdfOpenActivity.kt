package open.pdfreader.ultimate.ui

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import java.io.File

/** Accepts external PDF intents and forwards only the document URI and its grants. */
class PdfOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        // V14: Startbildschirm-Verknüpfung mit Dateipfad (bei „Zugriff auf alle Dateien“ zuverlässiger als die URI)
        val shortcutFile = incoming.getStringExtra(EXTRA_PATH)?.let { File(it) }?.takeIf { incoming.action == Intent.ACTION_VIEW && it.canRead() }
        val uri = when (incoming.action) {
            Intent.ACTION_VIEW -> shortcutFile?.let { Uri.fromFile(it) } ?: incoming.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) {
                incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                incoming.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            else -> null
        }
        if (uri != null && accepts(uri)) {
            val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            startActivity(Intent(this, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/pdf").addFlags(incoming.flags and grantFlags))
        }
        finish()
    }

    companion object { const val EXTRA_PATH = "open.pdfreader.ultimate.PATH" }

    private fun accepts(uri: Uri): Boolean = when (uri.scheme) {
        ContentResolver.SCHEME_CONTENT -> uri.authority != "$packageName.files"
        ContentResolver.SCHEME_FILE -> {
            val target = uri.path?.let { runCatching { File(it).canonicalFile.toPath() }.getOrNull() }
            val roots = listOf(Environment.getExternalStorageDirectory()) +
                getExternalFilesDirs(null).filterNotNull().mapNotNull { it.parentFile?.parentFile?.parentFile?.parentFile }
            target != null && roots.any { root ->
                val base = runCatching { root.canonicalFile.toPath() }.getOrNull()
                base != null && target.startsWith(base) && !target.startsWith(base.resolve("Android"))
            }
        }
        else -> false
    }
}
