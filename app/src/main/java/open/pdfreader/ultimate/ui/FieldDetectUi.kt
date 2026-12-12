package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.FieldDetect
import open.pdfreader.ultimate.core.FieldKind
import open.pdfreader.ultimate.core.Forms
import open.pdfreader.ultimate.io.DebugLog

/**
 * V39 (Video 6): „Formularfelder erkennen“ (Leiste „Formular vorbereiten“). Sucht offline nach Schreiblinien,
 * Unterstrichen, leeren Rahmen und Kästchen, zeigt die Funde umrandet auf den Seiten und als Liste zum Abhaken;
 * „Anlegen“ erstellt die gewählten Felder (ein Rückgängig-Schritt über den Pfeil).
 */
class FieldDetectUi(private val a: ReaderActivity) {
    var found: List<FieldDetect.Found> = emptyList()
        private set
    var dialog: AlertDialog? = null
        private set
    var created = 0
        private set

    fun run() {
        val s = a.session ?: return
        // V40: Text bei Bedarf erst vorbereiten (große PDFs in der Seitenansicht) – dann geht es von selbst weiter
        if (!s.reflowReady) { a.readerNotice(a.pages, tr("Text wird vorbereitet …"), 2500); a.needReflow { run() }; return }
        if (!a.pageMode) a.setPageMode(true)
        a.readerNotice(a.pages, tr("Formularfelder werden gesucht …"), 1500)
        a.lifecycleScope.launch {
            val list = s.withDoc { doc -> FieldDetect.detect(doc, s.rd, s.fields) { DebugLog.i(it) } }.orEmpty()
            if (a.session !== s) return@launch
            found = list
            if (list.isEmpty()) {
                MaterialAlertDialogBuilder(a).setTitle(tr("Formularfelder erkennen"))
                    .setMessage(tr("Keine Schreiblinien, Unterstriche, leeren Rahmen oder Kästchen gefunden. Gescannte Formulare (nur Bild) lassen sich so nicht erkennen – Felder dann mit den Werkzeugen dieser Leiste anlegen."))
                    .setPositiveButton("OK", null).show().also { dialog = it }
                return@launch
            }
            show(list)
        }
    }

    private fun show(list: List<FieldDetect.Found>) {
        a.pages.overlayRects = list.map { it.page to it.rect }
        list.firstOrNull()?.let { if (it.page != a.currentPage()) a.goToPage(it.page) }
        val checked = BooleanArray(list.size) { true }
        val labels = list.map { f ->
            val kind = if (f.kind == FieldKind.CHECK) tr("☐ Kästchen") else if (f.multiline) tr("▭ Textfeld (mehrzeilig)") else tr("▭ Textfeld")
            "$kind „${f.name}“ – S. ${f.page + 1} (${f.why})"
        }.toTypedArray()
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("{1} Formularfelder erkannt", list.size))
            .setMultiChoiceItems(labels, checked) { _, i, on ->
                checked[i] = on
                a.pages.overlayRects = list.filterIndexed { k, _ -> checked[k] }.map { it.page to it.rect }
            }
            .setNegativeButton(tr("Abbrechen")) { _, _ -> a.pages.overlayRects = emptyList() }
            .setPositiveButton(tr("Anlegen")) { _, _ -> create(list.filterIndexed { k, _ -> checked[k] }) }
            .create()
        d.setOnCancelListener { a.pages.overlayRects = emptyList() }
        dialog = d
        d.show()
    }

    /** Gewählte Funde als echte Formularfelder anlegen. */
    fun create(list: List<FieldDetect.Found>) {
        val s = a.session ?: return
        a.pages.overlayRects = emptyList()
        if (list.isEmpty()) return
        val st = a.styles.get(Tool.FIELD_TEXT)
        a.lifecycleScope.launch {
            var n = 0
            val ok = s.restructure(tr("{1} Formularfelder erkannt", list.size), keepUndo = true) { doc ->
                for (f in list) try {
                    Forms.addField(doc, f.page, f.rect, f.kind, f.name, emptyList(), f.multiline,
                        if (f.kind == FieldKind.TEXT) Forms.appearanceString(st.font, if (f.h < 16f) (f.h * 0.62f).coerceIn(7f, st.fontSize) else st.fontSize, st.textColor) else null)
                    n++
                } catch (e: Exception) { DebugLog.w("Feld „${f.name}“: $e") }
            }
            created = if (ok) n else 0
            if (!ok || a.session !== s) { a.readerNotice(a.pages, tr("Felder konnten nicht angelegt werden."), 3000); return@launch }
            DebugLog.i("Erkannte Felder angelegt: $n")
            a.readerNotice(a.pages, tr("{1} Formularfelder angelegt – antippen zum Ausfüllen, lange drücken zum Verschieben", n), 4500) {
                setAction(tr("Rückgängig")) { a.undoAny() }
            }
        }
    }
}
