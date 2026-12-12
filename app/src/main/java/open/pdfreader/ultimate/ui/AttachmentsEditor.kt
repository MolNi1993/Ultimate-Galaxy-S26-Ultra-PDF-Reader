package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Dialog
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.Attachments
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import java.io.File

/**
 * V39 (PDF 4): Reiter „Anhänge“ › „Bearbeiten“ – wie die Gliederung: Mehrfachauswahl, mehrere löschen, verschieben
 * (↑ ↓ oder am Griff ziehen), sortieren, hinzufügen, umbenennen, Beschreibung. „Fertig“ schreibt alles in einem Schritt
 * in die PDF (Rückgängig über den Pfeil). Anhänge auf Seiten (Büroklammer, Ton) stehen unten und bleiben an ihrer Stelle.
 */
class AttachmentsEditor(private val a: ReaderActivity) {

    /** Zeile: vorhandener Anhang oder neue Datei. */
    class Row(val item: Attachments.Item?, val file: File?, var name: String, var desc: String, val mime: String, val size: Long, val page: Int) {
        val key: Any get() = item?.id ?: file!!
        val movable get() = page < 0
        val ext get() = name.substringAfterLast('.', "").lowercase()
    }

    val rows = ArrayList<Row>()
    val selected = HashSet<Any>()
    var dialog: Dialog? = null
        private set
    private var original: List<Pair<Any, String>> = emptyList()
    private var session: DocSession? = null
    private var list: RecyclerView? = null
    private var bar: LinearLayout? = null
    private var title: TextView? = null
    private var onDone: () -> Unit = {}
    /** Ergebnis des letzten „Fertig“ (gelöscht, neu, geändert) – für Tests. */
    var lastResult: Triple<Int, Int, Int>? = null
        private set

    fun open(s: DocSession, done: () -> Unit = {}) {
        session = s; onDone = done
        a.lifecycleScope.launch {
            val items = s.attachments()
            rows.clear(); selected.clear()
            rows.addAll(items.filter { it.page < 0 }.map { Row(it, null, it.name, it.desc, it.mimeType, it.size, -1) })
            rows.addAll(items.filter { it.page >= 0 }.sortedBy { it.page }.map { Row(it, null, it.name, it.desc, it.mimeType, it.size, it.page) })
            original = rows.map { it.key to "${it.name}|${it.desc}" }
            show()
        }
    }

    private fun dp(v: Float) = (v * a.resources.displayMetrics.density).toInt()

