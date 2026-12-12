package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.text.InputType
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.io.DebugLog
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * V45 (Punkt 1): Werkzeug „Metadaten“ – die gängigen Metadaten einer PDF anzeigen, ändern oder löschen:
 * Titel, Autor, Thema, Stichwörter, Ersteller (Programm), Erzeugt mit (PDF-Erzeuger), Erstellt am, Geändert am,
 * weitere Einträge des Info-Verzeichnisses und die XMP-Metadaten. Dazu (nur lesend) PDF-Version, Seiten, Verschlüsselung.
 * Ein geleertes Feld löscht den Eintrag; „Alles löschen“ leert alle Felder und entfernt die XMP-Metadaten.
 */
class MetadataUi(private val a: ReaderActivity) {
    data class Field(val key: String, val label: String, val date: Boolean = false)

    /** Gelesener Stand. */
    data class Meta(val values: Map<String, String>, val custom: Map<String, String>, val xmpBytes: Int,
                    val version: Float, val pages: Int, val encrypted: Boolean)

    var dialog: AlertDialog? = null
        private set
    val inputs = LinkedHashMap<String, EditText>()
    var xmpBox: CheckBox? = null
        private set

    companion object {
        val FIELDS = listOf(
            Field("Title", tr("Titel")), Field("Author", tr("Autor")), Field("Subject", tr("Thema")), Field("Keywords", tr("Stichwörter")),
            Field("Creator", tr("Ersteller (Programm)")), Field("Producer", tr("Erzeugt mit (PDF-Erzeuger)")),
            Field("CreationDate", tr("Erstellt am"), true), Field("ModDate", tr("Geändert am"), true),
        )
        private val STD = FIELDS.map { it.key }.toSet() + "Trapped"
        val DATE = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.GERMANY)
        var last: MetadataUi? = null

        fun read(doc: PDDocument): Meta {
            val info = doc.documentInformation
            val v = LinkedHashMap<String, String>()
            for (f in FIELDS) {
                val s = if (f.date) (if (f.key == "CreationDate") info.creationDate else info.modificationDate)?.let { DATE.format(it.time) }
                    else info.getCustomMetadataValue(f.key)
                if (!s.isNullOrEmpty()) v[f.key] = s
            }
            val custom = LinkedHashMap<String, String>()
            for (k in info.metadataKeys) if (k !in STD) info.getCustomMetadataValue(k)?.let { custom[k] = it }
            info.trapped?.let { custom["Trapped"] = it }
            val xmp = try { doc.documentCatalog.metadata?.let { m -> m.createInputStream().use { it.readBytes().size } } ?: 0 } catch (_: Exception) { 0 }
            return Meta(v, custom, xmp, doc.version, doc.numberOfPages, doc.isEncrypted)
        }

        /** Neue Werte schreiben: leer = Eintrag löschen. [custom] enthält alle übrigen Einträge (fehlende werden gelöscht). */
        fun write(doc: PDDocument, values: Map<String, String>, custom: Map<String, String>, removeXmp: Boolean) {
            val info = doc.documentInformation
            val dict = info.cosObject
            for (f in FIELDS) {
                val s = values[f.key]?.trim().orEmpty()
                if (s.isEmpty()) { dict.removeItem(COSName.getPDFName(f.key)); continue }
                if (f.date) {
                    val c = Calendar.getInstance().apply { time = DATE.parse(s) ?: throw IllegalArgumentException(tr("Datum „{1}“", s)) }
                    if (f.key == "CreationDate") info.creationDate = c else info.modificationDate = c
                } else info.setCustomMetadataValue(f.key, s)
            }
            for (k in info.metadataKeys.toList()) if (k !in STD || k == "Trapped") if (k !in custom) dict.removeItem(COSName.getPDFName(k))
            for ((k, v) in custom) if (k.isNotBlank()) { if (v.isBlank()) dict.removeItem(COSName.getPDFName(k)) else if (k == "Trapped") info.trapped = v else info.setCustomMetadataValue(k, v) }
            doc.documentInformation = info
            if (removeXmp) doc.documentCatalog.cosObject.removeItem(COSName.METADATA)
        }

