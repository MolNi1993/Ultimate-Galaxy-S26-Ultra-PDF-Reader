package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.FieldKind
import open.pdfreader.ultimate.core.FieldWidget
import open.pdfreader.ultimate.core.FormField
import open.pdfreader.ultimate.core.Forms
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.Blobs
import open.pdfreader.ultimate.io.DebugLog
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * V38: Seitenredaktion (Video 5), Link-Werkzeug mit Vorlagen (Video 6), Anhang-Werkzeug (Video 8), Formular-Textfeld
 * wie Xodo (Video 2).
 */
internal class V38Dialogs(private val a: ReaderActivity) {
    private val ui get() = a.v4.ui
    private fun snack(t: String, ms: Int = 2500) = a.v4.snack(t, ms)
    private fun dp(v: Float) = ui.dp(v)

    var lastDialog: AlertDialog? = null
        private set

    // ================================================================== Seitenredaktion

    /** Dialog wie Xodo: aktuelle Seite oder Seitenbereich zum Schwärzen vormerken. */
    fun pageRedactDialog() {
        val s = a.session ?: return
        val n = s.pageBoxes.size
        if (n == 0) return
        val cur = a.currentPage().coerceIn(0, n - 1)
        val col = ui.column()
        val rg = RadioGroup(a)
        val rCur = RadioButton(a).apply { id = View.generateViewId(); text = tr("Aktuelle Seite markieren: {1}", s.pageLabel(cur)) }
        val rRange = RadioButton(a).apply { id = View.generateViewId(); text = tr("Bestimmten Seitenbereich markieren") }
        rg.addView(rCur); rg.addView(rRange); rg.check(rCur.id)
        col.addView(rg)
        val from = ui.edit("${cur + 1}", "von", InputType.TYPE_CLASS_NUMBER).apply { contentDescription = tr("Erste Seite"); gravity = Gravity.CENTER }
        val to = ui.edit("${cur + 1}", "bis", InputType.TYPE_CLASS_NUMBER).apply { contentDescription = tr("Letzte Seite"); gravity = Gravity.CENTER }
        for (e in listOf(from, to)) e.setOnFocusChangeListener { _, has -> if (has) rg.check(rRange.id) }
        col.addView(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(32f), 0, 0, 0)
            addView(from, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(a).apply { text = "–"; setPadding(dp(8f), 0, dp(8f), 0) })
            addView(to, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(a).apply { text = "/ $n"; setPadding(dp(8f), 0, 0, 0) })
        })
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Seitenredaktion")).setView(col)
            .setPositiveButton(tr("Redaktion markieren"), null)
            .setNegativeButton(tr("Abbrechen"), null)
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val range = if (rg.checkedRadioButtonId == rCur.id) cur..cur else {
                    val f = from.text.toString().toIntOrNull(); val t = to.text.toString().toIntOrNull()
                    if (f == null || t == null || f < 1 || t > n || f > t) { Toast.makeText(a, tr("Seitenbereich 1 bis {1} angeben (von ≤ bis).", n), Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                    (f - 1)..(t - 1)
                }
                d.dismiss()
                markPages(range)
            }
        }
        lastDialog = d
        d.show()
    }

    /** Ganze Seiten als Schwärzungen vormerken (je Seite eine Fläche über die ganze Seite). */
    fun markPages(range: IntRange): List<Shape> {
        val s = a.session ?: return emptyList()
        val st = a.styles.get(Tool.REDACT_AREA)
        val now = System.currentTimeMillis()
        val shapes = range.filter { it in s.pageBoxes.indices }.map { p ->
            val b = s.pageBoxes[p]
            Shape(PageView.newId(), ShapeKind.REDACT, p, listOf(floatArrayOf(b.llx, b.lly, b.urx, b.ury)), Color.BLACK, st.fill ?: Color.BLACK, 1f, 0f,
                textColor = st.textColor, author = a.prefs.author, created = now, modified = now)
        }
        if (shapes.isEmpty()) return shapes
        s.beginGroup(); shapes.forEach(s::addShape); s.endGroup()
        DebugLog.i("Seitenredaktion: ${shapes.size} Seite(n) vorgemerkt")
        if (!a.pageMode) a.setPageMode(true)
        a.buildToolRow()
        a.readerNotice(a.pages, tr("{1} zum Schwärzen vorgemerkt – ANWENDEN schwärzt endgültig", if (shapes.size == 1) tr("Seite") else tr("{1} Seiten", shapes.size)), 4500) {
            setAction(tr("Jetzt anwenden")) { a.v4.redactApplyDialog(shapes.map { it.id }.toSet()) }
        }
        return shapes
    }

    // ================================================================== Link

    /** Ziel eines Links wählen (Video 6): Website (mit Vorlagen) oder Seite dieser PDF. */
    fun linkDialog(sh: Shape, isNew: Boolean) {
        val s = a.session ?: return
        val n = s.pageBoxes.size
        val col = ui.column()
        val rg = RadioGroup(a)
        val rWeb = RadioButton(a).apply { id = View.generateViewId(); text = tr("Link zu einer Website") }
        val url = EditText(a).apply {
            hint = "www.example.com"; isSingleLine = true; contentDescription = tr("Adresse")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(ShapeData.str(sh.data, "url").orEmpty())
        }
        val rPage = RadioButton(a).apply { id = View.generateViewId(); text = tr("Link zu einer Seite in diesem PDF") }
        val page = EditText(a).apply {
            hint = tr("Seitenzahl (1 - {1})", n); isSingleLine = true; contentDescription = tr("Seitenzahl")
            inputType = InputType.TYPE_CLASS_NUMBER
            ShapeData.int(sh.data, "page", -1).takeIf { it >= 0 }?.let { setText("${it + 1}") }
        }
        rg.addView(rWeb); rg.addView(url); rg.addView(rPage); rg.addView(page)
        rg.check(if (ShapeData.int(sh.data, "page", -1) >= 0) rPage.id else rWeb.id)
        url.setOnFocusChangeListener { _, has -> if (has) rg.check(rWeb.id) }
        page.setOnFocusChangeListener { _, has -> if (has) rg.check(rPage.id) }
        col.addView(rg)
        // V38 (Punkt 6): Vorlagen für Websites
        val tpl = TextView(a).apply {
            text = tr("▾ Vorlagen"); setTextColor(Xo.ACCENT); textSize = 15f; setPadding(0, dp(8f), 0, dp(4f)); contentDescription = tr("Vorlagen")
            setOnClickListener { v -> templateMenu(v, url) { rg.check(rWeb.id) } }
        }
        col.addView(tpl)
        var ok = false
        val d = MaterialAlertDialogBuilder(a).setView(col)
            .setPositiveButton("OK", null)
            .setNegativeButton(tr("Abbrechen"), null)
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val cur = s.shape(sh.id) ?: run { d.dismiss(); return@setOnClickListener }
                // V39: Text-Link trägt die Kennung „tlink“ und färbt den Text (Website blau, Seite lila)
                val mark = if (cur.kind == ShapeKind.TEXT_LINK) "tlink" else "link"
                val data = if (rg.checkedRadioButtonId == rWeb.id) {
                    val u = LinkTemplates.normalize(url.text.toString())
                    if (u.isEmpty()) { Toast.makeText(a, tr("Bitte eine Adresse eingeben."), Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                    ShapeData.with(cur.data, "lmk" to mark, "url" to u, "page" to null)
                } else {
                    val p = page.text.toString().toIntOrNull()
                    if (p == null || p !in 1..n) { Toast.makeText(a, tr("Seitenzahl 1 bis {1} angeben.", n), Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                    ShapeData.with(cur.data, "lmk" to mark, "page" to p - 1, "url" to null)
                }
                ok = true
                val wasWeb = ShapeData.str(cur.data, "url") != null
                val typeChanged = ShapeData.str(cur.data, "lmk") == null || wasWeb != (ShapeData.str(data, "url") != null)
                val next = if (cur.kind == ShapeKind.TEXT_LINK && typeChanged) cur.copy(data = data, color = LinkColors.forData(a, data)) else cur.copy(data = data)
                // V39: Text-Link über einen Seitenwechsel – alle Teile („grp“) bekommen dasselbe Ziel
                val grp = ShapeData.str(cur.data, "grp")
                val parts = if (grp != null) s.shapes.filter { it.id != cur.id && ShapeData.str(it.data, "grp") == grp } else emptyList()
                if (parts.isNotEmpty()) s.beginGroup()
                s.updateShape(cur, next)
                for (o in parts) s.updateShape(o, o.copy(data = ShapeData.with(data, "grp" to grp), color = next.color))
                if (parts.isNotEmpty()) s.endGroup()
                d.dismiss()
                s.shape(sh.id)?.let { a.selectShape(it) }
                DebugLog.i("Link: ${ShapeData.str(data, "url") ?: "Seite ${ShapeData.int(data, "page") + 1}"}")
            }
        }
        d.setOnDismissListener { if (!ok && isNew) s.shape(sh.id)?.let { if (ShapeData.str(it.data, "lmk") == null) {
            val grp = ShapeData.str(it.data, "grp")
            val all = if (grp != null) s.shapes.filter { o -> ShapeData.str(o.data, "grp") == grp } else listOf(it)
            if (all.size > 1) s.deleteMany(all.map { o -> o.id }.toSet()) else s.deleteShape(it)
            a.clearPageSelection()
        } } }
        lastDialog = d
        d.show()
        url.requestFocus()
    }

    private fun templateMenu(anchor: View, url: EditText, picked: () -> Unit) {
        val pm = PopupMenu(a, anchor)
        val list = LinkTemplates.all(a)
        list.forEachIndexed { i, t -> pm.menu.add(0, i, i, "${t.name} – ${LinkTemplates.label(t.url)}") }
        pm.menu.add(1, 1000, 1000, tr("Adresse als Vorlage speichern …"))
        pm.menu.add(1, 1001, 1001, tr("Vorlagen verwalten …"))
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1000 -> LinkTemplates.edit(a, null, url.text.toString(), then = {})
                1001 -> LinkTemplates.manage(a)
                else -> { url.setText(list[mi.itemId].url); url.setSelection(url.text.length); picked() }
            }
            true
        }
        pm.show()
    }

    /** Link folgen: Website nach Rückfrage (wie Xodo „Webseite öffnen“), Seite direkt. */
    fun followLink(sh: Shape) {
        val u = ShapeData.str(sh.data, "url")
        val p = ShapeData.int(sh.data, "page", -1)
        when {
            u != null -> {
                val d = MaterialAlertDialogBuilder(a).setTitle(tr("Webseite öffnen")).setMessage(tr("Möchten Sie die Seite unter {1} öffnen?", u))
                    .setNegativeButton(tr("Abbrechen"), null)
                    .setPositiveButton(tr("Öffnen")) { _, _ -> a.openUrl(u) }
                    .create()
                lastDialog = d; d.show()
            }
            p >= 0 -> a.goToPage(p)
            else -> a.selectShape(sh)
        }
    }

    // ================================================================== Anhang

    /** Datei wählen und als Büroklammer an die Stelle setzen (Video 8). */
    fun placeAttachment(page: Int, at: FloatArray) {
        val s = a.session ?: return
        a.filePicked = { uri ->
            a.lifecycleScope.launch {
                val info = withContext(Dispatchers.IO) { try { importFile(uri) } catch (e: Exception) { DebugLog.e("Anhang", e); null } }
                if (info == null || a.session !== s) { snack(tr("Datei konnte nicht gelesen werden.")).show(); return@launch }
                val (blob, name, mime) = info
                addMedia(s, Tool.ATTACH, page, at, ShapeData.with("", "lmk" to "attach", "blob" to blob, "file" to name, "mime" to mime), name)
            }
        }
        a.pickFile.launch(arrayOf("*/*"))
    }

    /** Datei in den App-Speicher kopieren: (Blob, Name, MIME). */
    private fun importFile(uri: Uri): Triple<String, String, String> {
        var name = tr("Anhang")
        a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
        val mime = a.contentResolver.getType(uri) ?: "application/octet-stream"
        val ext = name.substringAfterLast('.', "bin")
        val blob = Blobs.create(a, ext) { f -> a.contentResolver.openInputStream(uri)!!.use { inp -> f.outputStream().use { inp.copyTo(it) } } }
        return Triple(blob, name, mime)
    }

    /** Anhang- bzw. Audio-Form an der Stelle (Symbol 20 pt) anlegen und auswählen. */
    fun addMedia(s: open.pdfreader.ultimate.io.DocSession, tool: Tool, page: Int, at: FloatArray, data: String, text: String = ""): Shape {
        val st = a.styles.get(tool)
        val now = System.currentTimeMillis()
        val b = s.pageBoxes[page]
        val sz = 20f
        val x0 = (at[0] - sz / 2).coerceIn(b.llx, max(b.llx, b.urx - sz)); val y0 = (at[1] - sz / 2).coerceIn(b.lly, max(b.lly, b.ury - sz))
        val kind = if (tool == Tool.SOUND) ShapeKind.SOUND else ShapeKind.ATTACH
        val sh = Shape(PageView.newId(), kind, page, listOf(floatArrayOf(x0, y0, x0 + sz, y0 + sz)), st.color, opacity = st.opacity, width = 1f,
            text = text, author = a.prefs.author, created = now, modified = now, data = data)
        s.addShape(sh)
        a.selectShape(sh)
        DebugLog.i("${kind.label} eingefügt: S.${page + 1}")
        if (!a.prefs.continuousAnnot) { a.activeTool = null; a.buildToolRow(); a.updateUi() }
        return sh
    }

    // ================================================================== Formular-Textfeld (Video 2)

    /** Textfeld sofort anlegen – ohne Dialog, Name automatisch, Stil aus dem Werkzeug; danach Schnellmenü. */
    fun createTextField(page: Int, rect: FloatArray) {
        val s = a.session ?: return
        val st = a.styles.get(Tool.FIELD_TEXT)
        val anchor = a.pages
        a.lifecycleScope.launch {
            var made = ""
            val ok = s.restructure(tr("{1} erstellt", Tool.FIELD_TEXT.label), keepUndo = true) { doc ->
                made = Forms.addField(doc, page, rect, FieldKind.TEXT, tr("Textfeld"), emptyList(), false,
                    Forms.appearanceString(st.font, st.fontSize, st.textColor))
            }
            if (!ok || a.session !== s) return@launch
            DebugLog.i("Formular-Textfeld „$made“ S.${page + 1}")
            val f = s.fields.firstOrNull { it.name == made } ?: return@launch
            a.pages.post { selectField(f, f.widgets.first()) }
            if (!a.prefs.continuousAnnot) { a.activeTool = null; a.buildToolRow(); a.updateUi() }
            a.readerNotice(anchor, tr("{1} „{2}“ erstellt – antippen zum Ausfüllen", Tool.FIELD_TEXT.label, made), 2200)
        }
    }

    /**
     * V39 (Video 2): Feld auswählen – Rahmen mit Griffen (Größe ändern), innen ziehen verschiebt, dazu das Schnellmenü.
     * Die Träger-Form „field:<Name>“ lebt nur in der Seitenansicht; erst beim Loslassen wird die PDF geändert.
     */
    fun selectField(f: FormField, w: FieldWidget) {
        val r = floatArrayOf(min(w.rect[0], w.rect[2]), min(w.rect[1], w.rect[3]), max(w.rect[0], w.rect[2]), max(w.rect[1], w.rect[3]))
        val carrier = Shape(PageView.FIELD_PREFIX + f.name, ShapeKind.RECT, w.page, listOf(r), 0, width = 0f)
        a.pages.fieldSel = carrier
        a.pages.selMarkId = null; a.pages.textSel = null
        a.pages.selShapeId = carrier.id
        fieldMenu(f, w)
    }

    /**
     * V39: Feld verschoben oder in der Größe geändert (Griffe losgelassen). V40 (Video 12): ohne Umbau und Neuöffnen –
     * die neue Lage gilt sofort (kein Flackern, Auswahl bleibt), in die PDF kommt sie beim Speichern.
     */
    fun moveField(before: Shape, after: Shape) {
        val s = a.session ?: return
        val name = before.id.removePrefix(PageView.FIELD_PREFIX)
        val old = before.bounds(); val nr = after.bounds()
        a.barPage.dismiss()
        // Träger gleich auf die neue Lage setzen – die Auswahl bleibt beim Speichern im Speicher bestehen
        a.pages.fieldSel = after.copy(pts = listOf(nr)); a.pages.selShapeId = after.id
        s.moveFieldRect(name, before.page, old, nr)
        val f = s.fields.firstOrNull { it.name == name } ?: return
        val w = f.widgets.firstOrNull { it.page == before.page && abs(min(it.rect[0], it.rect[2]) - nr[0]) < 0.5f && abs(min(it.rect[1], it.rect[3]) - nr[1]) < 0.5f } ?: f.widgets.first()
        DebugLog.i(if (abs((nr[2] - nr[0]) - (old[2] - old[0])) < 0.5f && abs((nr[3] - nr[1]) - (old[3] - old[1])) < 0.5f) "Feld verschoben: $name" else "Feldgröße geändert: $name")
        selectField(f, w)
    }

    /** Schnellmenü eines Formularfelds: Stil (nur Textfelder), Eigenschaften, Löschen. */
    fun fieldMenu(f: FormField, w: FieldWidget) {
        val s = a.session ?: return
        val m = a.pages.userToScreen(w.page) ?: return
        val pts = floatArrayOf(w.rect[0], w.rect[1], w.rect[2], w.rect[3]); m.mapPoints(pts)
        val r = android.graphics.RectF(min(pts[0], pts[2]), min(pts[1], pts[3]), max(pts[0], pts[2]), max(pts[1], pts[3]))
        a.pages.activeField = f.name; a.pages.invalidate()
        val items = ArrayList<ActionPopup.Item>()
        fun item(label: String, ic: Ic, run: () -> Unit) = items.add(ActionPopup.Item(label, ic) { a.barPage.dismiss(); run() })
        if (f.kind == FieldKind.TEXT) item(tr("Stil"), Ic.PALETTE) { fieldStyle(f) }
        item(tr("Eigenschaften"), Ic.EDIT) { fieldProperties(f) }
        item(tr("Ausfüllen"), Ic.KEYBOARD) { a.pages.activeField = null; a.v4.editField(f, w) }
        item(tr("Löschen"), Ic.TRASH) { deleteField(f) }
        a.barPage.showQuick(items, emptyList(), r)
        lastFieldMenu = f.name
        DebugLog.i("Feld-Schnellmenü: ${f.name} (${s.fields.size} Felder)")
    }
    var lastFieldMenu: String? = null
        private set

    /** Textfarbe, Textgröße, Schriftart eines vorhandenen Textfelds (schreibt /DA, Rückgängig über den Pfeil). */
    fun fieldStyle(f: FormField) {
        val s = a.session ?: return
        val cur = Forms.styleOf(f)
        val col = ui.column()
        var color = cur.third
        var font = cur.first
        val size = ui.edit(open.pdfreader.ultimate.core.PdfShapes.fmt(if (cur.second > 0f) cur.second else 12f), tr("Textgröße (pt)"), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        col.addView(ui.label(tr("Textgröße (pt)"))); col.addView(size)
        col.addView(ui.label(tr("Schriftart")))
        val fg = com.google.android.material.chip.ChipGroup(a).apply { isSingleSelection = true }
        for ((k, lab) in listOf("Sans" to "Sans (Helvetica)", "Serif" to tr("Serif (Times)"), "Mono" to tr("Mono (Courier)")))
            fg.addView(ui.chip(lab, font == k) { font = k })
        col.addView(fg)
        col.addView(ui.label(tr("Textfarbe")))
        val cg = com.google.android.material.chip.ChipGroup(a).apply { isSingleSelection = true }
        for ((c, lab) in listOf(Color.BLACK to tr("Schwarz"), Slots.RED to tr("Rot"), Slots.GREEN to tr("Grün"), Slots.BLUE to tr("Blau")))
            cg.addView(ui.chip(lab, (color and 0xFFFFFF) == (c and 0xFFFFFF)) { color = c })
        col.addView(cg)
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Stil: {1}", f.label.ifBlank { f.name })).setView(col)
            .setNegativeButton(tr("Abbrechen")) { _, _ -> a.pages.activeField = null; a.pages.invalidate() }
            .setPositiveButton(tr("Übernehmen")) { _, _ ->
                val sz = size.text.toString().replace(',', '.').toFloatOrNull()?.coerceIn(4f, 72f) ?: 12f
                a.styles.set(Tool.FIELD_TEXT, a.styles.get(Tool.FIELD_TEXT).copy(font = font, fontSize = sz, textColor = color))
                a.lifecycleScope.launch {
                    s.restructure(tr("Feldstil geändert"), keepUndo = true) { doc -> Forms.setAppearance(doc, f.name, Forms.appearanceString(font, sz, color)) }
                    a.pages.activeField = null
                }
            }.create()
        lastDialog = d; d.show()
    }

    /**
     * Name und „mehrzeilig“ eines Feldes; V40 (PDF 11): bei Auswahllisten auch die Optionen (eine pro Zeile) und
     * „Als Liste statt Dropdown“; bei Optionsfeldern der Gruppenname.
     */
    fun fieldProperties(f: FormField) {
        val s = a.session ?: return
        val col = ui.column()
        val choice = f.kind == FieldKind.COMBO || f.kind == FieldKind.LIST
        val name = ui.edit(f.name, if (f.kind == FieldKind.RADIO) tr("Gruppenname") else tr("Feldname"))
        col.addView(ui.label(if (f.kind == FieldKind.RADIO) tr("Gruppenname (gleicher Name = gleiche Gruppe)") else tr("Feldname"))); col.addView(name)
        val multi = com.google.android.material.materialswitch.MaterialSwitch(a).apply { text = tr("Mehrzeilig"); isChecked = f.multiline }
        if (f.kind == FieldKind.TEXT) col.addView(multi)
        val opts = ui.edit(f.options.joinToString("\n") { it.second }, tr("Eine Option pro Zeile"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply { minLines = 3 }
        val listBox = com.google.android.material.materialswitch.MaterialSwitch(a).apply { text = tr("Als Liste statt Dropdown"); isChecked = f.kind == FieldKind.LIST }
        if (choice) {
            col.addView(ui.label(tr("Optionen"))); col.addView(opts); col.addView(listBox)
            col.addView(TextView(a).apply {
                text = tr("Liste: alle Optionen stehen untereinander im Feld und werden direkt angetippt.\nDropdown: eine Zeile mit ▾ – die Optionen erscheinen erst beim Antippen.")
                textSize = 12.5f; alpha = 0.75f; setPadding(0, ui.dp(4f), 0, 0)
            })
        }
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Eigenschaften")).setView(col)
            .setNegativeButton(tr("Abbrechen")) { _, _ -> a.pages.activeField = null; a.pages.invalidate() }
            .setPositiveButton("OK") { _, _ ->
                val nm = name.text.toString().trim()
                val o = opts.text?.toString().orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                val choiceChanged = choice && (o != f.options.map { it.second } || listBox.isChecked != (f.kind == FieldKind.LIST))
                val rename = nm.takeIf { it.isNotEmpty() && it != f.name }
                val multiChanged = f.kind == FieldKind.TEXT && multi.isChecked != f.multiline
                if (rename == null && !choiceChanged && !multiChanged) { a.pages.activeField = null; a.pages.invalidate(); return@setPositiveButton }
                a.lifecycleScope.launch {
                    s.restructure(if (choiceChanged) tr("Auswahlliste geändert") else tr("Feld geändert"), keepUndo = true) { doc ->
                        if (choiceChanged) Forms.setChoice(doc, f.name, o, listBox.isChecked)
                        Forms.setProperties(doc, f.name, rename, if (f.kind == FieldKind.TEXT) multi.isChecked else null)
                    }
                    a.pages.activeField = null
                    DebugLog.i("Feld-Eigenschaften: ${f.name}${rename?.let { " → $it" } ?: ""}${if (choiceChanged) ", ${o.size} Optionen, ${if (listBox.isChecked) "Liste" else "Dropdown"}" else ""}")
                }
            }.create()
        lastDialog = d; d.show()
    }

    fun deleteField(f: FormField) {
        val s = a.session ?: return
        a.pages.activeField = null
        a.lifecycleScope.launch {
            if (s.restructure(tr("{1} gelöscht", if (f.kind == FieldKind.TEXT) tr("Textfeld") else tr("Formularfeld")), keepUndo = true) { doc -> Forms.removeField(doc, f.name) })
                a.readerNotice(a.pages, tr("Feld „{1}“ gelöscht", f.name), 3500) { setAction(tr("Rückgängig")) { a.undoAny() } }
        }
    }
}
