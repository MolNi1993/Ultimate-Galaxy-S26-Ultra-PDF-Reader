package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.io.Prefs

/**
 * V20: „Werkzeugleisten anpassen …“ und „Tastaturkürzel“ – früher im „⋮“-Menü des Lesers, jetzt in den
 * App-Einstellungen. Funktioniert ohne geöffneten Leser (die Leisten liegen in den Einstellungen der App).
 */
object ToolbarSettings {

    val shortcuts = listOf(
        tr("Strg + F") to tr("Suchen"), tr("F3 / Strg + G") to tr("Nächster Treffer (Umschalt = vorheriger)"), tr("Strg + Z") to tr("Rückgängig"), tr("Strg + Y / Strg + Umschalt + Z") to tr("Wiederholen"),
        tr("Strg + S") to tr("Speichern"), tr("Strg + P") to tr("Drucken"), tr("Strg + O") to tr("PDF in neuem Tab öffnen"), tr("Strg + W") to tr("Tab schließen"),
        tr("Strg + Tab") to tr("Nächster Tab (Umschalt = vorheriger)"), tr("Strg + Plus / Minus / 0") to tr("Zoom / Zurücksetzen (Seitenansicht)"),
        tr("Bild ↑ / Bild ↓ / Leertaste") to tr("Seite zurück / weiter"), tr("Pos1 / Ende") to tr("Anfang / Ende"), tr("Strg + L") to tr("Gehe zu Seite"),
        "F11" to tr("Vollbild"), tr("Strg + M") to tr("Lesemodus ↔ Seitenansicht"), tr("Strg + B") to tr("Lesezeichen setzen"), tr("Strg + E") to tr("Werkzeugleiste ein/aus"),
        tr("Esc") to tr("Auswahl aufheben / Werkzeug ablegen"), tr("Entf") to tr("Ausgewählte Anmerkung löschen"), tr("Strg + C / Strg + V") to tr("Auswahl kopieren / Anmerkung einfügen"),
        "H, U, S, Q" to tr("Textmarker, Unterstreichen, Durchstreichen, Wellenlinie"), "P, M, E" to tr("Stift, Marker, Radierer"),
        "R, O, L, A" to tr("Rechteck, Ellipse, Linie, Pfeil"), "T, N, I" to tr("Text, Notiz, Bild"), tr("Strg + /") to tr("Diese Übersicht"),
    )

    fun showShortcuts(act: AppCompatActivity) {
        val ui = UiKit(act)
        val col = ui.column()
        for ((k, v) in shortcuts) col.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(TextView(act).apply { text = k; setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD); textSize = 13f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f))
            addView(TextView(act).apply { text = v; textSize = 14f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
            setPadding(0, ui.dp(4f), 0, ui.dp(4f))
        })
        MaterialAlertDialogBuilder(act).setTitle(tr("Tastaturkürzel")).setView(ui.scroll(col)).setPositiveButton("OK", null).show()
    }

    /** Werkzeugleisten: Anzeige (ein-/zweizeilig), Leisten bearbeiten, verwenden, eigene anlegen/löschen. */
    fun show(act: AppCompatActivity, changed: () -> Unit = {}) {
        val ui = UiKit(act)
        val prefs = Prefs(act)
        val col = ui.column()
        col.addView(ui.title(tr("Werkzeugleisten anpassen")))
        col.addView(ui.hint(tr("Leiste antippen = bearbeiten (Werkzeuge an/aus, Reihenfolge). „Favoriten“ ist deine persönliche Leiste. Oben in der Werkzeugleiste kannst du zwischen den Leisten wechseln.")))
        val rows = ChipGroup(act).apply { isSingleSelection = true }
        rows.addView(ui.chip(tr("Einzeilig"), prefs.toolbarRows == 1) { prefs.toolbarRows = 1; changed() })
        rows.addView(ui.chip(tr("Zweizeilig"), prefs.toolbarRows == 2) { prefs.toolbarRows = 2; changed() })
        col.addView(ui.label(tr("Anzeige"))); col.addView(rows)
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            list.removeAllViews()
            for (t in Toolbars.all(act)) {
                val custom = !t.builtin
                list.addView(LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    addView(TextView(act).apply {
                        text = (if (t.name == prefs.toolbarName) "● " else "") + "${tr(t.name)}  (${t.tools.size})"; textSize = 16f
                        setPadding(0, ui.dp(10f), 0, ui.dp(10f))
                        setOnClickListener { ToolbarEditor(act, t) { fill(); changed() }.show() }
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(ui.button(tr("Verwenden")) { prefs.toolbarName = t.name; changed(); fill() })
                    if (custom) addView(ui.button("✕") { Toolbars.delete(act, t.name); if (prefs.toolbarName == t.name) prefs.toolbarName = "Alle"; fill(); changed() })
                })
            }
        }
        col.addView(ui.label(tr("Leisten"))); col.addView(list)
        col.addView(ui.button(tr("+ Eigene Werkzeugleiste"), outlined = false) {
            val et = ui.edit("", tr("Name, z. B. Lernen"))
            MaterialAlertDialogBuilder(act).setTitle(tr("Neue Werkzeugleiste")).setView(FrameLayout(act).apply { setPadding(ui.dp(20f), 0, ui.dp(20f), 0); addView(et) })
                .setPositiveButton(tr("Anlegen")) { _, _ ->
                    val n = et.text.toString().trim()
                    if (n.isNotEmpty() && Toolbars.all(act).none { it.name == n }) { val tb = Toolbar(n, listOf(Tool.HIGHLIGHT, Tool.PEN, Tool.ERASER), false); Toolbars.update(act, null, tb); ToolbarEditor(act, tb) { fill(); changed() }.show() }
                }.setNegativeButton(tr("Abbrechen"), null).show()
        })
        fill()
        ui.sheet(col)
    }
}