        /** Alles entfernen: Info-Verzeichnis leeren, XMP löschen. */
        fun clearAll(doc: PDDocument) {
            doc.documentInformation = com.tom_roush.pdfbox.pdmodel.PDDocumentInformation()
            doc.documentCatalog.cosObject.removeItem(COSName.METADATA)
        }
    }

    private val customRows = ArrayList<Pair<EditText, EditText>>()

    fun show() {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            val m = s.withDoc { read(it) } ?: return@launch
            build(m)
        }
    }

    private fun build(m: Meta) {
        val ui = UiKit(a)
        val col = ui.column()
        col.addView(ui.hint(tr("Ein geleertes Feld löscht den Eintrag. Datumsangaben als TT.MM.JJJJ hh:mm:ss.")))
        for (f in FIELDS) {
            col.addView(ui.label(f.label))
            val e = ui.edit(m.values[f.key].orEmpty(), f.label, if (f.date) InputType.TYPE_CLASS_DATETIME else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            e.contentDescription = f.label
            inputs[f.key] = e
            col.addView(e)
        }
        val customBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun addCustom(k: String, v: String) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            val ke = ui.edit(k, "Name").apply { contentDescription = tr("Name des Eintrags") }
            val ve = ui.edit(v, tr("Wert")).apply { contentDescription = tr("Wert von {1}", k) }
            row.addView(ke, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ve, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
            customRows.add(ke to ve)
            customBox.addView(row)
        }
        if (m.custom.isNotEmpty()) col.addView(ui.label(tr("Weitere Einträge")))
        m.custom.forEach { (k, v) -> addCustom(k, v) }
        col.addView(customBox)
        col.addView(ui.button(tr("+ Eintrag hinzufügen")) { if (customRows.isEmpty()) col.addView(ui.label(tr("Weitere Einträge")), col.indexOfChild(customBox)); addCustom("", "") })
        val xmp = CheckBox(a).apply {
            text = if (m.xmpBytes > 0) tr("XMP-Metadaten entfernen ({1} Bytes – manche Programme zeigen diese statt der Felder oben)", m.xmpBytes) else tr("Keine XMP-Metadaten vorhanden")
            isEnabled = m.xmpBytes > 0
            setTextColor(Xo.TEXT)
        }
        xmpBox = xmp
        col.addView(xmp)
        col.addView(ui.hint(tr("PDF-Version {1} · {2} Seite", m.version, m.pages) + (if (m.pages == 1) "" else "n") + (if (m.encrypted) tr(" · verschlüsselt") else tr(" · nicht verschlüsselt"))))
        dialog = MaterialAlertDialogBuilder(a).setTitle(tr("Metadaten")).setView(ScrollView(a).apply { addView(col) })
            .setNegativeButton(tr("Abbrechen"), null)
            .setNeutralButton(tr("Alles löschen")) { _, _ ->
                MaterialAlertDialogBuilder(a).setTitle(tr("Alle Metadaten löschen?"))
                    .setMessage(tr("Titel, Autor, Thema, Stichwörter, Programm- und Datumsangaben, weitere Einträge und XMP-Metadaten werden aus der Datei entfernt."))
                    .setNegativeButton(tr("Abbrechen"), null)
                    .setPositiveButton(tr("Löschen")) { _, _ -> apply(tr("Metadaten gelöscht")) { clearAll(it) } }.show()
            }
            .setPositiveButton(tr("Speichern")) { _, _ ->
                val values = inputs.mapValues { it.value.text.toString() }
                for (f in FIELDS) if (f.date) values[f.key]?.trim()?.takeIf { it.isNotEmpty() }?.let { v ->
                    if (try { DATE.parse(v) } catch (_: Exception) { null } == null) { snack(tr("Datum „{1}“ nicht erkannt (TT.MM.JJJJ hh:mm:ss).", v)); return@setPositiveButton }
                }
                val custom = customRows.map { (k, v) -> k.text.toString().trim() to v.text.toString() }.filter { it.first.isNotEmpty() }.toMap()
                val rm = xmp.isChecked
                apply(tr("Metadaten geändert")) { write(it, values, custom, rm) }
            }
            .show()
        last = this
    }

    private fun snack(t: String) = Snackbar.make(a.findViewById(android.R.id.content), t, Snackbar.LENGTH_LONG).show()

    private fun apply(label: String, block: (PDDocument) -> Unit) {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            val ok = try { s.restructure(label, keepUndo = true, block = block) } catch (e: Exception) { DebugLog.e(label, e); false }
            if (!ok) snack(tr("{1} nicht möglich (Schreibrecht?).", label))
        }
    }
}
