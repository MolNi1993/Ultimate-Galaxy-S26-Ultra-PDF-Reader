package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession

/**
 * V39 (Video 6, „Sicheres PDF“): PDF mit Passwort schützen (AES-256, in der Datei selbst), Passwort ändern oder
 * entfernen; geschützte PDFs fragen beim Öffnen nach dem Passwort. Das Passwort bleibt nur im Arbeitsspeicher.
 */
class SecurePdfUi(private val a: ReaderActivity) {
    var lastDialog: AlertDialog? = null
        private set
    /** Zahl der abgeschlossenen Schutz-Änderungen (für Tests). */
    var done = 0
        private set

    private fun dp(v: Float) = (v * a.resources.displayMetrics.density).toInt()

    fun menu() {
        val s = a.session ?: return
        val enc = s.encrypted
        val items = if (enc) listOf(tr("Passwort ändern"), tr("Passwort entfernen"), tr("Geschützte Kopie erstellen")) else listOf(tr("PDF schützen (Passwort festlegen)"), tr("Geschützte Kopie erstellen"))
        val d = MaterialAlertDialogBuilder(a).setTitle(if (enc) tr("Sicheres PDF – diese PDF ist geschützt") else tr("Sicheres PDF"))
            .setItems(items.toTypedArray()) { _, i ->
                when (items[i]) {
                    tr("Passwort entfernen") -> removePassword()
                    tr("Geschützte Kopie erstellen") -> a.v4.passwordCopy()
                    else -> protect()
                }
            }
            .setNegativeButton(tr("Schließen"), null).create()
        lastDialog = d
        d.show()
    }

    private fun fields(hint2: Boolean): Triple<LinearLayout, EditText, EditText> {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22f), dp(8f), dp(22f), 0) }
        val p1 = EditText(a).apply { hint = tr("Passwort"); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; contentDescription = tr("Passwort") }
        val p2 = EditText(a).apply { hint = tr("Passwort bestätigen"); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; contentDescription = tr("Passwort bestätigen") }
        col.addView(p1); col.addView(p2)
        if (hint2) col.addView(Xo.text(a, tr("Die PDF lässt sich danach nur noch mit diesem Passwort öffnen (auch in anderen Programmen). Verschlüsselung AES-256. Ein vergessenes Passwort lässt sich nicht wiederherstellen."), 13f, Xo.TEXT2, lines = 5))
        return Triple(col, p1, p2)
    }

    /** PDF schützen bzw. Passwort ändern – direkt in der Datei (Rückgängig über den Pfeil). */
    fun protect() {
        val s = a.session ?: return
        val (col, p1, p2) = fields(true)
        val d = MaterialAlertDialogBuilder(a).setTitle(if (s.encrypted) tr("Passwort ändern") else tr("PDF schützen")).setView(col)
            .setPositiveButton(tr("Schützen"), null).setNegativeButton(tr("Abbrechen"), null).create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val p = p1.text.toString()
                when {
                    p.length < 4 -> p1.error = tr("Mindestens 4 Zeichen")
                    p != p2.text.toString() -> p2.error = tr("Passwörter stimmen nicht überein")
                    else -> { d.dismiss(); apply(s, p) }
                }
            }
        }
        lastDialog = d
        d.show()
    }

    fun apply(s: DocSession, pw: String) {
        a.lifecycleScope.launch {
            val ok = s.restructure(if (s.encrypted) tr("Passwort geändert") else tr("PDF geschützt"), keepUndo = true) { doc ->
                val ap = com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()
                val pol = com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy(pw, pw, ap)
                pol.encryptionKeyLength = 256
                doc.isAllSecurityToBeRemoved = false
                doc.protect(pol)
                s.password = pw
                DocSession.knownPasswords[s.source.uri.toString()] = pw
            }
            DebugLog.i("Sicheres PDF: geschützt = $ok"); done++
            a.readerNotice(a.pages, if (ok) tr("PDF mit Passwort geschützt (AES-256).") else tr("Schützen nicht möglich."), 3500)
        }
    }

    /** Passwort entfernen – die Datei wird unverschlüsselt gespeichert. */
    fun removePassword() {
        val s = a.session ?: return
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Passwort entfernen?"))
            .setMessage(tr("Die PDF wird ohne Passwort gespeichert und lässt sich dann von jedem öffnen."))
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Entfernen")) { _, _ -> remove(s) }.create()
        lastDialog = d
        d.show()
    }

    fun remove(s: DocSession) {
        a.lifecycleScope.launch {
            // das Passwort bleibt in der Sitzung – „Rückgängig“ stellt die geschützte Fassung wieder her
            val ok = s.restructure(tr("Passwort entfernt"), keepUndo = true) { doc -> doc.isAllSecurityToBeRemoved = true }
            DebugLog.i("Sicheres PDF: Passwort entfernt = $ok"); done++
            a.readerNotice(a.pages, if (ok) tr("Passwort entfernt.") else tr("Entfernen nicht möglich."), 3500)
        }
    }

    /** Beim Öffnen: Passwort abfragen; null = abgebrochen. */
    fun askOpenPassword(name: String, wrong: Boolean, cb: (String?) -> Unit) {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22f), dp(8f), dp(22f), 0) }
        val p = EditText(a).apply { hint = tr("Passwort"); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; contentDescription = tr("Passwort"); if (wrong) error = tr("Falsches Passwort") }
        col.addView(p)
        var done = false
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Geschützte PDF")).setMessage(tr("„{1}“ ist mit einem Passwort geschützt.", name)).setView(col)
            .setPositiveButton(tr("Öffnen")) { _, _ -> done = true; cb(p.text.toString()) }
            .setNegativeButton(tr("Abbrechen")) { _, _ -> done = true; cb(null) }
            .create()
        d.setOnCancelListener { if (!done) { done = true; cb(null) } }
        lastDialog = d
        d.show()
        p.requestFocus()
    }
}
