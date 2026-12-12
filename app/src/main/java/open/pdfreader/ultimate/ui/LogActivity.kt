package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.io.DebugLog
import java.io.File

class LogActivity : AppCompatActivity() {
    private var file: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log)
        I18n.apply(findViewById<android.view.View>(android.R.id.content))
        val tb = findViewById<MaterialToolbar>(R.id.toolbar)
        tb.setNavigationOnClickListener { finish() }
        tb.inflateMenu(R.menu.log)
        I18n.apply(tb.menu)
        tb.setOnMenuItemClickListener { item ->
            val f = file
            when (item.itemId) {
                R.id.log_choose -> {
                    val all = DebugLog.all(this)
                    MaterialAlertDialogBuilder(this).setTitle(tr("Protokoll wählen")).setItems(all.map { it.name }.toTypedArray()) { _, i -> show(all[i]) }.show()
                }
                R.id.log_share -> if (f != null) {
                    val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Protokoll teilen")))
                }
                R.id.log_save -> if (f != null) {
                    val ok = DebugLog.saveToDownloads(this, f) != null
                    Toast.makeText(this, if (ok) tr("Gespeichert in Download/{1}/", DebugLog.PUBLIC_DIR) else tr("Speichern fehlgeschlagen"), Toast.LENGTH_LONG).show()
                }
                R.id.log_copy -> if (f != null) {
                    (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("Protokoll"), f.readText().takeLast(200_000)))
                    Toast.makeText(this, tr("Kopiert"), Toast.LENGTH_SHORT).show()
                }
            }
            true
        }
        show(DebugLog.current() ?: DebugLog.all(this).firstOrNull())
    }

    private fun show(f: File?) {
        file = f
        findViewById<MaterialToolbar>(R.id.toolbar).subtitle = f?.name
        // V25: Hinweis, wenn die Protokollierung aus ist
        val off = if (DebugLog.enabled) "" else tr("Hinweis: ") + DebugLog.stateText(this) + "\n\n"
        findViewById<TextView>(R.id.logText).text = off + (f?.readText()?.takeLast(300_000) ?: tr("Kein Protokoll vorhanden."))
        val sv = findViewById<ScrollView>(R.id.scroll)
        sv.post { sv.fullScroll(ScrollView.FOCUS_DOWN) }
    }
}
