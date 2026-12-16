package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDialog
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Chapters
import open.pdfreader.ultimate.core.PageBox
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Seiten organisieren, einfügen, extrahieren, aufteilen, zusammenführen, neue PDF, Seitenbezeichnungen, Gliederung. */
class Organizer(private val a: ReaderActivity, private val v4: V4Dialogs) {
    private val ui = UiKit(a)
    private fun snack(t: String, ms: Int = 3000) = v4.snack(t, ms)

    // ================================================================== Hilfen

    /** Datei (content://) in den Zwischenspeicher kopieren. */
    private suspend fun cacheCopy(uri: Uri, sub: String): File = withContext(Dispatchers.IO) {
        val name = DocSource.from(a, uri).name
        val dir = File(a.cacheDir, sub).apply { mkdirs() }
        val f = File(dir, "${System.nanoTime()}_" + FileStore.safeName(name))
        a.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        f
    }

    private fun decodeImage(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var smp = 1
        while (o.outWidth / smp > 2400 || o.outHeight / smp > 2400) smp *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = smp })
    }

    private fun currentPlan(): MutableList<PageOps.Item> = MutableList(a.session?.pageBoxes?.size ?: 0) { PageOps.Item(PageOps.Src.Own(it)) }

    private fun applyPlan(label: String, plan: List<PageOps.Item>, permanentCrop: Boolean = false, jumpTo: Int? = null, then: (() -> Unit)? = null) {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            a.pageAfterReload = jumpTo
            try {
                if (!s.restructure(label) { doc -> PageOps.apply(doc, plan, permanentCrop, image = { decodeImage(it) }) { DebugLog.i(it) } })
                    snack(tr("{1} nicht möglich (Schreibrecht?).", label)).show()
                else then?.invoke()
            } finally { a.pageAfterReload = null }
        }
    }

    /** V5 (Ansichtsmodus → Aktionen): alle Seiten im Uhrzeigersinn drehen (rückgängig machbar). */
    fun rotateAll(deg: Int) {
        val s = a.session ?: return
        applyPlan(tr("Alle Seiten gedreht"), List(s.pageBoxes.size) { PageOps.Item(PageOps.Src.Own(it), rotate = deg) })
    }

    fun cropAllDialog() {
        val session = a.session ?: return
        if (session.pageBoxes.isEmpty()) return
        val options = arrayOf(tr("Seiten automatisch zuschneiden"), tr("Seiten manuell zuschneiden"), tr("Alle Seitenzuschnitte entfernen"))
        MaterialAlertDialogBuilder(a).setItems(options) { _, index ->
            when (index) {
                0 -> automaticCrop(session)
                1 -> manualCrop(session)
                2 -> applyPlan(tr("Zuschnitt entfernt"), session.pageBoxes.indices.map { PageOps.Item(PageOps.Src.Own(it), uncrop = true) })
            }
        }.show()
    }

    private fun automaticCrop(session: open.pdfreader.ultimate.io.DocSession) {
        a.lifecycleScope.launch {
            val progress = snack(tr("Seiten werden analysiert …"), Snackbar.LENGTH_INDEFINITE).also { it.show() }
            try {
                val source = session.renderFile ?: session.buildRenderCopy() ?: error(tr("Seitenvorschau fehlt"))
                val boxes = session.pageBoxes.toList()
                val crops = withContext(Dispatchers.IO) {
                    val raster = RasterizerFactory.create(source)
                    try {
                        boxes.mapIndexed { index, box ->
                            val bmp = pagePreview(raster, index, box, 430)
                            try { visibleFraction(bmp)?.let { cropRect(box, it) } } finally { bmp.recycle() }
                        }
                    } finally { raster.close() }
                }
                if (a.session !== session) return@launch
                if (crops.all { it == null }) {
                    snack(tr("Keine zuschneidbaren Seitenränder gefunden.")).show()
                    return@launch
                }
                applyPlan(tr("Seiten automatisch zugeschnitten"), crops.mapIndexed { i, crop -> PageOps.Item(PageOps.Src.Own(i), crop = crop) })
            } catch (e: Exception) {
                DebugLog.e("Automatischer Zuschnitt", e)
                snack(tr("Automatischer Zuschnitt fehlgeschlagen.")).show()
            } finally { progress.dismiss() }
        }
    }

    private fun pagePreview(raster: Rasterizer, page: Int, box: PageBox, width: Int): Bitmap {
        val h = (width * box.dispH / box.dispW).toInt().coerceIn(1, width * 8)
        val bitmap = Bitmap.createBitmap(width, h, Bitmap.Config.ARGB_8888)
        raster.render(page, bitmap, Matrix().apply { setScale(width / box.dispW, h / box.dispH) })
        return bitmap
    }

    private fun visibleFraction(bmp: Bitmap): FloatArray? {
        val w = bmp.width
        val h = bmp.height
        val scan = IntArray(w)
        var left = w; var top = h; var right = -1; var bottom = -1
        for (y in 0 until h) {
            bmp.getPixels(scan, 0, w, 0, y, w, 1)
            for (x in scan.indices) {
                val c = scan[x]
                if (Color.alpha(c) < 32 || minOf(Color.red(c), Color.green(c), Color.blue(c)) >= 239) continue
                left = min(left, x); right = max(right, x)
                top = min(top, y); bottom = max(bottom, y)
            }
        }
        if (right < 0) return null
        val padX = maxOf(4, (w * 0.016f).toInt())
        val padY = maxOf(4, (h * 0.016f).toInt())
        val result = floatArrayOf((left - padX).coerceAtLeast(0) / w.toFloat(), (top - padY).coerceAtLeast(0) / h.toFloat(),
            (right + 1 + padX).coerceAtMost(w) / w.toFloat(), (bottom + 1 + padY).coerceAtMost(h) / h.toFloat())
        return result.takeUnless { it.contentEquals(floatArrayOf(0f, 0f, 1f, 1f)) }
    }

    private fun manualCrop(session: open.pdfreader.ultimate.io.DocSession) {
        val dialog = AppCompatDialog(a, R.style.Theme_PdfReader)
        val bar = Xo.TopBar(a).apply { title.text = tr("Seiten zuschneiden"); nav.setOnClickListener { dialog.dismiss() } }
        val frame = FrameLayout(a)
        val pages = session.pageBoxes
        var index = a.currentPage().coerceIn(pages.indices)
        var scope = 0
        val fractions = floatArrayOf(0f, 0f, 1f, 1f)
        val pageLabel = Xo.text(a, "", 16f).apply { gravity = Gravity.CENTER }
        val previous = ui.button("‹") {}
        val next = ui.button("›") {}
        previous.contentDescription = tr("Vorherige Seite")
        next.contentDescription = tr("Nächste Seite")
        val previewRow = ui.row(previous, pageLabel, next)
        fun targets() = pages.indices.filter { i -> when (scope) { 0 -> i == index; 1 -> true; 2 -> (i + 1) % 2 == 0; else -> (i + 1) % 2 == 1 } }
        val apply = ui.button(tr("Zuschneiden"), outlined = false) {
            val selected = targets().toSet()
            if (a.session === session && selected.isNotEmpty()) {
                dialog.dismiss()
                applyPlan(tr("Seiten zugeschnitten"), pages.mapIndexed { i, box ->
                    PageOps.Item(PageOps.Src.Own(i), crop = if (i in selected) cropRect(box, fractions) else null)
                })
            }
        }
        fun refresh() {
            pageLabel.text = "${index + 1} / ${pages.size}"
            apply.text = tr("Zuschneiden ({1})", targets().size)
            apply.isEnabled = targets().isNotEmpty()
        }
        bar.textAction(tr("Zurücksetzen")) {
            floatArrayOf(0f, 0f, 1f, 1f).copyInto(fractions)
            (frame.getChildAt(0) as? CropView)?.invalidate()
        }
        val choices = ChipGroup(a).apply { isSingleSelection = true; isSelectionRequired = true }
        for ((i, label) in listOf(tr("Aktuelle Seite"), tr("Alle Seiten"), tr("Gerade Seiten"), tr("Ungerade Seiten")).withIndex()) {
            choices.addView(ui.chip(label, i == 0) { scope = i; refresh() }.apply { id = View.generateViewId() })
        }
        fun browse(delta: Int) {
            val requested = (index + delta).coerceIn(pages.indices)
            if (requested == index) return
            index = requested
            refresh()
            showCropPreview(session, pages, index, frame, fractions)
        }
        previous.setOnClickListener { browse(-1) }
        next.setOnClickListener { browse(1) }
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Xo.BG)
            fitsSystemWindows = true
            addView(bar)
            addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(previewRow)
            addView(ui.label(tr("Zuschneiden anwenden auf")))
            addView(choices)
            addView(apply, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = ui.dp(16f); rightMargin = ui.dp(16f); bottomMargin = ui.dp(10f)
            })
        }
        refresh()
        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.show()
        showCropPreview(session, pages, index, frame, fractions)
    }

    private fun showCropPreview(session: open.pdfreader.ultimate.io.DocSession, pages: List<PageBox>, index: Int, frame: FrameLayout, fractions: FloatArray) {
        val box = pages[index]
        val crop = CropView(a, null, box.dispH / box.dispW, fractions)
        frame.removeAllViews()
        frame.addView(crop, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val painter = a.pages.queue
        if (painter.rasterizer != null) painter.thumb(index, 850, box.dispW, box.dispH) { bmp ->
            if (crop.parent === frame) { crop.bmp = bmp; crop.invalidate() }
        } else a.lifecycleScope.launch {
            val source = session.renderFile ?: session.buildRenderCopy() ?: return@launch
            val image = withContext(Dispatchers.IO) {
                runCatching {
                    val raster = RasterizerFactory.create(source)
                    try { pagePreview(raster, index, box, 850) } finally { raster.close() }
                }.getOrNull()
            }
            if (crop.parent === frame) { crop.bmp = image; crop.invalidate() }
        }
    }

    private fun opened(uri: Uri, label: String) {
        a.lifecycleScope.launch {
            val src = withContext(Dispatchers.IO) { DocSource.from(a, uri) }
            FileStore.addProcessed(a, src, label)
            Snackbar.make(if (a.pageMode) a.pages else a.reader, tr("„{1}“ erstellt", src.name), 7000).setAction(tr("Öffnen")) { a.lifecycleScope.launch { a.openDoc(src) } }.show()
        }
    }

    private fun pageSizes(): List<Pair<String, Pair<Float, Float>>> = listOf("A4" to (595.28f to 841.89f), "A5" to (419.53f to 595.28f), "A3" to (841.89f to 1190.55f),
        "Letter" to (612f to 792f), "Legal" to (612f to 1008f))

    // ================================================================== Seiten organisieren

    private inner class Cell(val item: PageOps.Item, val title: String, var thumb: Bitmap? = null, var selected: Boolean = false)

    /**
     * V5: „Seiten“ wie in der Vorlage – Miniaturen mit Seitennummer (aktuelle Seite cyan).
     * Antippen springt zur Seite; „Bearbeiten“ (oder lange drücken) wechselt in den Bearbeitungsmodus
     * mit Auswahlkästchen, Rückgängig/Wiederholen, Drehen, Löschen und „+“ zum Einfügen.
     */
    fun open(edit: Boolean = false) {
        val s = a.session ?: return
        if (a.pages.queue.rasterizer == null) {
            val bar = snack(tr("Seiten werden vorbereitet …"), Snackbar.LENGTH_INDEFINITE).also { it.show() }
            a.lifecycleScope.launch {
                val f = s.renderFile ?: s.buildRenderCopy()
                bar.dismiss()
                a.pages.setRasterizer(f?.let { try { RasterizerFactory.create(it) } catch (_: Exception) { null } })
                if (a.pages.queue.rasterizer != null) open(edit)
            }
            return
        }
        overlay = PageOverlay(a, s)   // V24: Anmerkungen in den Vorschaubildern
        val cells = ArrayList<Cell>()
        for (i in s.pageBoxes.indices) cells.add(Cell(PageOps.Item(PageOps.Src.Own(i)), s.pageLabel(i)))
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        val root = FrameLayout(a).apply { setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        val top = Xo.TopBar(a)
        col.addView(top)
        val rv = RecyclerView(a).apply { clipToPadding = false; setPadding(ui.dp(4f), ui.dp(4f), ui.dp(4f), ui.dp(110f)) }
        val cols = if (a.resources.configuration.screenWidthDp > 600) 5 else 3
        rv.layoutManager = GridLayoutManager(a, cols)
        col.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(col)
        dlg.setContentView(root)
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        var permanentCrop = false
        var changed = false
        var editing = edit
        val cur = a.currentPage()
        val bmW = (a.resources.displayMetrics.widthPixels / cols * 0.9f).toInt().coerceIn(120, 500)
        // Rückgängig/Wiederholen innerhalb der Bearbeitung
        val past = ArrayList<List<Cell>>(); val future = ArrayList<List<Cell>>()
        fun snap() = cells.map { Cell(it.item, it.title, it.thumb, false) }
        lateinit var adapter: RecyclerView.Adapter<RecyclerView.ViewHolder>
        lateinit var bar: () -> Unit
        fun record() { past.add(snap()); if (past.size > 30) past.removeAt(0); future.clear(); changed = true }
        fun selected() = cells.filter { it.selected }
        fun need(): List<Cell>? = selected().ifEmpty { Toast.makeText(a, tr("Bitte zuerst Seiten antippen (auswählen)."), Toast.LENGTH_SHORT).show(); null }
        // V19 (wie Xodo): sobald Seiten gelöscht sind, gilt die neue erste Seite als aktuelle Seite (cyan) – dorthin geht es zurück
        val chapterColors = open.pdfreader.ultimate.core.ChapterColors.pageColors(s.rd.outline, s.pageBoxes.size)
        var deleted = false
        fun anyDeleted(): Boolean { val kept = cells.mapNotNullTo(HashSet()) { (it.item.src as? PageOps.Src.Own)?.index }; return s.pageBoxes.indices.any { it !in kept } }
        fun refreshAll() { deleted = anyDeleted(); adapter.notifyDataSetChanged(); bar() }
        fun rotate(deg: Int) { val sel = need() ?: return; record(); for (c in sel) { val i = cells.indexOf(c); cells[i] = Cell(c.item.copy(rotate = c.item.rotate + deg), c.title, c.thumb, true) }; refreshAll() }
        fun apply(then: (() -> Unit)? = null) {
            dlg.dismiss()
            if (!changed) return
            val own = cells.mapNotNull { (it.item.src as? PageOps.Src.Own)?.index }
            val gone = s.pageBoxes.size - own.toSet().size
            val pureDelete = gone > 0 && own.size == cells.size && own.zipWithNext().all { (x, y) -> x < y } &&
                cells.all { it.item.rotate % 360 == 0 && it.item.crop == null && !it.item.uncrop }
            val label = if (pureDelete)
                (if (gone == 1) tr("1 Seite gelöscht") else tr("{1} Seiten gelöscht", gone)) else tr("Seiten organisiert")
            applyPlan(label, cells.map { it.item }, permanentCrop, jumpTo = if (deleted) 0 else null, then = then)
        }
        fun insertIndex() = (selected().lastOrNull()?.let { cells.indexOf(it) } ?: (cells.size - 1)) + 1
        fun addBlank() {
            val i = insertIndex()
            val ref = (selected().lastOrNull()?.item?.src as? PageOps.Src.Own)?.let { s.pageBoxes[it.index] } ?: s.pageBoxes.getOrNull(cur)
            val w = ref?.let { abs(it.urx - it.llx) } ?: 595.28f; val h = ref?.let { abs(it.ury - it.lly) } ?: 841.89f
            record(); cells.add(i, Cell(PageOps.Item(PageOps.Src.Blank(w, h)), "leer")); editing = true; refreshAll()
        }
        fun addFromPdf() {
            a.pdfsPicked = { uris -> a.lifecycleScope.launch {
                var k = insertIndex()
                record()
                for (u in uris) {
                    val f = cacheCopy(u, "einfuegen")
                    val n = withContext(Dispatchers.IO) { try { PDDocument.load(f, MemoryUsageSetting.setupTempFileOnly()).use { it.numberOfPages } } catch (_: Exception) { 0 } }
                    val name = DocSource.from(a, u).baseName
                    for (p in 0 until n) cells.add(k++, Cell(PageOps.Item(PageOps.Src.Other(f, p, name)), "$name ${p + 1}"))
                }
                editing = true; refreshAll()
            } }
            a.pickPdfs.launch(arrayOf("application/pdf"))
        }
        fun addFromImage() {
            a.imagesPicked = { uris -> a.lifecycleScope.launch {
                var k = insertIndex()
                record()
                for (u in uris) cells.add(k++, Cell(PageOps.Item(PageOps.Src.Image(cacheCopy(u, "einfuegen"))), tr("Bild")))
                editing = true; refreshAll()
            } }
            a.pickImages.launch(arrayOf("image/*"))
        }
        fun crop() {
            val sel = need() ?: return
            val first = sel.firstOrNull { it.item.src is PageOps.Src.Own } ?: run { Toast.makeText(a, tr("Zuschneiden ist für Seiten dieses Dokuments möglich."), Toast.LENGTH_SHORT).show(); return }
            cropDialog(first.thumb, s.pageBoxes[(first.item.src as PageOps.Src.Own).index]) { frac, perm, reset ->
                permanentCrop = permanentCrop || perm
                record()
                for (c in sel) {
                    val src = c.item.src as? PageOps.Src.Own ?: continue
                    val box = s.pageBoxes[src.index]
                    val i = cells.indexOf(c)
                    cells[i] = Cell(if (reset) c.item.copy(crop = null, uncrop = true) else c.item.copy(crop = cropRect(box, frac), uncrop = false), c.title, c.thumb, true)
                }
                refreshAll()
            }
        }
        fun moreMenu(anchor: View) {
            val pm = androidx.appcompat.widget.PopupMenu(a, anchor)
            // V49 (Punkt 20): Inhalt und Reihenfolge einstellbar (Einstellungen › Individuelle Anpassung)
            val items = MenuCustom.load(a, MenuCustom.EDIT)
            items.forEachIndexed { i, it -> pm.menu.add(0, i, i, it.label) }
            pm.setOnMenuItemClickListener { mi ->
                when (items.getOrNull(mi.itemId)?.id) {
                    "dup" -> { val sel = need() ?: return@setOnMenuItemClickListener true; record()
                        for (c in sel.reversed()) { val i = cells.indexOf(c); cells.add(i + 1, Cell(c.item.copy(id = java.util.UUID.randomUUID().toString()), c.title + tr(" (Kopie)"), c.thumb)) }; refreshAll() }
                    "rot_ccw" -> rotate(-90)
                    "rot_180" -> rotate(180)
                    "front" -> { val sel = need() ?: return@setOnMenuItemClickListener true; record(); for (c in sel) { val i = cells.indexOf(c); if (i > 0 && !cells[i - 1].selected) { cells.removeAt(i); cells.add(i - 1, c) } }; refreshAll() }
                    "back" -> { val sel = need() ?: return@setOnMenuItemClickListener true; record(); for (c in sel.reversed()) { val i = cells.indexOf(c); if (i < cells.size - 1 && !cells[i + 1].selected) { cells.removeAt(i); cells.add(i + 1, c) } }; refreshAll() }
                    "crop" -> crop()
                    "extract" -> { val sel = need() ?: return@setOnMenuItemClickListener true
                        val idx = sel.mapNotNull { (it.item.src as? PageOps.Src.Own)?.index }
                        if (idx.isNotEmpty()) extractTo(idx, extractName(idx)) }
                    // V49 (Punkt 19b): extrahieren und die Seiten samt Gliederungspunkten, Lesezeichen und Anhängen löschen
                    "extract_delete" -> { val sel = need() ?: return@setOnMenuItemClickListener true
                        val idx = sel.mapNotNull { (it.item.src as? PageOps.Src.Own)?.index }
                        when {
                            idx.isEmpty() -> Toast.makeText(a, tr("Nur Seiten dieses Dokuments lassen sich extrahieren und löschen."), Toast.LENGTH_SHORT).show()
                            idx.size >= s.pageBoxes.size -> Toast.makeText(a, tr("Mindestens eine Seite muss bleiben."), Toast.LENGTH_SHORT).show()
                            changed -> Toast.makeText(a, tr("Erst „Fertig“ tippen, dann extrahieren und löschen."), Toast.LENGTH_LONG).show()
                            else -> { dlg.dismiss(); extractAndDelete(idx.distinct().sorted()) }
                        }
                    }
                    "labels" -> { if (changed) Toast.makeText(a, tr("Erst „Fertig“ tippen, dann Beschriftungen ändern."), Toast.LENGTH_LONG).show() else { dlg.dismiss(); labelsDialog() } }
                    "select_all" -> { cells.forEach { it.selected = true }; refreshAll() }
                    "select_none" -> { cells.forEach { it.selected = false }; refreshAll() }
                }
                true
            }
            pm.show()
        }
        // V20: Zurück (Taste oder ✕) nach Änderungen wirkt wie „Fertig“ – ohne Rückfrage übernehmen
        fun close() { if (!changed) dlg.dismiss() else apply() }
        bar = {
            top.actions.removeAllViews()
            if (!editing) {
                top.nav.setImageDrawable(LineIcon(a, Ic.BACK, Xo.TEXT)); top.nav.contentDescription = tr("Zurück")
                top.title.text = tr("Seiten")
                top.textAction(tr("Bearbeiten")) { editing = true; refreshAll() }
                top.action(Ic.MORE, tr("Mehr")) { v -> val pm = androidx.appcompat.widget.PopupMenu(a, v)
                    // V49 (Punkt 20): Inhalt und Reihenfolge einstellbar
                    val items = MenuCustom.load(a, MenuCustom.PAGES)
                    items.forEachIndexed { i, it -> pm.menu.add(0, i, i, it.label) }
                    pm.setOnMenuItemClickListener {
                        when (items.getOrNull(it.itemId)?.id) {
                            "chapter_delete" -> chapterDeleteDialog { dlg.dismiss() }
                            "labels" -> { dlg.dismiss(); labelsDialog() }
                            "extract" -> { dlg.dismiss(); extractDialog() }
                            "split" -> { dlg.dismiss(); splitDialog() }
                        }
                        true }; pm.show() }
            } else {
                val n = selected().size
                top.nav.setImageDrawable(LineIcon(a, Ic.CLOSE, Xo.TEXT)); top.nav.contentDescription = tr("Bearbeitung beenden")
                top.title.text = n.toString()
                top.action(Ic.UNDO, tr("Rückgängig"), if (past.isEmpty()) Xo.DIM else Xo.TEXT) {
                    if (past.isEmpty()) return@action
                    future.add(snap()); val prev = past.removeAt(past.size - 1); cells.clear(); cells.addAll(prev); changed = past.isNotEmpty() || changed; refreshAll() }
                top.action(Ic.REDO, tr("Wiederholen"), if (future.isEmpty()) Xo.DIM else Xo.TEXT) {
                    if (future.isEmpty()) return@action
                    past.add(snap()); val nx = future.removeAt(future.size - 1); cells.clear(); cells.addAll(nx); changed = true; refreshAll() }
                top.action(Ic.ROTATE, tr("Im Uhrzeigersinn drehen")) { rotate(90) }
                top.action(Ic.TRASH, tr("Löschen"), Xo.RED) {
                    val sel = need() ?: return@action
                    if (sel.size == cells.size) { Toast.makeText(a, tr("Mindestens eine Seite muss bleiben."), Toast.LENGTH_SHORT).show(); return@action }
                    // V45 (Punkt 2): Löschen wirkt sofort und endgültig – in der geöffneten Datei, ohne Rückgängig
                    // V46 (Punkt 1): ohne Rückfrage – der Papierkorb löscht direkt
                    record(); cells.removeAll(sel.toSet()); refreshAll()
                    apply { open(edit = true) }
                }
                top.action(Ic.MORE, tr("Weitere Befehle")) { v -> moreMenu(v) }
                top.textAction(tr("Fertig"), Xo.ACCENT) { apply() }
            }
        }
        top.nav.setOnClickListener { if (editing) { if (changed) close() else { editing = false; cells.forEach { it.selected = false }; refreshAll() } } else dlg.dismiss() }
        last = dlg
        dlg.setOnKeyListener { _, code, ev -> if (code == android.view.KeyEvent.KEYCODE_BACK && ev.action == android.view.KeyEvent.ACTION_UP) { if (editing && changed) close() else if (editing) { editing = false; cells.forEach { it.selected = false }; refreshAll() } else dlg.dismiss(); true } else false }

        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = cells.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val cell = FrameLayout(a).apply { setPadding(ui.dp(5f), ui.dp(6f), ui.dp(5f), ui.dp(6f)) }
                val iv = ImageView(a).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.WHITE) }
                cell.addView(iv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (bmW * 1.3f).toInt()))
                cell.addView(View(a).apply { id = android.R.id.background }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (bmW * 1.3f).toInt()))
                cell.addView(ImageView(a).apply { id = android.R.id.checkbox }, FrameLayout.LayoutParams(ui.dp(24f), ui.dp(24f), Gravity.TOP or Gravity.START).apply { setMargins(ui.dp(8f), ui.dp(8f), 0, 0) })
                cell.addView(TextView(a).apply { id = android.R.id.text1; gravity = Gravity.CENTER; textSize = 15f; typeface = Xo.MEDIUM; setTextColor(Color.WHITE); setPadding(ui.dp(10f), ui.dp(2f), ui.dp(10f), ui.dp(2f)); minWidth = ui.dp(36f) },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ui.dp(2f) })
                cell.addView(TextView(a).apply { id = android.R.id.text2; textSize = 11f; setTextColor(Xo.ACCENT); typeface = Xo.MEDIUM },
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, ui.dp(8f), ui.dp(8f), 0) })
                return object : RecyclerView.ViewHolder(cell) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val c = cells[pos]
                val iv = h.itemView.findViewById<ImageView>(android.R.id.icon)
                iv.rotation = c.item.rotate.toFloat()
                iv.setImageBitmap(c.thumb)
                if (c.thumb == null) loadThumb(c, bmW) { notifyItemChanged(cells.indexOf(c)) }
                val isCur = if (deleted) pos == 0 else !changed && (c.item.src as? PageOps.Src.Own)?.index == cur
                h.itemView.findViewById<View>(android.R.id.background).background = if (c.selected) GradientDrawable().apply { setColor(0x4400C8FC); setStroke(ui.dp(2f), Xo.ACCENT) } else null
                h.itemView.findViewById<ImageView>(android.R.id.checkbox).apply {
                    visibility = if (editing) View.VISIBLE else View.GONE
                    background = GradientDrawable().apply { cornerRadius = ui.dp(3f).toFloat(); if (c.selected) setColor(Xo.ACCENT) else { setColor(0x22FFFFFF); setStroke(ui.dp(2f), Xo.ACCENT) } }
                    setImageDrawable(if (c.selected) LineIcon(a, Ic.CHECK, Color.WHITE, 20f, stroke = 2.6f) else null)
                }
                h.itemView.findViewById<TextView>(android.R.id.text1).apply {
                    // V19 (wie Xodo): ohne eigene Seitenbeschriftung wird nach Löschen/Verschieben sofort neu durchnummeriert (1, 2, 3 …)
                    val plain = (c.item.src as? PageOps.Src.Own)?.let { c.title == "${it.index + 1}" } ?: true
                    text = if (plain || c.title.contains(' ')) "${pos + 1}" else c.title.ifBlank { "${pos + 1}" }
                    // V23 (PDF 16a): Seitenzahl in der Farbe ihres Kapitels (oberste Gliederungsebene); aktuelle Seite cyan
                    val chap = (c.item.src as? PageOps.Src.Own)?.index?.let { chapterColors.getOrNull(it) } ?: 0
                    background = GradientDrawable().apply { setColor(if (isCur) Xo.ACCENT else if (chap != 0) chap else 0xCC7F7F7F.toInt()); cornerRadius = ui.dp(2f).toFloat() }
                    // V32: auf hellen Farben (Unterpunkte) dunkle Seitenzahl
                    setTextColor(if (!isCur && chap != 0 && open.pdfreader.ultimate.core.ChapterColors.isLight(chap)) 0xFF1B1B1B.toInt() else Color.WHITE)
                }
                val extra = listOfNotNull(if (c.item.rotate % 360 != 0) "↻${(c.item.rotate % 360 + 360) % 360}°" else null, if (c.item.crop != null) "✂" else null, if (c.item.uncrop) "✂✕" else null,
                    if (c.item.src !is PageOps.Src.Own) "neu" else null)
                h.itemView.findViewById<TextView>(android.R.id.text2).text = extra.joinToString(" ")
                h.itemView.contentDescription = tr("Seite {1}", pos + 1) + if (c.selected) tr(", ausgewählt") else ""
                h.itemView.setOnClickListener {
                    if (editing) { c.selected = !c.selected; notifyItemChanged(h.bindingAdapterPosition); bar() }
                    else { dlg.dismiss(); (c.item.src as? PageOps.Src.Own)?.let { a.goToPage(it.index) } }
                }
                h.itemView.setOnLongClickListener { if (!editing) { editing = true; c.selected = true; refreshAll(); true } else false }
            }
        }
        rv.adapter = adapter
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0) {
            override fun isLongPressDragEnabled() = editing
            override fun onMove(r: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val f = from.bindingAdapterPosition; val t = to.bindingAdapterPosition
                if (!changed || past.isEmpty() || future.isNotEmpty()) record()
                cells.add(t, cells.removeAt(f)); adapter.notifyItemMoved(f, t); changed = true; return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
            override fun clearView(r: RecyclerView, vh: RecyclerView.ViewHolder) { super.clearView(r, vh); refreshAll() }
        }).attachToRecyclerView(rv)

        val fab = Xo.fab(a, square = false, desc = tr("Seiten hinzufügen")) {}
        root.addView(fab, FrameLayout.LayoutParams(ui.dp(64f), ui.dp(64f), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, ui.dp(22f), ui.dp(26f)) })
        fun dial() {
            Xo.speedDial(root, fab, listOf(
                Triple(Ic.ADD_PAGE, tr("Neue Seite hinzufügen")) { addBlank() },
                Triple(Ic.IMAGE, tr("Aus Bild")) { addFromImage() },
                Triple(Ic.FILE, tr("Aus einem anderen Dokument")) { addFromPdf() },
            ))
        }
        fab.setOnClickListener { dial() }
        bar()
        // V41 (Video 1): auf der aktuellen Seite öffnen – auch wenn die Liste erst nach dem Anzeigen ihre Größe bekommt
        lastOpenedAt = cur
        scrollWhenLaidOut(rv, cur.coerceIn(0, (cells.size - 1).coerceAtLeast(0)), (bmW * 1.3f).toInt() + ui.dp(12f))
        dlg.show()
    }

    /** Für Tests: Seite, auf der die Übersicht zuletzt geöffnet wurde. */
    var lastOpenedAt = -1
        private set

    /** V24 (Video 1b): zeichnet Markierungen, Formen usw. in die Vorschaubilder der eigenen Seiten. */
    private var overlay: PageOverlay? = null

    /** Vorschaubild je Zelle. */
    private fun loadThumb(c: Cell, w: Int, done: () -> Unit) {
        val s = a.session ?: return
        when (val src = c.item.src) {
            is PageOps.Src.Own -> { val b = s.pageBoxes[src.index]; a.pages.queue.thumb(src.index, w, b.dispW, b.dispH) { bm -> if (bm != null) { c.thumb = overlay?.paint(src.index, bm) ?: bm; done() } } }
            is PageOps.Src.Blank -> { c.thumb = Bitmap.createBitmap(w, (w * src.h / src.w).toInt().coerceAtLeast(1), Bitmap.Config.RGB_565).apply { eraseColor(Color.WHITE) }; done() }
            is PageOps.Src.Image -> a.lifecycleScope.launch { c.thumb = withContext(Dispatchers.IO) { decodeImage(src.file)?.let { Bitmap.createScaledBitmap(it, w, (w * it.height / max(1, it.width)), true) } }; done() }
            is PageOps.Src.Other -> a.lifecycleScope.launch {
                c.thumb = withContext(Dispatchers.IO) {
                    try {
                        val r = RasterizerFactory.create(src.file)
                        val box = PDDocument.load(src.file, MemoryUsageSetting.setupTempFileOnly()).use { d -> d.getPage(src.index).let { p -> val cb = p.cropBox; PageBox(cb.lowerLeftX, cb.lowerLeftY, cb.upperRightX, cb.upperRightY, p.rotation) } }
                        val bmp = Bitmap.createBitmap(w, (w * box.dispH / box.dispW).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        r.render(src.index, bmp, Matrix().apply { setScale(w / box.dispW, w / box.dispW) })
                        r.close(); bmp
                    } catch (e: Exception) { DebugLog.w("Vorschau: $e"); null }
                }
                done()
            }
        }
    }

    /** Zuschnitt als Anteile (links, oben, rechts, unten) der Anzeige → Benutzerraum-Rechteck. */
    private fun cropRect(b: PageBox, f: FloatArray): FloatArray {
        val p0 = b.toUser(f[0] * b.dispW, f[1] * b.dispH); val p1 = b.toUser(f[2] * b.dispW, f[3] * b.dispH)
        return floatArrayOf(min(p0[0], p1[0]), min(p0[1], p1[1]), max(p0[0], p1[0]), max(p0[1], p1[1]))
    }

    /** Zuschneide-Ansicht: Ränder mit dem Finger ziehen. */
    @SuppressLint("ViewConstructor")
    private class CropView(ctx: Context, var bmp: Bitmap?, val ratio: Float, val f: FloatArray = floatArrayOf(0f, 0f, 1f, 1f)) : View(ctx) {
        private val dim = Paint().apply { color = Color.argb(140, 0, 0, 0) }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Xo.ACCENT; style = Paint.Style.STROKE; strokeWidth = 3f * ctx.resources.displayMetrics.density }
        private val img = RectF()
        private var edge = -1
        private var cornerEdge = -1
        var onChange: (() -> Unit)? = null
        override fun onMeasure(w: Int, h: Int) {
            val maxWidth = MeasureSpec.getSize(w)
            val naturalHeight = min((maxWidth * ratio).toInt(), (resources.displayMetrics.heightPixels * 0.62f).toInt())
            setMeasuredDimension(maxWidth, resolveSize(naturalHeight, h))
        }
        override fun onDraw(c: Canvas) {
            val w = min(width.toFloat(), height / ratio)
            val h = w * ratio
            val x0 = (width - w) * 0.5f
            val y0 = (height - h) * 0.5f
            img.set(x0, y0, x0 + w, y0 + h)
            val preview = bmp
            if (preview != null) c.drawBitmap(preview, null, img, null) else c.drawRect(img, Paint().apply { color = Color.WHITE })
            val r = RectF(img.left + f[0] * img.width(), img.top + f[1] * img.height(), img.left + f[2] * img.width(), img.top + f[3] * img.height())
            c.drawRect(img.left, img.top, img.right, r.top, dim); c.drawRect(img.left, r.bottom, img.right, img.bottom, dim)
            c.drawRect(img.left, r.top, r.left, r.bottom, dim); c.drawRect(r.right, r.top, img.right, r.bottom, dim)
            c.drawRect(r, line)
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            val u = ((e.x - img.left) / img.width()).coerceIn(0f, 1f); val v = ((e.y - img.top) / img.height()).coerceIn(0f, 1f)
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val d = floatArrayOf(abs(u - f[0]) * img.width(), abs(v - f[1]) * img.height(),
                    abs(u - f[2]) * img.width(), abs(v - f[3]) * img.height())
                edge = d.indices.minBy { d[it] }
                val alternate = if (edge % 2 == 0) listOf(1, 3) else listOf(0, 2)
                cornerEdge = alternate.minBy { d[it] }.takeIf { d[it] < 24 * resources.displayMetrics.density } ?: -1
            }
            if (e.actionMasked == MotionEvent.ACTION_MOVE && edge >= 0) {
                for (which in intArrayOf(edge, cornerEdge)) when (which) {
                    0 -> f[0] = min(u, f[2] - 0.05f)
                    1 -> f[1] = min(v, f[3] - 0.05f)
                    2 -> f[2] = max(u, f[0] + 0.05f)
                    3 -> f[3] = max(v, f[1] + 0.05f)
                }
                invalidate(); onChange?.invoke()
            }
            return true
        }
    }

    private fun cropDialog(thumb: Bitmap?, box: PageBox, done: (FloatArray, Boolean, Boolean) -> Unit) {
        val col = ui.column(12f)
        val cv = CropView(a, thumb, box.dispH / box.dispW)
        col.addView(cv)
        val mm = 25.4f / 72f
        val info = ui.hint("")
        fun upd() { info.text = String.format(java.util.Locale.GERMANY, tr("Ränder: links %.0f mm, oben %.0f mm, rechts %.0f mm, unten %.0f mm"),
            cv.f[0] * box.dispW * mm, cv.f[1] * box.dispH * mm, (1 - cv.f[2]) * box.dispW * mm, (1 - cv.f[3]) * box.dispH * mm) }
        cv.onChange = { upd() }; upd()
        col.addView(info)
        val perm = CheckBox(a).apply { text = tr("Dauerhaft zuschneiden (auch Medienrahmen setzen – Inhalt außerhalb wird in keiner App mehr angezeigt)") }
        col.addView(perm)
        col.addView(ui.hint(tr("Die Ränder mit dem Finger ziehen. Gilt für alle ausgewählten Seiten. Ohne „dauerhaft“ wird nur der sichtbare Ausschnitt (CropBox) gesetzt und lässt sich später zurücksetzen.")))
        MaterialAlertDialogBuilder(a).setTitle(tr("Seiten zuschneiden")).setView(ui.scroll(col))
            .setPositiveButton(tr("Zuschneiden")) { _, _ -> done(cv.f.copyOf(), perm.isChecked, false) }
            .setNeutralButton(tr("Zuschnitt entfernen")) { _, _ -> done(floatArrayOf(0f, 0f, 1f, 1f), false, true) }
            .setNegativeButton(tr("Abbrechen"), null).show()
    }

    // ================================================================== Seiten einfügen

    fun insertDialog() {
        val s = a.session ?: return
        val col = ui.column()
        var where = 1   // 0 vor, 1 nach aktueller Seite, 2 Anfang, 3 Ende
        var size = 0
        var landscape = false
        val count = ui.edit("1", tr("Anzahl"), InputType.TYPE_CLASS_NUMBER)
        col.addView(ui.label(tr("Position (aktuelle Seite {1})", a.currentPage() + 1)))
        col.addView(ChipGroup(a).apply { isSingleSelection = true
            listOf(tr("Vor der Seite"), tr("Nach der Seite"), tr("Am Anfang"), tr("Am Ende")).forEachIndexed { i, t -> addView(ui.chip(t, i == where) { where = i }) } })
        col.addView(ui.label(tr("Leere Seiten")))
        col.addView(ChipGroup(a).apply { isSingleSelection = true
            (listOf(tr("Wie aktuelle Seite")) + pageSizes().map { it.first }).forEachIndexed { i, t -> addView(ui.chip(t, i == size) { size = i }) } })
        col.addView(ChipGroup(a).apply { isSingleSelection = true; addView(ui.chip(tr("Hochformat"), true) { landscape = false }); addView(ui.chip(tr("Querformat")) { landscape = true }) })
        col.addView(count)
        fun insertAt(items: List<PageOps.Item>) {
            val plan = currentPlan()
            val cp = a.currentPage()
            val idx = when (where) { 0 -> cp; 1 -> cp + 1; 2 -> 0; else -> plan.size }.coerceIn(0, plan.size)
            plan.addAll(idx, items)
            applyPlan(tr("{1} Seite(n) eingefügt", items.size), plan)
        }
        var dlg: androidx.appcompat.app.AlertDialog? = null
        col.addView(ui.row(
            ui.button(tr("Leere einfügen"), outlined = false) {
                val n = count.text.toString().toIntOrNull()?.coerceIn(1, 200) ?: 1
                val (w0, h0) = if (size == 0) s.pageBoxes.getOrNull(a.currentPage())?.let { abs(it.urx - it.llx) to abs(it.ury - it.lly) } ?: (595.28f to 841.89f) else pageSizes()[size - 1].second
                val (w, h) = if (landscape != (w0 > h0)) h0 to w0 else w0 to h0
                dlg?.dismiss(); insertAt(List(n) { PageOps.Item(PageOps.Src.Blank(w, h)) })
            }))
        col.addView(ui.label(tr("Aus anderen Dateien")))
        col.addView(ui.row(
            ui.button(tr("Aus PDF …")) {
                dlg?.dismiss()
                a.pdfsPicked = { uris -> a.lifecycleScope.launch {
                    val items = ArrayList<PageOps.Item>()
                    for (u in uris) {
                        val f = cacheCopy(u, "einfuegen")
                        val n = withContext(Dispatchers.IO) { try { PDDocument.load(f, MemoryUsageSetting.setupTempFileOnly()).use { it.numberOfPages } } catch (_: Exception) { 0 } }
                        val name = DocSource.from(a, u).baseName
                        if (n == 0) continue
                        val spec = if (n > 1 && uris.size == 1) askRange(name, n) ?: return@launch else (0 until n).toList()
                        spec.forEach { items.add(PageOps.Item(PageOps.Src.Other(f, it, name))) }
                    }
                    if (items.isNotEmpty()) insertAt(items)
                } }
                a.pickPdfs.launch(arrayOf("application/pdf"))
            },
            ui.button(tr("Aus Bild …")) {
                dlg?.dismiss()
                a.imagesPicked = { uris -> a.lifecycleScope.launch { insertAt(uris.map { PageOps.Item(PageOps.Src.Image(cacheCopy(it, "einfuegen"))) }) } }
                a.pickImages.launch(arrayOf("image/*"))
            }))
        dlg = MaterialAlertDialogBuilder(a).setTitle(tr("Seiten einfügen")).setView(ui.scroll(col)).setNegativeButton(tr("Schließen"), null).show()
    }

    /** Seitenbereich einer anderen PDF abfragen. */
    private suspend fun askRange(name: String, n: Int): List<Int>? = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        val et = ui.edit("1-$n", "z. B. 1-3, 5, 8-")
        MaterialAlertDialogBuilder(a).setTitle(tr("Seiten aus „{1}“ ({2} Seiten)", name, n)).setView(FrameLayout(a).apply { setPadding(ui.dp(20f), 0, ui.dp(20f), 0); addView(et) })
            .setPositiveButton(tr("Einfügen")) { _, _ -> val r = PageOps.parseRanges(et.text.toString(), n); if (r == null) Toast.makeText(a, tr("Ungültige Angabe"), Toast.LENGTH_SHORT).show(); if (cont.isActive) cont.resume(r) {} }
            .setNegativeButton(tr("Abbrechen")) { _, _ -> if (cont.isActive) cont.resume(null) {} }
            .setOnCancelListener { if (cont.isActive) cont.resume(null) {} }.show()
    }

    // ================================================================== Extrahieren, Aufteilen, Zusammenführen, Neu

    fun extractDialog() {
        val s = a.session ?: return
        val n = s.pageBoxes.size
        val et = ui.edit("${a.currentPage() + 1}", "z. B. 1-3, 5, 8-")
        val col = ui.column(); col.addView(ui.hint(tr("Seiten (1–{1}), Bereiche mit Bindestrich, mehrere mit Komma:", n))); col.addView(et)
        MaterialAlertDialogBuilder(a).setTitle(tr("Seiten extrahieren")).setView(col)
            .setPositiveButton(tr("Als neue PDF speichern")) { _, _ ->
                val idx = PageOps.parseRanges(et.text.toString(), n) ?: run { snack(tr("Ungültige Seitenangabe.")).show(); return@setPositiveButton }
                extractTo(idx, tr("{1}_Seiten_{2}.pdf", s.source.baseName, et.text.toString().replace(Regex("[^0-9,-]"), "").replace(',', '_')))
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun extractName(idx: List<Int>): String {
        val s = a.session
        return tr("{1}_Seiten_{2}{3}.pdf", s?.source?.baseName ?: "PDF", idx.first() + 1, if (idx.size > 1) "-" + (idx.last() + 1) else "")
    }

    /**
     * V49 (Punkt 19b): „Extrahieren & löschen“ – die Seiten wie bei „Extrahieren“ als neue PDF speichern, danach aus dieser
     * PDF löschen, samt den Gliederungspunkten, die auf diese Seiten zeigen, den Lesezeichen dieser Seiten und den Anhängen
     * darauf. Die neue PDF behält Gliederungspunkte und Anhänge der Seiten.
     */
    fun extractAndDelete(idx: List<Int>) {
        val s = a.session ?: return
        val gone = idx.toHashSet()
        val n = s.pageBoxes.size
        if (gone.isEmpty() || gone.size >= n) return
        a.createDocument(extractName(idx)) { uri ->
            a.lifecycleScope.launch {
                try {
                    val src = s.snapshot(File(File(a.cacheDir, "work").apply { mkdirs() }, "auszug_src.pdf"))
                    withContext(Dispatchers.IO) { a.contentResolver.openOutputStream(uri, "wt")!!.use { PageOps.extract(src, idx, it) { m -> DebugLog.i(m) } } }
                    src.delete()
                    try { FileStore.addProcessed(a, withContext(Dispatchers.IO) { DocSource.from(a, uri) }, tr("Extrahiert")) } catch (_: Exception) {}
                } catch (e: Exception) { DebugLog.e("Extrahieren", e); snack(tr("Extrahieren fehlgeschlagen: {1}", e.message)).show(); return@launch }
                // Lesezeichen der übrigen Seiten mit neuer Seitenzahl merken
                val marks = s.bookmarks.filter { it.page !in gone }.map { b -> b.copy(page = b.page - gone.count { it < b.page }) }
                val keep = (0 until n).filter { it !in gone }.map { PageOps.Item(PageOps.Src.Own(it)) }
                val label = if (gone.size == 1) tr("1 Seite extrahiert und gelöscht") else tr("{1} Seiten extrahiert und gelöscht", gone.size)
                a.pageAfterReload = idx.first().coerceAtMost(n - gone.size - 1)
                val ok = try {
                    s.restructure(label) { doc ->
                        val outline = PageOps.readOutline(doc)
                        val pruned = PageOps.pruneOutline(outline, gone)
                        if (pruned.removed > 0) PageOps.writeOutline(doc, pruned.nodes)
                        PageOps.apply(doc, keep) { DebugLog.i(it) }
                        DebugLog.i("$label – Gliederungspunkte entfernt: ${pruned.removed}")
                    }
                } finally { a.pageAfterReload = null }
                if (ok) {
                    s.setBookmarks(marks)
                    snack(tr("{1} – neue PDF: {2}", label, extractName(idx))).show()
                } else snack(tr("{1} nicht möglich (Schreibrecht?).", label)).show()
            }
        }
    }

    private fun extractTo(idx: List<Int>, name: String) {
        val s = a.session ?: return
        a.createDocument(name) { uri ->
            a.lifecycleScope.launch {
                try {
                    val src = s.snapshot(File(File(a.cacheDir, "work").apply { mkdirs() }, "auszug_src.pdf"))
                    withContext(Dispatchers.IO) { a.contentResolver.openOutputStream(uri, "wt")!!.use { PageOps.extract(src, idx, it) { m -> DebugLog.i(m) } } }
                    src.delete(); opened(uri, tr("Extrahiert"))
                } catch (e: Exception) { DebugLog.e("Extrahieren", e); snack(tr("Extrahieren fehlgeschlagen: {1}", e.message)).show() }
            }
        }
    }

    fun splitDialog() {
        val s = a.session ?: return
        val n = s.pageBoxes.size
        val col = ui.column()
        var mode = 0
        val every = ui.edit("1", tr("Seiten je Datei"), InputType.TYPE_CLASS_NUMBER)
        val ranges = ui.edit("1-${(n / 2).coerceAtLeast(1)}; ${(n / 2 + 1).coerceAtMost(n)}-$n", "z. B. 1-3; 4-10; 11-")
        val top = s.rd.outline.filter { it.level == 0 && it.page >= 0 }.distinctBy { it.page }
        col.addView(ChipGroup(a).apply { isSingleSelection = true
            addView(ui.chip(tr("Alle N Seiten"), true) { mode = 0 }); addView(ui.chip(tr("Nach Bereichen")) { mode = 1 })
            if (top.size > 1) addView(ui.chip(tr("Nach Kapiteln ({1})", top.size)) { mode = 2 }) })
        col.addView(ui.label(tr("Alle N Seiten"))); col.addView(every)
        col.addView(ui.label(tr("Bereiche (durch ; getrennt)"))); col.addView(ranges)
        val dir = SaveTarget.directDir(a, s.source.path)
        col.addView(ui.hint(tr("Die Teile werden als „{1}_Teil_1.pdf“ … ", s.source.baseName) + (if (dir != null) tr("am Standardspeicherort ({1}) gespeichert.", SaveTarget.describe(a)) else tr("in einem Ordner deiner Wahl gespeichert."))))
        MaterialAlertDialogBuilder(a).setTitle(tr("PDF aufteilen ({1} Seiten)", n)).setView(ui.scroll(col))
            .setPositiveButton(if (dir != null) tr("Aufteilen") else tr("Ordner wählen und aufteilen")) { _, _ ->
                val parts: List<Pair<String, List<Int>>> = when (mode) {
                    0 -> { val k = every.text.toString().toIntOrNull()?.coerceAtLeast(1) ?: 1; (0 until n step k).mapIndexed { i, st -> tr("Teil_{1}", i + 1) to (st until min(n, st + k)).toList() } }
                    1 -> ranges.text.toString().split(';').mapIndexedNotNull { i, part -> PageOps.parseRanges(part, n)?.let { tr("Teil_{1}", i + 1) to it } }
                    else -> top.mapIndexed { i, e -> FileStore.safeName(e.title).take(40).ifBlank { tr("Kapitel_{1}", i + 1) } to (e.page until (top.getOrNull(i + 1)?.page ?: n)).toList() }.filter { it.second.isNotEmpty() }
                }
                if (parts.isEmpty()) { snack(tr("Keine gültigen Teile.")).show(); return@setPositiveButton }
                if (dir != null) { split(dir, parts); return@setPositiveButton }
                a.folderPicked = { tree -> DocumentFile.fromTreeUri(a, tree)?.let { split(it, parts) } }
                a.pickFolder.launch(null)
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun split(dir: DocumentFile, parts: List<Pair<String, List<Int>>>) {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            try {
                val src = s.snapshot(File(File(a.cacheDir, "work").apply { mkdirs() }, "teilen_src.pdf"))
                var k = 0
                for ((name, idx) in parts) {
                    val f = withContext(Dispatchers.IO) {
                        val df = dir.createFile("application/pdf", "${s.source.baseName}_$name") ?: return@withContext null
                        a.contentResolver.openOutputStream(df.uri, "wt")!!.use { PageOps.extract(src, idx, it) }
                        df
                    } ?: continue
                    FileStore.addProcessed(a, DocSource(f.uri, null, f.name ?: name), tr("Aufgeteilt")); k++
                }
                src.delete()
                snack(tr("{1} Teil-Dateien erstellt.", k), 5000).show()
            } catch (e: Exception) { DebugLog.e("Aufteilen", e); snack(tr("Aufteilen fehlgeschlagen: {1}", e.message)).show() }
        }
    }

    fun mergeDialog(initial: List<Uri> = emptyList(), includeCurrent: Boolean = true) {
        val s = a.session
        data class E(val uri: Uri?, val name: String)
        val list = ArrayList<E>()
        if (includeCurrent && s != null) list.add(E(null, s.source.name + tr(" (geöffnet)")))
        initial.forEach { list.add(E(it, DocSource.from(a, it).name)) }
        val col = ui.column()
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            box.removeAllViews()
            list.forEachIndexed { i, e -> box.addView(LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(TextView(a).apply { text = "${i + 1}. ${e.name}"; textSize = 15f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(ui.button("▲") { if (i > 0) { list.add(i - 1, list.removeAt(i)); fill() } })
                addView(ui.button("✕") { list.removeAt(i); fill() })
            }) }
        }
        col.addView(box)
        col.addView(ui.button(tr("+ PDFs hinzufügen")) { a.pdfsPicked = { uris -> uris.forEach { list.add(E(it, DocSource.from(a, it).name)) }; fill() }; a.pickPdfs.launch(arrayOf("application/pdf")) })
        col.addView(ui.hint(tr("Reihenfolge mit ▲ ändern. Gliederungen und Formularfelder werden übernommen.")))
        fill()
        MaterialAlertDialogBuilder(a).setTitle(tr("PDFs zusammenführen")).setView(ui.scroll(col))
            .setPositiveButton(tr("Zusammenführen …")) { _, _ ->
                if (list.size < 2) { snack(tr("Mindestens zwei Dateien wählen.")).show(); return@setPositiveButton }
                // V49 (Punkt 1): erst nach dem Dateinamen fragen (Einstellungen › Zusammenführen)
                MergeName.ask(a, "${(s?.source?.baseName ?: tr("Zusammengefuehrt"))}_zusammengefuehrt") { base -> a.createDocument("$base.pdf") { out ->
                    a.lifecycleScope.launch {
                        try {
                            val files = list.map { e -> if (e.uri == null) s!!.snapshot(File(File(a.cacheDir, "work").apply { mkdirs() }, "merge_cur.pdf")) else cacheCopy(e.uri, "merge") }
                            val names = list.map { e -> if (e.uri == null) s!!.source.name else e.name }
                            val mode = open.pdfreader.ultimate.io.Prefs(a).mergeOutline
                            withContext(Dispatchers.IO) { a.contentResolver.openOutputStream(out, "wt")!!.use { PageOps.merge(files, names, mode, it) { m -> DebugLog.i(m) } } }
                            files.forEach { if (it.parentFile?.name == "merge") it.delete() }
                            opened(out, tr("Zusammengeführt"))
                        } catch (e: Exception) { DebugLog.e("Zusammenführen", e); snack(tr("Zusammenführen fehlgeschlagen: {1}", e.message)).show() }
                    }
                } }
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    fun newPdfDialog() {
        val col = ui.column()
        var size = 0; var landscape = false
        col.addView(ChipGroup(a).apply { isSingleSelection = true; pageSizes().forEachIndexed { i, (n, _) -> addView(ui.chip(n, i == 0) { size = i }) } })
        col.addView(ChipGroup(a).apply { isSingleSelection = true; addView(ui.chip(tr("Hochformat"), true) { landscape = false }); addView(ui.chip(tr("Querformat")) { landscape = true }) })
        val count = ui.edit("1", tr("Seitenzahl"), InputType.TYPE_CLASS_NUMBER)
        col.addView(ui.label(tr("Seiten"))); col.addView(count)
        MaterialAlertDialogBuilder(a).setTitle(tr("Neue leere PDF")).setView(col).setPositiveButton(tr("Erstellen …")) { _, _ ->
            val (w0, h0) = pageSizes()[size].second
            val (w, h) = if (landscape) h0 to w0 else w0 to h0
            val n = count.text.toString().toIntOrNull()?.coerceIn(1, 500) ?: 1
            a.createDocument(tr("Neu.pdf")) { uri ->
                a.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { PageOps.newDocument(w, h, n).use { d -> a.contentResolver.openOutputStream(uri, "wt")!!.use { d.save(it) } } }
                    DocSource.persist(a, uri)
                    val src = withContext(Dispatchers.IO) { DocSource.from(a, uri) }
                    FileStore.addProcessed(a, src, tr("Neu erstellt"))
                    a.openDoc(src)
                    if (!a.pageMode) a.setPageMode(true)
                }
            }
        }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    // ================================================================== Seitenbezeichnungen

    fun labelsDialog() {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            val ranges = (s.withDoc { PageOps.labelRanges(it) } ?: emptyList()).toMutableList()
            if (ranges.isEmpty()) ranges.add(PageOps.LabelRange(0, "D", "", 1))
            val n = s.pageBoxes.size
            val styles = listOf("D" to "1, 2, 3", "r" to "i, ii, iii", "R" to "I, II, III", "a" to "a, b, c", "A" to "A, B, C", "" to tr("nur Präfix"))
            val col = ui.column()
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            val preview = ui.hint("")
            fun upd() { preview.text = tr("Vorschau: ") + (0 until min(n, 14)).joinToString(" · ") { PageOps.labelFor(ranges, it) } + if (n > 14) " …" else "" }
            fun fill() {
                box.removeAllViews()
                ranges.sortBy { it.start }
                for ((i, r) in ranges.withIndex()) {
                    val rowv = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(6f), 0, ui.dp(6f)) }
                    val from = ui.edit("${r.start + 1}", tr("ab Seite"), InputType.TYPE_CLASS_NUMBER).apply { isEnabled = i > 0 }
                    val prefix = ui.edit(r.prefix, tr("Präfix (z. B. A-)"))
                    val first = ui.edit("${r.first}", tr("Startnummer"), InputType.TYPE_CLASS_NUMBER)
                    fun commit() {
                        val st = if (i == 0) 0 else ((from.text.toString().toIntOrNull() ?: (r.start + 1)) - 1).coerceIn(1, n - 1)
                        ranges[i] = ranges[i].copy(start = st, prefix = prefix.text.toString(), first = first.text.toString().toIntOrNull() ?: 1); upd()
                    }
                    val tw = object : android.text.TextWatcher {
                        override fun beforeTextChanged(x: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                        override fun onTextChanged(x: CharSequence?, p1: Int, p2: Int, p3: Int) {}
                        override fun afterTextChanged(x: android.text.Editable?) { commit() }
                    }
                    from.addTextChangedListener(tw); prefix.addTextChangedListener(tw); first.addTextChangedListener(tw)
                    rowv.addView(ui.label(tr("Bereich {1}", i + 1) + if (i == 0) tr(" (ab Seite 1)") else ""))
                    rowv.addView(ui.hint(tr("ab Seite · Startnummer · Präfix")))
                    rowv.addView(ui.row(from, first, prefix))
                    rowv.addView(ChipGroup(a).apply { isSingleSelection = true
                        styles.forEach { (k, t) -> addView(ui.chip(t, (r.style ?: "") == k) { ranges[i] = ranges[i].copy(style = k.ifEmpty { null }); upd() }) } })
                    if (i > 0) rowv.addView(ui.button(tr("Bereich entfernen")) { ranges.removeAt(i); fill() })
                    box.addView(rowv)
                }
                upd()
            }
            col.addView(ui.hint(tr("Beispiel: Seiten 1–4 römisch (i–iv), ab Seite 5 arabisch ab 1. Die Bezeichnungen erscheinen in Seitenanzeige, „Gehe zu“ und in anderen PDF-Apps.")))
            col.addView(box)
            col.addView(ui.button(tr("+ Weiterer Bereich")) { val last = ranges.maxOf { it.start }; if (last + 1 < n) { ranges.add(PageOps.LabelRange(last + 1, "D", "", 1)); fill() } })
            col.addView(preview)
            fill()
            MaterialAlertDialogBuilder(a).setTitle(tr("Seitenbezeichnungen")).setView(ui.scroll(col))
                .setPositiveButton(tr("Übernehmen")) { _, _ -> a.lifecycleScope.launch { s.restructure(tr("Seitenbezeichnungen geändert")) { PageOps.setLabelRanges(it, ranges.toList()) } } }
                .setNeutralButton(tr("Entfernen (1, 2, 3 …)")) { _, _ -> a.lifecycleScope.launch { s.restructure(tr("Seitenbezeichnungen entfernt")) { PageOps.setLabelRanges(it, emptyList()) } } }
                .setNegativeButton(tr("Abbrechen"), null).show()
        }
    }

    // ================================================================== V20: Seiten aus Kapitel löschen

    /**
     * Gliederungspunkte (Kapitel, Artikel) auswählen; gelöscht werden ihre Seiten und die Punkte selbst
     * (samt Unterpunkten). Seiten, auf denen auch ein nicht gewähltes Kapitel steht, bleiben (siehe [Chapters]).
     */
    fun chapterDeleteDialog(onStart: () -> Unit = {}) {
        val s = a.session ?: return
        if (s.rd.outline.isEmpty()) { Toast.makeText(a, tr("Diese PDF hat keine Gliederung."), Toast.LENGTH_LONG).show(); return }
        // V41: Seiten der Kapitel ergeben sich aus dem Text der PDF – bei Bedarf erst vorbereiten
        if (!s.reflowReady) { a.withReadingText(tr("Seiten werden zugeordnet …")) { chapterDeleteDialog(onStart) }; return }
        val outline = s.rd.outline
        val n = s.pageBoxes.size
        val picked = HashSet<Int>()
        val boxes = ArrayList<CheckBox>()
        val summary = TextView(a).apply { setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium); setPadding(ui.dp(24f), ui.dp(10f), ui.dp(24f), 0) }
        var plan = Chapters.Plan(emptyList(), emptySet(), emptyList())
        var okButton: android.widget.Button? = null
        fun pagesText(list: List<Int>): String {
            val parts = ArrayList<String>(); var i = 0
            while (i < list.size) { var j = i; while (j + 1 < list.size && list[j + 1] == list[j] + 1) j++; parts.add(if (j > i) "${list[i] + 1}–${list[j] + 1}" else "${list[i] + 1}"); i = j + 1 }
            return parts.joinToString(", ")
        }
        var updating = false
        fun update() {
            plan = Chapters.plan(s.rd, outline, n, picked)
            val shown = plan.entries
            updating = true
            for ((i, cb) in boxes.withIndex()) { cb.isChecked = i in shown; cb.isEnabled = i in picked || i !in shown }
            updating = false
            val del = plan.pages
            summary.text = when {
                picked.isEmpty() -> tr("Gliederungspunkte antippen. Unterpunkte werden mitgelöscht.")
                del.size >= n -> tr("Mindestens eine Seite muss bleiben.")
                else -> buildString {
                    append(if (del.isEmpty()) tr("Keine ganze Seite betroffen") else tr("{1} {2} löschen ({3})", del.size, if (del.size == 1) tr("Seite") else tr("Seiten"), pagesText(del)))
                    append(tr(" · {1} {2} entfernen", shown.size, if (shown.size == 1) tr("Gliederungspunkt") else tr("Gliederungspunkte")))
                    if (plan.shared.isNotEmpty()) append(tr("\n{1} – dort steht auch ein anderes Kapitel.", if (plan.shared.size == 1) tr("Seite {1} bleibt", plan.shared[0] + 1) else tr("Seiten {1} bleiben", pagesText(plan.shared))))
                }
            }
            okButton?.isEnabled = picked.isNotEmpty() && del.size < n
        }
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12f), 0, ui.dp(16f), 0) }
        for ((i, e) in outline.withIndex()) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(4f + 18f * e.level.coerceAtMost(6)), 0, 0, 0) }
            val cb = CheckBox(a).apply { text = e.title.ifBlank { tr("(ohne Titel)") }; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                setOnCheckedChangeListener { _, on -> if (updating) return@setOnCheckedChangeListener; if (on) picked.add(i) else picked.remove(i); update() } }
            boxes.add(cb)
            row.addView(cb, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(a).apply { text = if (e.page >= 0) "S. ${s.pageLabel(e.page)}" else "–"; setTextColor(Xo.TEXT2); setPadding(ui.dp(8f), 0, 0, 0) })
            list.addView(row)
        }
        val maxH = (a.resources.displayMetrics.heightPixels * 0.55f).toInt()
        val scroll = object : android.widget.ScrollView(a) {
            override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
        }.apply { addView(list) }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(scroll); addView(summary) }
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Seiten aus Kapitel löschen")).setView(col)
            .setPositiveButton(tr("Löschen")) { _, _ ->
                val p = plan
                if (picked.isEmpty() || p.pages.size >= n) return@setPositiveButton
                onStart()
                deleteChapters(p, outline.size)
            }.setNegativeButton(tr("Abbrechen"), null).show()
        last = d
        okButton = d.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        update()
    }

    /** Seiten und Gliederungspunkte in einem Umbau löschen; danach zur neuen ersten Seite (wie V19). */
    private fun deleteChapters(p: Chapters.Plan, outlineSize: Int) {
        val s = a.session ?: return
        val gone = p.pages.toHashSet()
        val keep = (0 until s.pageBoxes.size).filter { it !in gone }.map { PageOps.Item(PageOps.Src.Own(it)) }
        val label = if (p.pages.isEmpty()) tr("Gliederungspunkte entfernt") else if (p.pages.size == 1) tr("1 Seite aus Kapitel gelöscht") else tr("{1} Seiten aus Kapitel gelöscht", p.pages.size)
        a.lifecycleScope.launch {
            a.pageAfterReload = if (p.pages.isNotEmpty()) 0 else null
            try {
                val ok = s.restructure(label) { doc ->
                    val nodes = PageOps.readOutline(doc)
                    fun count(l: List<PageOps.ONode>): Int = l.sumOf { 1 + count(it.children) }
                    check(count(nodes) == outlineSize) { tr("Gliederung hat sich geändert") }
                    fun prune(l: MutableList<PageOps.ONode>) { l.removeAll { it.originalIndex in p.entries }; l.forEach { prune(it.children) } }
                    prune(nodes)
                    PageOps.writeOutline(doc, nodes)
                    if (p.pages.isNotEmpty()) PageOps.apply(doc, keep) { DebugLog.i(it) }
                }
                if (!ok) snack(tr("{1} nicht möglich (Schreibrecht?).", label)).show()
            } finally { a.pageAfterReload = null }
        }
    }

    companion object { /** zuletzt geöffneter Dialog (für Tests) */ var last: android.app.Dialog? = null }

    /** V46: zuletzt geöffneter Gliederungseditor (für Tests). */
    internal var lastEditor: OutlineEditor? = null

    // ================================================================== Gliederung bearbeiten

    /** [auto] = V46: gleich „Gliederung automatisch erstellen“ anbieten. */
    fun outlineEditor(expanded: Set<Int>? = null, auto: Boolean = false, onFinished: (Set<Int>) -> Unit = {}) {
        val session = a.session ?: return
        a.lifecycleScope.launch {
            val outline = session.rd.outline
            val nodes = session.withDoc(PageOps::readOutline) ?: return@launch
            if (!a.isFinishing && session === a.session && outline === session.rd.outline) {
                OutlineEditor(a, session, outline, nodes, expanded, onFinished).also { lastEditor = it }.show(auto)
            }
        }
    }
}