    private fun show() {
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG) }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8f), dp(8f), dp(8f), dp(4f)) }
        head.addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 24f), tr("Abbrechen"), 44f) { cancel() })
        title = TextView(a).apply { textSize = 20f; setTextColor(Xo.TEXT); typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(dp(8f), 0, 0, 0) }
        head.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(a).apply {
            text = tr("Fertig"); textSize = 16f; setTextColor(Xo.ACCENT); setPadding(dp(12f), dp(8f), dp(12f), dp(8f)); contentDescription = tr("Fertig")
            setOnClickListener { apply() }
        })
        root.addView(head)
        val b = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8f), 0, dp(8f), dp(4f)) }
        bar = b
        root.addView(HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false; addView(b) })
        val rv = RecyclerView(a).apply { layoutManager = LinearLayoutManager(a) }
        list = rv
        rv.adapter = Adapter()
        touch.attachToRecyclerView(rv)
        root.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Xo.text(a, tr("Reihenfolge gilt für die Anhänge des Dokuments; Anhänge auf Seiten bleiben an ihrer Stelle. Änderungen werden erst mit „Fertig“ gespeichert."), 12.5f, Xo.TEXT2, lines = 3)
            .apply { setPadding(dp(18f), dp(4f), dp(18f), dp(12f)) })
        d.setContentView(root)
        d.setOnKeyListener { _, code, ev -> if (code == android.view.KeyEvent.KEYCODE_BACK && ev.action == android.view.KeyEvent.ACTION_UP) { cancel(); true } else false }
        dialog = d
        d.show()
        refresh()
    }

    private fun action(label: String, ic: Ic, enabled: Boolean = true, run: (View) -> Unit) = bar!!.addView(LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; contentDescription = label
        background = Xo.ripple(a, radiusDp = 10f); setPadding(dp(10f), dp(6f), dp(12f), dp(6f)); isEnabled = enabled; alpha = if (enabled) 1f else 0.4f
        addView(ImageView(a).apply { setImageDrawable(LineIcon(a, ic, Xo.TEXT, 20f)) }, LinearLayout.LayoutParams(dp(22f), dp(22f)).apply { marginEnd = dp(6f) })
        addView(TextView(a).apply { text = label; textSize = 14f; setTextColor(Xo.TEXT) })
        setOnClickListener { v -> if (enabled) run(v) }
    })

    /** Kopfzeile und Knöpfe nach der Auswahl. */
    fun refresh() {
        val n = selected.size
        title?.text = if (n == 0) tr("Anhänge bearbeiten") else tr("{1} ausgewählt", n)
        bar?.removeAllViews()
        if (bar != null) {
            action(tr("Hinzufügen"), Ic.PLUS) { add() }
            action(tr("Sortieren"), Ic.SORT) { v -> sortMenu(v) }
            action(if (n == rows.size && n > 0) tr("Keine") else tr("Alle"), Ic.CHECK) { if (selected.size == rows.size) selected.clear() else { selected.clear(); rows.forEach { selected.add(it.key) } }; refresh() }
            action(tr("Löschen"), Ic.TRASH, n > 0) { confirmDelete() }
            val mov = rows.filter { it.key in selected }.all { it.movable } && n > 0
            action(tr("Nach oben"), Ic.CHEV_UP, mov) { move(-1) }
            action(tr("Nach unten"), Ic.CHEV_DOWN, mov) { move(1) }
            action(tr("Umbenennen"), Ic.EDIT, n == 1) { rename() }
            action(tr("Beschreibung"), Ic.COMMENT, n == 1) { describe() }
        }
        list?.adapter?.notifyDataSetChanged()
    }

    val changed: Boolean get() = rows.map { it.key to "${it.name}|${it.desc}" } != original

    // ------------------------------------------------------------------ Aktionen

    fun add() {
        a.filePicked = { uri -> a.lifecycleScope.launch { addUri(uri) } }
        a.pickFile.launch(arrayOf("*/*"))
    }

    /** Datei in den App-Speicher kopieren und als neuen Anhang des Dokuments (hinter den vorhandenen) anfügen. */
    suspend fun addUri(uri: Uri) {
        val r = withContext(Dispatchers.IO) {
            try {
                var name = tr("Anhang")
                if (uri.scheme == "file") name = File(uri.path!!).name
                else a.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0)?.let { name = it } }
                val mime = (if (uri.scheme == "file") null else a.contentResolver.getType(uri)) ?: Attachments.MIME_BY_EXT[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
                val f = File(File(a.cacheDir, "anhang_neu").apply { mkdirs() }, "${System.nanoTime()}_${Attachments.safe(name)}")
                (if (uri.scheme == "file") File(uri.path!!).inputStream() else a.contentResolver.openInputStream(uri))!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                Row(null, f, Attachments.safe(name), "", mime, f.length(), -1)
            } catch (e: Exception) { DebugLog.e("Anhang hinzufügen", e); null }
        } ?: run { a.readerNotice(a.pages, tr("Datei konnte nicht gelesen werden."), 3000); return }
        val at = rows.indexOfLast { it.movable } + 1
        rows.add(at, r)
        selected.clear(); selected.add(r.key)
        refresh()
        list?.scrollToPosition(at)
    }

    private fun sortMenu(anchor: View) {
        val pm = PopupMenu(a, anchor)
        val opts = listOf(tr("Name (A–Z)"), tr("Name (Z–A)"), tr("Größe (kleinste zuerst)"), tr("Größe (größte zuerst)"), tr("Typ (Endung)"))
        opts.forEachIndexed { i, s -> pm.menu.add(0, i, i, s) }
        pm.setOnMenuItemClickListener { sort(it.itemId); true }
        pm.show()
    }

    /** 0 Name A–Z, 1 Z–A, 2 Größe ↑, 3 Größe ↓, 4 Typ – nur die Anhänge des Dokuments. */
    fun sort(mode: Int) {
        val doc = rows.filter { it.movable }
        val coll = java.text.Collator.getInstance(java.util.Locale.GERMANY).apply { strength = java.text.Collator.SECONDARY }
        val nat = Comparator<Row> { x, y -> natural(x.name, y.name, coll) }
        val sorted = when (mode) {
            0 -> doc.sortedWith(nat); 1 -> doc.sortedWith(nat.reversed())
            2 -> doc.sortedBy { it.size }; 3 -> doc.sortedByDescending { it.size }
            else -> doc.sortedWith(compareBy<Row> { it.ext }.then(nat))
        }
        val rest = rows.filter { !it.movable }
        rows.clear(); rows.addAll(sorted); rows.addAll(rest)
        refresh()
    }

    /** Natürliche Ordnung („2.mp3“ vor „10.mp3“). */
    private fun natural(x: String, y: String, coll: java.text.Collator): Int {
        val re = Regex("\\d+|\\D+")
        val ax = re.findAll(x).map { it.value }.toList(); val bx = re.findAll(y).map { it.value }.toList()
        for (i in 0 until minOf(ax.size, bx.size)) {
            val p = ax[i]; val q = bx[i]
            val c = if (p[0].isDigit() && q[0].isDigit()) (p.trimStart('0').length - q.trimStart('0').length).takeIf { it != 0 } ?: p.trimStart('0').compareTo(q.trimStart('0'))
                else coll.compare(p, q)
            if (c != 0) return c
        }
        return ax.size - bx.size
    }

    fun move(dir: Int) {
        val idx = rows.indices.filter { rows[it].key in selected && rows[it].movable }
        val lastMovable = rows.indexOfLast { it.movable }
        if (idx.isEmpty()) return
        if (dir < 0 && idx.first() == 0) return
        if (dir > 0 && idx.last() >= lastMovable) return
        val order = if (dir < 0) idx else idx.reversed()
        for (i in order) { val r = rows.removeAt(i); rows.add(i + dir, r) }
        refresh()
    }

    private fun confirmDelete() {
        val n = selected.size
        MaterialAlertDialogBuilder(a).setTitle(if (n == 1) tr("Anhang entfernen?") else tr("{1} Anhänge entfernen?", n))
            .setMessage(tr("Gelöscht wird erst mit „Fertig“."))
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Entfernen")) { _, _ -> deleteSelected() }.show()
    }

    fun deleteSelected() { rows.removeAll { it.key in selected && (it.item == null || it.item.deletable) }; selected.clear(); refresh() }

    private fun rename() {
        val r = rows.firstOrNull { it.key in selected } ?: return
        val et = EditText(a).apply { setText(r.name); isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT; setSelection(0, r.name.substringBeforeLast('.').length) }
        MaterialAlertDialogBuilder(a).setTitle(tr("Umbenennen")).setView(LinearLayout(a).apply { setPadding(dp(20f), dp(8f), dp(20f), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) })
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton("OK") { _, _ -> et.text.toString().trim().takeIf { it.isNotEmpty() }?.let { r.name = Attachments.safe(it); refresh() } }.show()
    }

    private fun describe() {
        val r = rows.firstOrNull { it.key in selected } ?: return
        val et = EditText(a).apply { setText(r.desc); minLines = 2; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
        MaterialAlertDialogBuilder(a).setTitle(tr("Beschreibung")).setView(LinearLayout(a).apply { setPadding(dp(20f), dp(8f), dp(20f), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) })
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton("OK") { _, _ -> r.desc = et.text.toString().trim(); refresh() }.show()
    }

    private fun cancel() {
        if (!changed) { dialog?.dismiss(); return }
        MaterialAlertDialogBuilder(a).setTitle(tr("Änderungen verwerfen?"))
            .setNegativeButton(tr("Weiter bearbeiten"), null)
            .setPositiveButton(tr("Verwerfen")) { _, _ -> dialog?.dismiss() }.show()
    }

    /** „Fertig“: alles in einem Umbau schreiben. */
    fun apply() {
        val s = session ?: return
        if (!changed) { dialog?.dismiss(); return }
        val edits = rows.map { r ->
            if (r.item != null) Attachments.Edit.Keep(r.item.id, r.name.takeIf { it != r.item.name }, r.desc.takeIf { it != r.item.desc })
            else Attachments.Edit.Add(r.file!!, r.name, r.mime, r.desc)
        }
        dialog?.dismiss()
        a.lifecycleScope.launch {
            var res = Triple(0, 0, 0)
            val ok = s.restructure(tr("Anhänge bearbeitet")) { doc -> res = Attachments.applyEdits(doc, edits) }
            lastResult = if (ok) res else null
            DebugLog.i("Anhänge bearbeitet: gelöscht ${res.first}, neu ${res.second}, geändert ${res.third}")
            if (ok) a.readerNotice(a.pages, listOfNotNull(
                res.first.takeIf { it > 0 }?.let { tr("{1} gelöscht", it) }, res.second.takeIf { it > 0 }?.let { tr("{1} hinzugefügt", it) },
                tr("Anhänge gespeichert")).joinToString(" · "), 3500) { setAction(tr("Rückgängig")) { a.undoAny() } }
            onDone()
        }
    }

    // ------------------------------------------------------------------ Liste

    private val touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun isLongPressDragEnabled() = false
        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
            if (rows.getOrNull(vh.bindingAdapterPosition)?.movable == true) makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) else 0
        override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val f = vh.bindingAdapterPosition; val t = target.bindingAdapterPosition
            if (rows.getOrNull(t)?.movable != true) return false
            val r = rows.removeAt(f); rows.add(t, r)
            rv.adapter?.notifyItemMoved(f, t)
            return true
        }
        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) { super.clearView(rv, vh); refresh() }
    })

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2); minimumHeight = dp(56f); setPadding(dp(8f), 0, dp(8f), 0)
        }) {}
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
            val row = h.itemView as LinearLayout
            row.removeAllViews()
            val r = rows[pos]
            val sel = r.key in selected
            row.setBackgroundColor(if (sel) Xo.SEL else Color.TRANSPARENT)
            row.addView(CheckBox(a).apply { isChecked = sel; isClickable = false; contentDescription = tr("Auswahl {1}", r.name) })
            row.addView(ImageView(a).apply { setImageDrawable(LineIcon(a, if (r.mime.startsWith("audio/")) Ic.MUSIC else Ic.PAPERCLIP, Xo.TEXT2, 22f)) },
                LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(10f) })
            val sub = listOfNotNull(
                if (r.item == null) "neu" else null,
                Attachments.sizeText(r.size).takeIf { it.isNotEmpty() },
                r.page.takeIf { it >= 0 }?.let { tr("Seite {1}", it + 1) },
                r.desc.takeIf { it.isNotBlank() && it != r.name }?.replace(Regex("[\r\n]+"), " ")?.take(60),
            ).joinToString(" · ")
            row.addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL; setPadding(0, dp(8f), 0, dp(8f))
                addView(Xo.text(a, r.name, 16f, lines = 2))
                if (sub.isNotEmpty()) addView(Xo.text(a, sub, 12f, Xo.TEXT2, medium = false, lines = 2))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (r.movable) {
                val grip = TextView(a).apply { text = "≡"; textSize = 24f; setTextColor(Xo.TEXT2); setPadding(dp(12f), 0, dp(8f), 0); contentDescription = tr("Ziehen zum Verschieben") }
                grip.setOnTouchListener { _, ev -> if (ev.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(h); false }
                row.addView(grip)
            }
            row.setOnClickListener { if (!selected.remove(r.key)) selected.add(r.key); refresh() }
        }
    }

}
