package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Compress
import open.pdfreader.ultimate.core.FieldKind
import open.pdfreader.ultimate.core.FieldWidget
import open.pdfreader.ultimate.core.FormField
import open.pdfreader.ultimate.core.Forms
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.Fonts
import open.pdfreader.ultimate.io.Library
import open.pdfreader.ultimate.io.SignatureSpec
import open.pdfreader.ultimate.io.StampSpec
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Kleine Bausteine für programmatisch gebaute Dialoge. */
class UiKit(val ctx: Context) {
    val d = ctx.resources.displayMetrics.density
    fun dp(v: Float) = (v * d).toInt()
    fun column(pad: Float = 20f) = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(pad), dp(8f), dp(pad), dp(12f)) }
    fun title(t: String) = TextView(ctx).apply { text = t; setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge); setPadding(0, dp(8f), 0, dp(8f)) }
    fun label(t: String) = TextView(ctx).apply { text = t; setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge); setPadding(0, dp(12f), 0, dp(4f)) }
    fun hint(t: String) = TextView(ctx).apply { text = t; setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall); setPadding(0, dp(4f), 0, dp(4f)) }
    fun button(t: String, outlined: Boolean = true, on: () -> Unit) = MaterialButton(ctx, null,
        if (outlined) com.google.android.material.R.attr.materialButtonOutlinedStyle else com.google.android.material.R.attr.materialButtonStyle).apply { text = t; isAllCaps = false; setOnClickListener { on() } }
    fun row(vararg v: View) = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; for (x in v) addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6f) }) }
    fun edit(t: String = "", hint: String = "", type: Int = InputType.TYPE_CLASS_TEXT) = EditText(ctx).apply { setText(t); this.hint = hint; inputType = type }
    fun scroll(v: View) = ScrollView(ctx).apply { addView(v) }
    fun chip(t: String, checked: Boolean = false, on: () -> Unit) = Chip(ctx).apply { text = t; isCheckable = true; isChecked = checked; setOnClickListener { on() } }
    fun sheet(content: View): BottomSheetDialog = BottomSheetDialog(ctx).apply {
        setContentView(ScrollView(ctx).apply { addView(content) }); behavior.state = BottomSheetBehavior.STATE_EXPANDED; behavior.skipCollapsed = true; show()
    }
}

/** V4-Funktionen des Lesebildschirms: Formulare, Unterschriften, Stempel, Bilder, Schwärzen, Datei, Werkzeugleisten, Tastatur. */
class V4Dialogs(val a: ReaderActivity) {
    val ui = UiKit(a)
    private val anchor: View get() = if (a.pageMode) a.pages else a.reader
    fun snack(t: String, ms: Int = 2500) = Snackbar.make(anchor, t, ms)
    val org = Organizer(a, this)

    // Weiterleitungen an die Seiten-Werkzeuge
    fun organizer() = org.open()
    fun insertPagesDialog() = org.insertDialog()
    fun extractDialog() = org.extractDialog()
    fun splitDialog() = org.splitDialog()
    fun mergeDialog() = org.mergeDialog()
    fun labelsDialog() = org.labelsDialog()
    fun outlineEditor() = org.outlineEditor()
    fun newPdfDialog() = org.newPdfDialog()

    // V38: Weiterleitungen
    fun pageRedactDialog() = a.v38.pageRedactDialog()
    fun linkDialog(sh: Shape, isNew: Boolean) = a.v38.linkDialog(sh, isNew)
    fun followLink(sh: Shape) = a.v38.followLink(sh)
    fun fieldMenu(f: FormField, w: FieldWidget) = a.v38.fieldMenu(f, w)

    fun undoStructure() {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            // V38: Anmerkungen nach dem Umbau (über den Pfeil bereits zurückgenommen) zuerst speichern – sonst verweigert
            // die Wiederherstellung der Sicherung den Schritt
            if (s.hasPending) s.save(force = true)
            if (!s.undoStructure()) snack(tr("Nichts rückgängig zu machen.")).show()
        }
    }

    // ================================================================== Platzieren (Bild, Stempel, Unterschrift, Feld)

    /** Rechteck um einen Punkt (Benutzerraum, y nach oben) mit Breite/Höhe, innerhalb der Seite. */
    private fun boxAt(page: Int, at: FloatArray, w: Float, h: Float): FloatArray {
        val b = a.session!!.pageBoxes[page]
        val x0 = (at[0] - w / 2).coerceIn(b.llx, max(b.llx, b.urx - w)); val y0 = (at[1] - h / 2).coerceIn(b.lly, max(b.lly, b.ury - h))
        return floatArrayOf(x0, y0, x0 + w, y0 + h)
    }

    /** Seitenverhältnis in ein aufgezogenes Rechteck einpassen (zentriert). */
    private fun fit(r: FloatArray, aspect: Float): FloatArray {
        val w = r[2] - r[0]; val h = r[3] - r[1]
        return if (w / h > aspect) { val nw = h * aspect; floatArrayOf(r[0] + (w - nw) / 2, r[1], r[0] + (w + nw) / 2, r[3]) }
        else { val nh = w / aspect; floatArrayOf(r[0], r[1] + (h - nh) / 2, r[2], r[1] + (h + nh) / 2) }
    }

    fun place(tool: Tool, page: Int, rect: FloatArray?, at: FloatArray) {
        val s = a.session ?: return
        val now = System.currentTimeMillis()
        // V38 (Video 2): mit einem Formular-Werkzeug ein vorhandenes Feld antippen → dessen Schnellmenü statt eines neuen Feldes
        if (tool.isFormField && rect == null) s.fieldAt(page, at[0], at[1])?.let { (f, w) -> a.clearPageSelection(); a.v38.selectField(f, w); return }
        when (tool) {
            Tool.IMAGE -> {
                a.imagePicked = { uri ->
                    a.lifecycleScope.launch {
                        val name = withContext(Dispatchers.IO) { try { Library.importImage(a, uri) } catch (e: Exception) { DebugLog.e("Bild", e); null } }
                        if (name == null) { snack(tr("Bild konnte nicht gelesen werden.")).show(); return@launch }
                        val asp = Library.imageAspect(a, name)
                        val r = if (rect != null) fit(rect, asp) else boxAt(page, at, if (asp >= 1f) 200f else 200f * asp, if (asp >= 1f) 200f / asp else 200f)
                        val st = a.styles.get(Tool.IMAGE)
                        val sh = Shape(PageView.newId(), ShapeKind.IMAGE, page, listOf(r), Color.BLACK, opacity = st.opacity, width = 0f,
                            author = a.prefs.author, created = now, modified = now, data = JSONObject().put("img", name).toString())
                        s.addShape(sh); a.selectShape(sh); afterPlace()
                    }
                }
                a.pickImage.launch(arrayOf("image/*"))
            }
            Tool.STAMP -> {
                // V17 (Xodo): gewählter Stempel bleibt in der unteren Leiste; jedes Antippen setzt ihn
                val chosen = selectedStamp
                if (chosen != null) placeStamp(chosen, page, rect, at)
                else a.fillSign.stampPage { spec -> if (a.session === s) { selectedStamp = spec; a.chrome.updateToolOptions(); placeStamp(spec, page, rect, at) } }
            }
            Tool.SIGNATURE -> {
                val selected = selectedSignature
                if (selected != null) placeSignature(selected, page, rect, at)
                else a.fillSign.signatureSheet { spec ->
                    if (a.session === s) {
                        selectedSignature = spec
                        a.chrome.updateToolOptions()
                        placeSignature(spec, page, rect, at)
                    }
                }
            }
            // V38 (Video 2): Textfeld wie Xodo – sofort angelegt, ohne Dialog
            Tool.FIELD_TEXT -> a.v38.createTextField(page, rect ?: boxAt(page, at, 180f, 22f))
            Tool.FIELD_CHECK, Tool.FIELD_RADIO, Tool.FIELD_LIST -> placeFormField(tool, page, rect, at)
            // V38: Anhang (Video 8), Audio aufnehmen (Video 9)
            Tool.ATTACH -> a.v38.placeAttachment(page, at)
            Tool.SOUND -> a.recorder.start(page, at)
            // V49 (Punkte 16, 18)
            Tool.VIDEO_REC, Tool.AUDIO_FILE, Tool.VIDEO_FILE -> a.mediaInsert.place(tool, page, at)
            // V40 (Punkt 10)
            Tool.AUDIO_BTN -> a.v40.placeAudioButton(page, rect, at)
            // V17 (Xodo „Ausfüllen und Unterschreiben“)
            Tool.CHECK, Tool.CROSS, Tool.DOT -> {
                val st = a.styles.get(tool)
                val sz = if (tool == Tool.DOT) 9f else 15f
                val r = rect?.let { val q = min(it[2] - it[0], it[3] - it[1]).coerceAtLeast(6f); floatArrayOf(it[0], it[3] - q, it[0] + q, it[3]) } ?: boxAt(page, at, sz, sz)
                val sh = Shape(PageView.newId(), ShapeKind.STAMP, page, listOf(r), st.color, opacity = st.opacity, width = 1f,
                    author = a.prefs.author, created = now, modified = now, data = JSONObject().put("fill", tool.fillMark).toString())
                s.addShape(sh)
                DebugLog.i("${tool.label} gesetzt S.${page + 1}")
                if (a.prefs.autoSelectAnnot) a.selectShape(sh)
            }
            Tool.COMB -> {
                val st = a.styles.get(tool)
                val h0 = st.fontSize * 1.18f + 6f
                val r = rect ?: floatArrayOf(at[0], at[1] - h0 / 2f, at[0] + 60f, at[1] + h0 / 2f)
                val sh = Shape(PageView.newId(), ShapeKind.FREETEXT, page, listOf(r), st.color, st.fill, st.opacity, st.width,
                    font = st.font, fontSize = st.fontSize, textColor = st.textColor, author = a.prefs.author, created = now, modified = now,
                    data = open.pdfreader.ultimate.core.ShapeData.with("", "spacing" to st.spacing.toDouble()))
                s.addShape(sh)
                a.dialogs.textDialog(sh, true)
                afterPlace()
            }
            Tool.DATE -> pickDate(System.currentTimeMillis()) { ms ->
                val st = a.styles.get(tool)
                val h0 = st.fontSize * 1.18f + 6f
                val r = rect ?: floatArrayOf(at[0], at[1] - h0 / 2f, at[0] + 60f, at[1] + h0 / 2f)
                var sh = Shape(PageView.newId(), ShapeKind.FREETEXT, page, listOf(r), st.color, st.fill, st.opacity, st.width,
                    text = DateFormats.format(st.dateFormat, ms), font = st.font, fontSize = st.fontSize, textColor = st.textColor,
                    author = a.prefs.author, created = now, modified = now,
                    data = open.pdfreader.ultimate.core.ShapeData.with("", "date" to st.dateFormat, "ts" to ms))
                sh = DateFormats.fitBox(a, sh)
                s.addShape(sh); a.selectShape(sh); afterPlace()
            }
            Tool.SIGFIELD -> {
                val r = rect ?: boxAt(page, at, 180f, 50f)
                a.lifecycleScope.launch {
                    var name = ""
                    s.restructure(tr("Unterschriftsfeld erstellt"), keepUndo = true) { doc -> name = Forms.addSignatureField(doc, page, r) }
                    DebugLog.i("Unterschriftsfeld „$name“ S.${page + 1}")
                }
            }
            else -> {}
        }
    }

    /**
     * V40 (Video 1, PDF 11): Kontrollkästchen, Optionsfeld und Auswahlliste entstehen sofort – ohne Namensabfrage
     * (Name automatisch, Auswahlliste ohne Optionen) – und sind gleich ausgewählt: innen ziehen verschiebt, an einem
     * Rand ziehen ändert die Größe. Name, Optionen und „Liste statt Dropdown“ über „Eigenschaften“ (später: lange drücken).
     */
    private fun placeFormField(tool: Tool, page: Int, rect: FloatArray?, at: FloatArray) {
        val s = a.session ?: return
        val kind = when (tool) { Tool.FIELD_CHECK -> FieldKind.CHECK; Tool.FIELD_RADIO -> FieldKind.RADIO; Tool.FIELD_LIST -> FieldKind.COMBO; else -> FieldKind.TEXT }
        val r = when {
            kind == FieldKind.CHECK || kind == FieldKind.RADIO -> rect?.let { val sz = min(it[2] - it[0], it[3] - it[1]).coerceAtLeast(10f); floatArrayOf(it[0], it[3] - sz, it[0] + sz, it[3]) } ?: boxAt(page, at, 14f, 14f)
            kind == FieldKind.COMBO -> rect ?: boxAt(page, at, 150f, 20f)
            else -> rect ?: boxAt(page, at, 180f, 22f)
        }
        val nm = if (kind == FieldKind.RADIO) lastRadioGroup ?: tr("Optionsfeld") else ""
        if (kind == FieldKind.RADIO) lastRadioGroup = nm
        a.lifecycleScope.launch {
            var made = ""
            val ok = s.restructure(tr("{1} erstellt", tool.label), keepUndo = true) { doc -> made = Forms.addField(doc, page, r, kind, nm, emptyList(), false) }
            if (!ok || a.session !== s) return@launch
            DebugLog.i("${tool.label} „$made“ S.${page + 1}")
            val f = s.fields.firstOrNull { it.name == made }
            val w = f?.widgets?.lastOrNull { it.page == page && abs(min(it.rect[0], it.rect[2]) - r[0]) < 0.6f && abs(min(it.rect[1], it.rect[3]) - r[1]) < 0.6f } ?: f?.widgets?.lastOrNull()
            if (f != null && w != null) a.pages.post { a.v38.selectField(f, w) }
            if (!a.prefs.continuousAnnot) { a.activeTool = null; a.buildToolRow(); a.updateUi() }
            a.readerNotice(anchor, tr("{1} erstellt – ziehen verschiebt, Rand ziehen ändert die Größe", tool.label), 2200)
        }
    }
    private var lastRadioGroup: String? = null

    /** V17: Kalender wie Xodo (dunkler Android-Datumsdialog mit „ABBRECHEN“/„OK“). */
    fun pickDate(initial: Long, done: (Long) -> Unit) {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = initial }
        android.app.DatePickerDialog(a, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, y, m, d ->
            val c = java.util.Calendar.getInstance().apply { set(y, m, d, 12, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }
            done(c.timeInMillis)
        }, cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH), cal.get(java.util.Calendar.DAY_OF_MONTH)).apply {
            setButton(android.content.DialogInterface.BUTTON_NEGATIVE, tr("ABBRECHEN"), this)
            setButton(android.content.DialogInterface.BUTTON_POSITIVE, "OK", this)
            datePicker.firstDayOfWeek = java.util.Calendar.MONDAY
        }.show()
    }

    /** V17: Datum einer Datumsanmerkung über den Kalender ändern (Xodo „Bearbeiten“). */
    fun editDate(sh: Shape) {
        val s = a.session ?: return
        val fmt = open.pdfreader.ultimate.core.ShapeData.dateFormat(sh) ?: return
        pickDate(open.pdfreader.ultimate.core.ShapeData.dateMillis(sh).takeIf { it > 0 } ?: System.currentTimeMillis()) { ms ->
            val cur = s.shape(sh.id) ?: return@pickDate
            val n = DateFormats.fitBox(a, cur.copy(text = DateFormats.format(fmt, ms), data = open.pdfreader.ultimate.core.ShapeData.with(cur.data, "ts" to ms)))
            s.updateShape(cur, n); a.selectShape(n)
        }
    }

    private fun afterPlace() { if (!a.prefs.continuousAnnot) { a.activeTool = null; a.buildToolRow(); a.updateUi() } }

    /** V17: gewählter Stempel (Xodo-Leiste) und Stempel setzen. */
    internal var selectedStamp: StampSpec? = null
        private set

    fun openStampTool() = a.fillSign.stampPage { spec -> chooseStamp(spec) }

    /** Stempel wählen und das Stempelwerkzeug aktivieren (nächstes Antippen setzt ihn). */
    fun chooseStamp(spec: StampSpec) {
        selectedStamp = spec
        if (a.activeTool != Tool.STAMP) a.selectTool(Tool.STAMP, announce = true) else a.chrome.updateToolOptions()
    }

    fun placeStamp(spec: StampSpec, page: Int, rect: FloatArray?, at: FloatArray) {
        val s = a.session ?: return
        val now = System.currentTimeMillis()
        if (spec.glyph.isNotEmpty()) {
            val r = rect ?: boxAt(page, at, 30f, 30f)
            val sh = Shape(PageView.newId(), ShapeKind.STAMP, page, listOf(r), spec.color, opacity = a.styles.get(Tool.STAMP).opacity, width = 1f,
                author = a.prefs.author, created = now, modified = now, data = JSONObject().put("fill", spec.glyph).put("stampId", spec.id).toString())
            s.addShape(sh); a.selectShape(sh); afterPlace(); return
        }
        val sub = spec.subResolved(a.prefs.author, now)
        val hgt = if (sub.isBlank()) 34f else 42f
        val wid = spec.previewWidthPt(hgt)
        val r = rect ?: boxAt(page, at, wid, hgt)
        val data = JSONObject().put("title", spec.title).put("subText", sub).put("stampId", spec.id).put("form", spec.form)
        spec.bg?.let { data.put("bg", it) }
        val sh = Shape(PageView.newId(), ShapeKind.STAMP, page, listOf(r), spec.color, opacity = a.styles.get(Tool.STAMP).opacity, width = 1f,
            author = a.prefs.author, created = now, modified = now, data = data.toString())
        s.addShape(sh); a.selectShape(sh); afterPlace()
    }

    fun forgetSignature(id: String) { if (selectedSignature?.id == id) { selectedSignature = null; a.chrome.updateToolOptions() } }

    fun placeSignature(spec: SignatureSpec, page: Int, rect: FloatArray?, at: FloatArray) {
        val s = a.session ?: return
        val now = System.currentTimeMillis()
        val asp = spec.aspect.coerceIn(0.3f, 12f)
        val r = if (rect != null) fit(rect, asp) else boxAt(page, at, 45f * asp, 45f)
        val data = spec.json().apply { remove("id") }.toString()
        val sh = Shape(PageView.newId(), ShapeKind.SIGNATURE, page, listOf(r), spec.color, opacity = 1f, width = spec.width,
            author = a.prefs.author, created = now, modified = now, data = data)
        s.addShape(sh); a.selectShape(sh); afterPlace()
    }

    // ================================================================== Stempel

    /** Stempel wählen (onPick) bzw. verwalten (onPick = null). */
    fun stampSheet(onPick: ((StampSpec) -> Unit)?) {
        val col = ui.column()
        col.addView(ui.title(if (onPick != null) tr("Stempel wählen") else tr("Stempel verwalten")))
        var dlg: BottomSheetDialog? = null
        val grid = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            grid.removeAllViews()
            val custom = Library.customStamps(a)
            if (custom.isNotEmpty()) grid.addView(ui.label(tr("Eigene Stempel (lange drücken: bearbeiten, duplizieren, löschen)")))
            for (st in custom + Library.BUILTIN_STAMPS) {
                if (st === Library.BUILTIN_STAMPS.first()) grid.addView(ui.label(tr("Vorgefertigte Stempel (lange drücken: duplizieren)")))
                val v = StampPreview(a, st, a.prefs.author)
                v.setOnClickListener { if (onPick != null) { dlg?.dismiss(); onPick(st) } else stampActions(st) { fill() } }
                v.setOnLongClickListener { stampActions(st) { fill() }; true }
                grid.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(64f)).apply { bottomMargin = ui.dp(6f) })
            }
        }
        col.addView(ui.button(tr("+ Neuer Stempel"), outlined = false) { stampEditor(null) { fill() } })
        col.addView(grid)
        fill()
        dlg = ui.sheet(col)
    }

    private fun stampActions(st: StampSpec, done: () -> Unit) {
        val items = if (st.builtin) arrayOf(tr("Duplizieren (als eigenen Stempel bearbeiten)")) else arrayOf(tr("Bearbeiten"), tr("Duplizieren"), tr("Löschen"))
        MaterialAlertDialogBuilder(a).setTitle(st.title).setItems(items) { _, w ->
            when (items[w]) {
                tr("Bearbeiten") -> stampEditor(st, done)
                tr("Löschen") -> { Library.deleteStamp(a, st.id); done() }
                else -> { val n = Library.duplicateStamp(a, st); done(); stampEditor(n, done) }
            }
        }.show()
    }

    /** Eigenen Stempel erstellen/bearbeiten. */
    fun stampEditor(st0: StampSpec?, done: () -> Unit) {
        var st = st0 ?: StampSpec(UUID.randomUUID().toString(), tr("GEPRÜFT"), "{datum}", Color.rgb(198, 40, 40))
        val col = ui.column()
        val preview = StampPreview(a, st, a.prefs.author)
        col.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(72f)))
        val title = ui.edit(st.title, tr("Text, z. B. GENEHMIGT"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val sub = ui.edit(st.sub, tr("Zweite Zeile (optional)"))
        col.addView(ui.label(tr("Stempeltext"))); col.addView(title)
        col.addView(ui.label(tr("Zweite Zeile"))); col.addView(sub)
        col.addView(ui.hint(tr("Platzhalter: {datum}, {zeit}, {autor} (Autor aus den Einstellungen)")))
        val colors = ChipGroup(a)
        fun upd() { st = st.copy(title = title.text.toString().trim(), sub = sub.text.toString().trim()); preview.spec = st; preview.invalidate() }
        val palette = listOf(Color.rgb(198, 40, 40), Color.rgb(46, 125, 50), Color.rgb(21, 101, 192), Color.rgb(239, 108, 0), Color.rgb(106, 27, 154), Color.BLACK)
        fun fillColors() {
            colors.removeAllViews()
            for (c in palette) colors.addView(Chip(a).apply {
                text = " "; isCheckable = true; isChecked = (c and 0xFFFFFF) == (st.color and 0xFFFFFF)
                chipBackgroundColor = android.content.res.ColorStateList.valueOf(c)
                setOnClickListener { st = st.copy(color = c); preview.spec = st; preview.invalidate(); fillColors() }
            })
            colors.addView(Chip(a).apply { text = tr("Farbkreis …"); setOnClickListener { ColorWheelDialog.show(a, st.color) { c -> st = st.copy(color = c); preview.spec = st; preview.invalidate(); fillColors() } } })
        }
        fillColors()
        col.addView(ui.label(tr("Farbe"))); col.addView(colors)
        val w = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a1: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a1: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { upd() }
        }
        title.addTextChangedListener(w); sub.addTextChangedListener(w)
        MaterialAlertDialogBuilder(a).setTitle(if (st0 == null) tr("Neuer Stempel") else tr("Stempel bearbeiten")).setView(ui.scroll(col))
            .setPositiveButton(tr("Speichern")) { _, _ -> upd(); if (st.title.isNotBlank()) { Library.putStamp(a, st); done() } }
            .setNegativeButton(tr("Abbrechen"), null).show()
    }

    /** Vorschau eines Stempels. */
    class StampPreview(ctx: Context, var spec: StampSpec, private val author: String) : View(ctx) {
        private val draw = ShapeDraw(ctx)
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val w = min(width.toFloat(), h * 4.2f)
            val r = RectF((width - w) / 2, h * 0.08f, (width + w) / 2, h * 0.92f)
            draw.drawStamp(c, r, spec.title, spec.subResolved(author), spec.color)
        }
    }

    // ================================================================== Unterschriften

    internal var selectedSignature: SignatureSpec? = null
        private set

    fun openSignatureTool() {
        a.fillSign.signatureSheet { spec ->
            selectedSignature = spec
            a.chrome.updateToolOptions()
        }
    }

    /** Unterschrift auswählen oder gespeicherte Vorlagen verwalten. */
    fun signatureSheet(onPick: ((SignatureSpec) -> Unit)?) {
        val col = ui.column(16f)
        col.addView(ui.title(if (onPick != null) tr("Unterschrift auswählen") else tr("Meine Unterschriften")))
        var dlg: BottomSheetDialog? = null
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            list.removeAllViews()
            val sigs = Library.signatures(a)
            if (sigs.isEmpty()) list.addView(ui.hint(tr("Noch keine gespeicherten Unterschriften.")))
            for (spec in sigs) {
                val preview = SignaturePreview(a, spec).apply {
                    contentDescription = tr("Gespeicherte Unterschrift")
                    setOnClickListener { if (onPick != null) { dlg?.dismiss(); onPick(spec) } }
                    setOnLongClickListener {
                        MaterialAlertDialogBuilder(a).setTitle(tr("Unterschrift löschen?")).setNegativeButton(tr("Abbrechen"), null)
                            .setPositiveButton(tr("Löschen")) { _, _ ->
                                Library.deleteSignature(a, spec.id)
                                if (selectedSignature?.id == spec.id) { selectedSignature = null; a.chrome.updateToolOptions() }
                                fill()
                            }.show()
                        true
                    }
                }
                list.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(68f)).apply { bottomMargin = ui.dp(8f) })
            }
        }
        col.addView(list)
        val create = ui.button(tr("Erstellen"), outlined = false) {
            signaturePad { spec, keep ->
                if (keep || onPick == null) Library.addSignature(a, spec)
                fill()
                if (onPick != null) { dlg?.dismiss(); onPick(spec) }
            }
        }
        if (onPick != null) col.addView(ui.row(ui.button(tr("Verwalten")) { dlg?.dismiss(); signatureSheet(null) }, create))
        else col.addView(create)
        fill()
        dlg = ui.sheet(col)
        dlg.behavior.isDraggable = false
    }

    class SignaturePreview(ctx: Context, val spec: SignatureSpec) : View(ctx) {
        private val draw = ShapeDraw(ctx)
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        override fun onDraw(c: Canvas) {
            c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 12f, 12f, bg)
            val h = height * 0.8f; val w = min(width * 0.9f, h * spec.aspect.coerceIn(0.3f, 12f)); val hh = w / spec.aspect.coerceIn(0.3f, 12f)
            draw.drawSignature(c, RectF((width - w) / 2, (height - hh) / 2, (width + w) / 2, (height + hh) / 2), spec.json(), spec.color, spec.width * 2.5f)
        }
    }

    /** Zeichenfläche für die Unterschrift (Finger oder S-Pen). */
    @SuppressLint("ViewConstructor")
    class SignaturePad(ctx: Context) : View(ctx) {
        val strokes = ArrayList<ArrayList<Float>>()
        var color = Color.rgb(13, 71, 161)
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val line = Paint().apply { color = Color.LTGRAY; strokeWidth = 2f }
        private val path = Path()
        override fun onDraw(c: Canvas) {
            c.drawColor(Color.WHITE)
            c.drawLine(width * 0.06f, height * 0.78f, width * 0.94f, height * 0.78f, line)
            p.color = color; p.strokeWidth = 3.2f * resources.displayMetrics.density
            for (st in strokes) {
                if (st.size < 2) continue
                path.reset(); path.moveTo(st[0], st[1])
                if (st.size == 2) path.lineTo(st[0] + 0.5f, st[1])
                var k = 2
                while (k + 1 < st.size) { path.lineTo(st[k], st[k + 1]); k += 2 }
                c.drawPath(path, p)
            }
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> strokes.add(arrayListOf(e.x, e.y))
                MotionEvent.ACTION_MOVE -> strokes.lastOrNull()?.let { s -> for (h in 0 until e.historySize) { s.add(e.getHistoricalX(h)); s.add(e.getHistoricalY(h)) }; s.add(e.x); s.add(e.y) }
            }
            invalidate(); return true
        }

        /** Normierte Unterschrift (Striche 0..1 im Hüllrechteck). */
        fun spec(width: Float): SignatureSpec? {
            if (strokes.isEmpty()) return null
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (s in strokes) for (k in 0 until s.size - 1 step 2) { x0 = min(x0, s[k]); x1 = max(x1, s[k]); y0 = min(y0, s[k + 1]); y1 = max(y1, s[k + 1]) }
            val pad = 6f
            x0 -= pad; y0 -= pad; x1 += pad; y1 += pad
            val w = max(1f, x1 - x0); val h = max(1f, y1 - y0)
            val norm = strokes.map { s -> FloatArray(s.size) { i -> if (i % 2 == 0) (s[i] - x0) / w else (s[i] - y0) / h } }
            return SignatureSpec(UUID.randomUUID().toString(), norm, w, h, color = color, width = width)
        }
    }

    /** Neue Unterschrift: zeichnen (Finger/S-Pen) oder über die Tastatur tippen. */
    fun signaturePad(done: (SignatureSpec, Boolean) -> Unit) {
        val col = ui.column(12f)
        val tabs = TabLayout(a)
        tabs.addTab(tabs.newTab().setText(tr("Zeichnen")))
        tabs.addTab(tabs.newTab().setText(tr("Tippen")))
        tabs.addTab(tabs.newTab().setText(tr("Bild")))
        col.addView(tabs)
        val frame = FrameLayout(a)
        val pad = SignaturePad(a)
        val drawBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        drawBox.addView(pad, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(200f)))
        val typed = ui.edit(a.prefs.author, "Name")
        var font = "Serif kursiv"
        var color = Color.rgb(13, 71, 161)
        val typeBox = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val prev = object : View(a) {
            val draw = ShapeDraw(a)
            override fun onDraw(c: Canvas) {
                c.drawColor(Color.WHITE)
                draw.drawSignature(c, RectF(width * 0.05f, height * 0.1f, width * 0.95f, height * 0.9f), JSONObject().put("text", typed.text.toString()).put("font", font), color, 1.6f)
            }
        }
        typeBox.addView(typed)
        val fonts = ChipGroup(a).apply { isSingleSelection = true }
        for (n in listOf("Serif kursiv", "Sans kursiv", "Serif") + Fonts.names(a).filter { it !in Fonts.BUILTIN }) fonts.addView(ui.chip(n.removeSuffix(".ttf").removeSuffix(".otf"), n == font) { font = n; prev.invalidate() })
        typeBox.addView(ui.hint(tr("Schrift (eigene Handschrift-Schriften als TTF/OTF über das Stil-Blatt des Textfelds hinzufügen):")))
        typeBox.addView(fonts)
        typeBox.addView(prev, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(110f)))
        typed.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a1: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a1: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { prev.invalidate() }
        })
        var imageName: String? = null
        val imported = android.widget.ImageView(a).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
            contentDescription = tr("Vorschau der importierten Unterschrift")
        }
        val imageBox = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(imported, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(200f)))
            addView(ui.button(tr("Bilddatei wählen")) {
                a.imagePicked = { uri ->
                    a.lifecycleScope.launch {
                        val name = withContext(Dispatchers.IO) { runCatching { Library.importImage(a, uri) }.getOrNull() }
                        if (name == null) snack(tr("Bild konnte nicht gelesen werden.")).show()
                        else {
                            imageName = name
                            imported.setImageBitmap(Library.image(a, name))
                        }
                    }
                }
                a.pickImage.launch(arrayOf("image/*"))
            })
        }
        frame.addView(drawBox); frame.addView(typeBox); frame.addView(imageBox)
        col.addView(frame)
        val colors = ChipGroup(a).apply { isSingleSelection = true }
        for ((n, c) in listOf(tr("Blau") to Color.rgb(13, 71, 161), tr("Schwarz") to Color.BLACK, tr("Dunkelblau") to Color.rgb(26, 35, 126))) colors.addView(ui.chip(n, c == color) { color = c; pad.color = c; pad.invalidate(); prev.invalidate() })
        col.addView(colors)
        val keep = CheckBox(a).apply { text = tr("Signatur speichern"); isChecked = true }
        col.addView(ui.row(ui.button(tr("Löschen")) {
            when (tabs.selectedTabPosition) {
                0 -> { pad.strokes.clear(); pad.invalidate() }
                1 -> typed.text?.clear()
                2 -> { imageName = null; imported.setImageDrawable(null) }
            }
        }))
        col.addView(keep)
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) {
                drawBox.visibility = if (t.position == 0) View.VISIBLE else View.GONE
                typeBox.visibility = if (t.position == 1) View.VISIBLE else View.GONE
                imageBox.visibility = if (t.position == 2) View.VISIBLE else View.GONE
                colors.visibility = if (t.position == 2) View.GONE else View.VISIBLE
            }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {}
        })
        val dialog = AppCompatDialog(a, R.style.Theme_PdfReader)
        val top = Xo.TopBar(a).apply { title.text = tr("Signatur erstellen"); nav.setOnClickListener { dialog.dismiss() } }
        top.textAction(tr("Fertig")) {
            val spec = when (tabs.selectedTabPosition) {
                0 -> pad.spec(1.6f)
                1 -> typed.text.toString().trim().takeIf { it.isNotEmpty() }?.let { text ->
                    val paint = android.text.TextPaint().apply { textSize = 100f; typeface = Fonts.typeface(a, font) }
                    SignatureSpec(UUID.randomUUID().toString(), emptyList(), paint.measureText(text) * 1.05f, 120f, text, font, color)
                }
                else -> imageName?.let { name ->
                    Library.image(a, name)?.let { b -> SignatureSpec(UUID.randomUUID().toString(), emptyList(), b.width.toFloat(), b.height.toFloat(), image = name) }
                }
            }
            if (spec == null) Toast.makeText(a, tr("Bitte zuerst unterschreiben oder ein Bild auswählen."), Toast.LENGTH_SHORT).show()
            else { dialog.dismiss(); done(spec, keep.isChecked) }
        }
        dialog.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Xo.BG)
            addView(top)
            addView(ui.scroll(col), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.show()
    }

    // ================================================================== Formulare

    fun editField(f: FormField, w: FieldWidget, at: FloatArray? = null) {
        val s = a.session ?: return
        a.pages.activeField = f.name
        when (f.kind) {
            FieldKind.CHECK -> { s.setField(f, if (s.fieldValue(f) == "Off" || s.fieldValue(f).isEmpty()) (w.onValue ?: "Yes") else "Off"); a.pages.activeField = null }
            FieldKind.RADIO -> { s.setField(f, w.onValue ?: "Off"); a.pages.activeField = null }
            // V40 (PDF 11): Auswahlliste ohne Optionen – gleich zu den Eigenschaften
            FieldKind.COMBO, FieldKind.LIST -> if (f.options.isEmpty() && !f.editable) {
                MaterialAlertDialogBuilder(a).setTitle(f.label.ifBlank { f.name })
                    .setMessage(tr("Diese Auswahlliste hat noch keine Optionen. Optionen eintragen? (Später: Feld lange drücken → „Eigenschaften“.)"))
                    .setPositiveButton(tr("Optionen eintragen")) { _, _ -> a.v38.fieldProperties(f) }
                    .setNegativeButton(tr("Abbrechen")) { _, _ -> a.pages.activeField = null; a.pages.invalidate() }
                    .setOnCancelListener { a.pages.activeField = null; a.pages.invalidate() }.show()
            } else if (f.kind == FieldKind.LIST && at != null) {
                // V40: Liste – die angetippte Zeile wird gewählt (erneut antippen hebt die Auswahl auf)
                val i = ShapeDraw.listRowAt(f, w, at[1])
                val opt = f.options.getOrNull(i)
                if (opt != null) s.setField(f, if (s.fieldValue(f) == opt.first) "" else opt.first)
                a.pages.activeField = null
            } else {
                val labels = f.options.map { it.second }.toMutableList()
                if (f.editable) labels.add(tr("Eigener Wert …"))
                val cur = f.options.indexOfFirst { it.first == s.fieldValue(f) }
                MaterialAlertDialogBuilder(a).setTitle(f.label.ifBlank { f.name }).setSingleChoiceItems(labels.toTypedArray(), cur) { dlg, i ->
                    dlg.dismiss()
                    if (i < f.options.size) { s.setField(f, f.options[i].first); a.pages.activeField = null } else textFieldDialog(f)
                }.setOnCancelListener { a.pages.activeField = null }.show()
            }
            FieldKind.SIGNATURE -> signatureSheet { spec -> a.pages.activeField = null; placeSignature(spec, w.page, w.rect, floatArrayOf((w.rect[0] + w.rect[2]) / 2, (w.rect[1] + w.rect[3]) / 2)) }
            // V38 (Video 2): Textfeld direkt im Feld ausfüllen (Tastatur, woanders tippen speichert)
            FieldKind.TEXT -> if (!a.inlineField.start(f, w)) textFieldDialog(f)
            FieldKind.BUTTON -> a.pages.activeField = null
        }
    }

    private fun textFieldDialog(f: FormField) {
        val s = a.session ?: return
        val et = ui.edit(s.fieldValue(f), "", InputType.TYPE_CLASS_TEXT or (if (f.multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0) or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        if (f.maxLen > 0) et.filters = arrayOf(android.text.InputFilter.LengthFilter(f.maxLen))
        val box = FrameLayout(a).apply { setPadding(ui.dp(20f), ui.dp(8f), ui.dp(20f), 0); addView(et) }
        val dlg = MaterialAlertDialogBuilder(a).setTitle(f.label.ifBlank { f.name }).setView(box)
            .setPositiveButton("OK") { _, _ -> s.setField(f, et.text.toString()); a.pages.activeField = null }
            .setNeutralButton(tr("Weiter ›")) { _, _ -> s.setField(f, et.text.toString()); nextField(f) }
            .setNegativeButton(tr("Abbrechen")) { _, _ -> a.pages.activeField = null }
            .setOnCancelListener { a.pages.activeField = null }
            .create()
        dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        et.requestFocus(); et.setSelection(et.text.length)
    }

    /** Nächstes ausfüllbares Feld (Seitenreihenfolge, oben nach unten). */
    fun nextField(cur: FormField?) {
        val s = a.session ?: return
        val order = s.fields.filter { it.fillable && it.kind != FieldKind.SIGNATURE }.flatMap { f -> f.widgets.take(1).map { f to it } }
            .sortedWith(compareBy({ it.second.page }, { -max(it.second.rect[1], it.second.rect[3]) }, { it.second.rect[0] }))
        if (order.isEmpty()) { snack(tr("Dieses Dokument hat keine ausfüllbaren Felder.")).show(); a.pages.activeField = null; return }
        val i = order.indexOfFirst { it.first.name == cur?.name }
        val (f, w) = order[(i + 1).mod(order.size)]
        if (!a.pageMode) a.setPageMode(true)
        a.pages.scrollToUser(w.page, w.rect[0], max(w.rect[1], w.rect[3]))
        a.pages.post { editField(f, w) }
    }

    fun flattenFormsDialog() {
        val s = a.session ?: return
        if (s.fields.isEmpty()) { snack(tr("Keine Formularfelder vorhanden.")).show(); return }
        MaterialAlertDialogBuilder(a).setTitle(tr("Formularfelder fixieren?"))
            .setMessage(tr("Die {1} Formularfelder werden mit ihren aktuellen Werten fest in die Seiten eingebettet und sind danach nicht mehr ausfüllbar. Die Änderung wird in die PDF geschrieben (Rückgängig über ⋮ möglich, solange die Datei geöffnet ist).", s.fields.size))
            .setPositiveButton(tr("Fixieren")) { _, _ -> a.lifecycleScope.launch { s.restructure(tr("Formular fixiert")) { doc -> Forms.flatten(doc) { DebugLog.i(it) } } } }
            .setNegativeButton(tr("Abbrechen"), null).show()
    }

    // ================================================================== Schwärzen

    /** Ausgewählten Text zum Schwärzen vormerken (je Seite eine Schwärzung aus den Zeilenrechtecken). */
    fun redactText(sp: Span) {
        val s = a.session ?: return
        val st = a.styles.get(Tool.REDACT)
        val now = System.currentTimeMillis()
        val shapes = Geometry.quads(s.rd, sp.start, sp.end).map { (page, quads) ->
            val rects = quads.map { Geometry.bounds(listOf(it)) }
            Shape(PageView.newId(), ShapeKind.REDACT, page, rects, Color.BLACK, st.fill ?: Color.BLACK, 1f, 0f,
                textColor = st.textColor, author = a.prefs.author, created = now, modified = now)
        }
        if (shapes.isEmpty()) return
        s.beginGroup()
        shapes.forEach(s::addShape)
        s.endGroup()
        a.showPendingRedactions(sp, shapes)
    }

    fun redactApplyDialog(ids: Set<String>? = null) {
        val s = a.session ?: return
        val n = s.shapes.count { it.kind == ShapeKind.REDACT && (ids == null || it.id in ids) }
        if (n == 0) { snack(tr("Keine Schwärzungen vorgemerkt. Werkzeug „Schwärzen“ oder Text auswählen → „Schwärzen“."), 4000).show(); return }
        MaterialAlertDialogBuilder(a).setTitle(if (n == 1) tr("Redaktion anwenden?") else tr("{1} Schwärzungen dauerhaft anwenden?", n))
            .setMessage(tr("Text, Bildpunkte und Anmerkungen unter den Flächen werden endgültig aus der PDF entfernt und die Flächen gefüllt (ggf. mit Ersatztext). Das lässt sich nicht rückgängig machen; App-Sicherungen dieser Datei mit dem alten Inhalt werden gelöscht.\n\nTipp: vorher „Kopie speichern unter …“, falls das Original erhalten bleiben soll."))
            .setPositiveButton(tr("Anwenden")) { _, _ ->
                a.lifecycleScope.launch {
                    val r = s.applyRedactions(ids)
                    if (r != null) snack(tr("Geschwärzt: {1} Zeichen, {2} Bild(er), {3} Anmerkung(en)", r.glyphs, r.images + r.inlineImages, r.annots), 6000).show()
                    else snack(tr("Schwärzung konnte nicht sicher angewendet werden."), 6000).show()
                }
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    // ================================================================== Datei: Teilen, Drucken, Kopie

    private suspend fun snapshotFile(): File? {
        val s = a.session ?: return null
        val dir = File(a.cacheDir, "teilen").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        return try { s.snapshot(File(dir, s.source.name.let { if (it.lowercase().endsWith(".pdf")) it else "$it.pdf" })) } catch (e: Exception) { DebugLog.e("Schnappschuss", e); null }
    }

    fun share() {
        a.lifecycleScope.launch {
            val f = snapshotFile() ?: return@launch
            val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
            a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("PDF teilen")))
        }
    }

    /** V23 (PDF 9): PDF in einem neuen ChatGPT-Chat mit dem Übersetzungsauftrag öffnen („Zu GPT mit Übersetzungsbefehl“).
     *  V24 (Punkt 3): [prompt] = null → „Mit GPT teilen“, nur die Datei, kein Text im Chat. */
    fun shareGpt(prompt: String? = TextActions.PROMPT_SHARE, app: TextActions.AiApp = TextActions.AiApp.CHATGPT_APP) {
        a.lifecycleScope.launch {
            val f = snapshotFile() ?: return@launch
            TextActions.sendToAi(a, FileProvider.getUriForFile(a, "${a.packageName}.files", f), f.name, prompt, app)
        }
    }

    fun print() {
        a.lifecycleScope.launch {
            val f = snapshotFile() ?: return@launch
            printFile(a, f, a.session?.source?.baseName ?: "PDF")
        }
    }

    fun saveCopy() {
        val s = a.session ?: return
        a.createDocument(tr("{1}_Kopie.pdf", s.source.baseName)) { uri ->
            a.lifecycleScope.launch {
                val f = snapshotFile() ?: return@launch
                withContext(Dispatchers.IO) { a.contentResolver.openOutputStream(uri, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } } }
                val src = withContext(Dispatchers.IO) { DocSource.from(a, uri) }
                FileStore.addProcessed(a, src, tr("Kopie"))
                snack(tr("Kopie gespeichert: {1}", src.name), 6000).setAction(tr("Öffnen")) { a.lifecycleScope.launch { a.openDoc(src) } }.show()
            }
        }
    }

    // ================================================================== V14: Export-Varianten wie Xodo

    /** Schnappschuss laden, umwandeln und als neue PDF speichern. */
    private fun copyVariant(suffix: String, what: String, transform: (com.tom_roush.pdfbox.pdmodel.PDDocument) -> String?) {
        val s = a.session ?: return
        a.createDocument("${s.source.baseName}_$suffix.pdf") { uri ->
            a.lifecycleScope.launch {
                val bar = snack(tr("{1} wird erstellt …", what), Snackbar.LENGTH_INDEFINITE).also { it.show() }
                try {
                    val f = snapshotFile() ?: throw IllegalStateException(tr("Kein Schnappschuss"))
                    val info = withContext(Dispatchers.IO) {
                        com.tom_roush.pdfbox.pdmodel.PDDocument.load(f, s.password ?: "").use { doc ->
                            val msg = transform(doc)
                            a.contentResolver.openOutputStream(uri, "wt")!!.use { o -> doc.save(o) }
                            msg
                        }
                    }
                    bar.dismiss()
                    val src = withContext(Dispatchers.IO) { DocSource.from(a, uri) }
                    FileStore.addProcessed(a, src, what)
                    DebugLog.i("$what: ${src.name} ${info ?: ""}")
                    snack(listOfNotNull(tr("{1} gespeichert: {2}", what, src.name), info).joinToString(" – "), 7000).setAction(tr("Öffnen")) { a.lifecycleScope.launch { a.openDoc(src) } }.show()
                } catch (e: Exception) {
                    bar.dismiss(); DebugLog.e(what, e)
                    MaterialAlertDialogBuilder(a).setTitle(tr("{1} fehlgeschlagen", what)).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                }
            }
        }
    }

    /** Nur Seiten mit Anmerkungen (Exportiere annotierte Seiten). */
    fun exportAnnotatedPages() {
        val s = a.session ?: return
        if (!s.reflowReady && s.unmappedAnnots > 0) { a.needReflow { exportAnnotatedPages() }; return }
        if (s.marks.isEmpty() && s.shapes.isEmpty()) { snack(tr("Keine Anmerkungen vorhanden.")).show(); return }
        copyVariant("annotiert", tr("Annotierte Seiten")) { doc ->
            var removed = 0
            for (i in doc.numberOfPages - 1 downTo 0) {
                val annotated = try { doc.getPage(i).annotations.any { it.subtype != "Link" && it.subtype != "Widget" && it.subtype != "Popup" } } catch (_: Exception) { true }
                if (!annotated) { doc.removePage(i); removed++ }
            }
            if (doc.numberOfPages == 0) throw IllegalStateException(tr("Keine Seite mit Anmerkungen gefunden."))
            tr("{1} Seite(n)", doc.numberOfPages)
        }
    }

    /** Kopie mit reduzierter Dateigröße: Bilder verkleinern und als JPEG neu komprimieren. */
    fun reducedCopy() {
        val levels = arrayOf(tr("Hoch (150 dpi, gute Qualität)"), tr("Mittel (110 dpi)"), tr("Stark (72 dpi, kleinste Datei)"))
        var pick = 1
        MaterialAlertDialogBuilder(a).setTitle(tr("Kopie mit reduzierter Dateigröße"))
            .setSingleChoiceItems(levels, pick) { _, i -> pick = i }
            .setPositiveButton(tr("Erstellen")) { _, _ ->
                val (dpi, q) = when (pick) { 0 -> 150f to 0.8f; 2 -> 72f to 0.55f; else -> 110f to 0.68f }
                copyVariant("reduziert", tr("Reduzierte Kopie")) { doc -> tr("{1} Bild(er) verkleinert", Compress.images(doc, dpi, q)) }
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    /** Dauerhaft beschnittene Kopie: Zuschnitt (CropBox) wird zur Seitengröße. */
    fun croppedCopy() = copyVariant("beschnitten", tr("Beschnittene Kopie")) { doc ->
        var n = 0
        for (p in doc.pages) {
            val c = p.cropBox; val m = p.mediaBox
            if (c.lowerLeftX != m.lowerLeftX || c.lowerLeftY != m.lowerLeftY || c.upperRightX != m.upperRightX || c.upperRightY != m.upperRightY) n++
            val r = com.tom_roush.pdfbox.pdmodel.common.PDRectangle(c.lowerLeftX, c.lowerLeftY, c.width, c.height)
            p.mediaBox = r; p.cropBox = r; p.bleedBox = r; p.trimBox = r; p.artBox = r
        }
        if (n == 0) tr("keine Seite war zugeschnitten") else tr("{1} Seite(n) beschnitten", n)
    }

    /** Passwortgeschützte Kopie (AES-128). */
    fun passwordCopy() {
        val col = ui.column()
        val pw1 = ui.edit("", tr("Passwort"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val pw2 = ui.edit("", tr("Passwort wiederholen"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        col.addView(pw1); col.addView(pw2)
        col.addView(ui.hint(tr("Die Kopie lässt sich nur mit diesem Passwort öffnen. Das Original bleibt unverändert.")))
        val dlg = MaterialAlertDialogBuilder(a).setTitle(tr("Passwortgeschützte Kopie")).setView(col)
            .setPositiveButton(tr("Erstellen"), null).setNegativeButton(tr("Abbrechen"), null).show()
        dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val p = pw1.text.toString()
            when {
                p.length < 4 -> pw1.error = tr("Mindestens 4 Zeichen")
                p != pw2.text.toString() -> pw2.error = tr("Passwörter stimmen nicht überein")
                else -> {
                    dlg.dismiss()
                    copyVariant(tr("geschützt"), tr("Passwortgeschützte Kopie")) { doc ->
                        val ap = com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission()
                        val pol = com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy(p, p, ap)
                        pol.encryptionKeyLength = 128
                        doc.isAllSecurityToBeRemoved = false
                        doc.protect(pol)
                        null
                    }
                }
            }
        }
    }

    /** Verknüpfung zur geöffneten PDF auf dem Startbildschirm. */
    fun addHomeShortcut() {
        val s = a.session ?: return
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(a)) { snack(tr("Der Startbildschirm unterstützt keine Verknüpfungen.")).show(); return }
        a.lifecycleScope.launch {
            val icon = withContext(Dispatchers.IO) { try { Thumbs.firstPage(a, s.source.path?.let { File(it) }?.takeIf { it.canRead() }, s.source.uri, 192) } catch (_: Throwable) { null } }
            val intent = Intent(a, PdfOpenActivity::class.java).setAction(Intent.ACTION_VIEW).setData(s.source.uri)
                .putExtra(PdfOpenActivity.EXTRA_PATH, s.source.path)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val info = androidx.core.content.pm.ShortcutInfoCompat.Builder(a, "pdf:" + (s.source.path ?: s.source.uri.toString()).hashCode())
                .setShortLabel(s.source.baseName.take(24)).setLongLabel(s.source.baseName)
                .setIcon(if (icon != null) androidx.core.graphics.drawable.IconCompat.createWithAdaptiveBitmap(squareIcon(icon)) else androidx.core.graphics.drawable.IconCompat.createWithResource(a, R.mipmap.ic_launcher))
                .setIntent(intent).build()
            val ok = androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(a, info, null)
            if (!ok) snack(tr("Verknüpfung konnte nicht angelegt werden.")).show()
        }
    }

    private fun squareIcon(b: android.graphics.Bitmap): android.graphics.Bitmap {
        val n = 216
        val out = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out); c.drawColor(Xo.SURFACE)
        val inner = 132f
        val sc = min(inner / b.width, inner / b.height)
        val w = b.width * sc; val h = b.height * sc
        c.drawBitmap(b, null, android.graphics.RectF((n - w) / 2, (n - h) / 2, (n + w) / 2, (n + h) / 2), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        return out
    }

    // ================================================================== Werkzeugleisten

    /** V20: Liste der Werkzeugleisten – steht jetzt in den App-Einstellungen (siehe [ToolbarSettings]). */
    fun toolbarEditor() = ToolbarSettings.show(a) { a.buildToolRow() }

    /** V18: Werkzeugleiste bearbeiten wie Xodo (siehe [ToolbarEditor]). */
    fun editToolbar(t: Toolbar, done: () -> Unit = { a.buildToolRow() }) {
        if (t.name == Toolbars.EXPLAIN) return   // V37: „Erklärung“ ist nur zur Information
        ToolbarEditor(a, t) { done(); a.buildToolRow() }.show()
    }

    // ================================================================== Tastatur

    val shortcuts get() = ToolbarSettings.shortcuts

    /** V20: Übersicht steht jetzt in den App-Einstellungen; Strg + / zeigt sie weiterhin im Leser. */
    fun shortcutsHelp() = ToolbarSettings.showShortcuts(a)

    /** Tastaturkürzel (Hardware-Tastatur, z. B. Book Cover Keyboard). true = verarbeitet. */
    fun key(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val s = a.session ?: return false
        val ctrl = e.isCtrlPressed; val shift = e.isShiftPressed
        val typing = a.currentFocus is EditText
        if (typing && !ctrl && e.keyCode != KeyEvent.KEYCODE_ESCAPE) return false
        fun tool(t: Tool) { if (!a.pageMode && t.pageOnly) a.setPageMode(true); a.selectTool(t, announce = false) }
        when (e.keyCode) {
            KeyEvent.KEYCODE_F -> if (ctrl) { a.openSearch(); return true }
            KeyEvent.KEYCODE_F3 -> { if (a.hits.isNotEmpty()) a.stepHit(if (shift) -1 else 1); return true }
            KeyEvent.KEYCODE_G -> if (ctrl) { if (a.hits.isNotEmpty()) a.stepHit(if (shift) -1 else 1); return true }
            KeyEvent.KEYCODE_Z -> if (ctrl) { if (shift) s.redo() else s.undo(); return true }
            KeyEvent.KEYCODE_Y -> if (ctrl) { s.redo(); return true }
            KeyEvent.KEYCODE_S -> if (ctrl) { a.lifecycleScope.launch { if (s.save(force = true)) a.readerNotice(anchor, tr("Gespeichert")) }; return true }
            KeyEvent.KEYCODE_P -> if (ctrl) { print(); return true }
            KeyEvent.KEYCODE_O -> if (ctrl) { a.openPdfPicker(); return true }
            KeyEvent.KEYCODE_W -> if (ctrl) { a.closeDoc(s); return true }
            KeyEvent.KEYCODE_TAB -> if (ctrl && a.docs.size > 1) { val i = a.docs.indexOf(s); a.activate(a.docs[(i + if (shift) -1 else 1).mod(a.docs.size)]); return true }
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> if (ctrl) { if (a.pageMode) a.pages.zoomBy(1.25f) else a.onPinch(1.1f, true); return true }
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> if (ctrl) { if (a.pageMode) a.pages.zoomBy(0.8f) else a.onPinch(1 / 1.1f, true); return true }
            KeyEvent.KEYCODE_0 -> if (ctrl) { if (a.pageMode) a.pages.resetZoom(); return true }
            KeyEvent.KEYCODE_L -> if (ctrl) { a.dialogs.gotoDialog(); return true }
            KeyEvent.KEYCODE_M -> if (ctrl) { a.setPageMode(!a.pageMode); return true }
            KeyEvent.KEYCODE_B -> if (ctrl) { a.dialogs.addBookmark(); return true }
            KeyEvent.KEYCODE_E -> if (ctrl) { a.toggleToolBar(); return true }
            KeyEvent.KEYCODE_SLASH -> if (ctrl) { shortcutsHelp(); return true }
            KeyEvent.KEYCODE_C -> if (ctrl) { a.copySelection(); return true }
            KeyEvent.KEYCODE_V -> if (ctrl) { a.pasteShape(); return true }
            KeyEvent.KEYCODE_F11 -> { a.setFullscreen(true); return true }
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE -> { a.pageStep(if (shift && e.keyCode == KeyEvent.KEYCODE_SPACE) -1 else 1); return true }
            KeyEvent.KEYCODE_PAGE_UP -> { a.pageStep(-1); return true }
            KeyEvent.KEYCODE_MOVE_HOME -> { a.goToPage(0); return true }
            KeyEvent.KEYCODE_MOVE_END -> { a.goToPage((if (a.pageMode) a.pages.pageCount else s.rd.pageCount) - 1); return true }
            KeyEvent.KEYCODE_ESCAPE -> { a.clearAllSelections(); if (a.activeTool != null) { a.activeTool = null; a.buildToolRow(); a.updateUi() }; return true }
            KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_DEL -> { if (!typing) { a.deleteSelection(); return true } }
        }
        if (!ctrl && !e.isAltPressed) when (e.keyCode) {
            KeyEvent.KEYCODE_H -> { tool(Tool.HIGHLIGHT); return true }
            KeyEvent.KEYCODE_U -> { tool(Tool.UNDERLINE); return true }
            KeyEvent.KEYCODE_S -> { tool(Tool.STRIKEOUT); return true }
            KeyEvent.KEYCODE_Q -> { tool(Tool.SQUIGGLY); return true }
            KeyEvent.KEYCODE_P -> { tool(Tool.PEN); return true }
            KeyEvent.KEYCODE_M -> { tool(Tool.MARKER); return true }
            KeyEvent.KEYCODE_E -> { tool(Tool.ERASER); return true }
            KeyEvent.KEYCODE_R -> { tool(Tool.RECT); return true }
            KeyEvent.KEYCODE_O -> { tool(Tool.ELLIPSE); return true }
            KeyEvent.KEYCODE_L -> { tool(Tool.LINE); return true }
            KeyEvent.KEYCODE_A -> { tool(Tool.ARROW); return true }
            KeyEvent.KEYCODE_T -> { tool(Tool.TEXT); return true }
            KeyEvent.KEYCODE_N -> { tool(Tool.NOTE); return true }
            KeyEvent.KEYCODE_I -> { tool(Tool.IMAGE); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT -> if (a.pageMode && !a.pages.cfg.continuous) { a.pageStep(1); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT -> if (a.pageMode && !a.pages.cfg.continuous) { a.pageStep(-1); return true }
        }
        return false
    }

    companion object {
        /** PDF-Datei über das Android-Drucksystem drucken (lokale/Netzwerk-Drucker je nach installiertem Druckdienst). */
        fun printFile(ctx: Context, f: File, name: String) {
            val pm = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
            pm.print(name, object : PrintDocumentAdapter() {
                override fun onLayout(old: PrintAttributes?, new: PrintAttributes?, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
                    if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
                    cb.onLayoutFinished(PrintDocumentInfo.Builder("$name.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
                }
                override fun onWrite(pages: Array<out PageRange>?, dest: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
                    try {
                        f.inputStream().use { i -> FileOutputStream(dest.fileDescriptor).use { o -> i.copyTo(o) } }
                        cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    } catch (e: Exception) { cb.onWriteFailed(e.message) }
                }
            }, PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4).build())
        }
    }

    @Suppress("unused") private fun unused(b: Button?, j: JSONArray?, u: Uri?) = Unit
}
