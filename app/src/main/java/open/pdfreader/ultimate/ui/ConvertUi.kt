package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.Convert
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.PdfImages
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.Prefs
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * V39 (Video 6): Leiste „Konvertieren“ wie Xodo – PDF zu Word, PowerPoint, Excel, JPG, PNG, PDF/A, HTML.
 * Seiten wählen („Seitenbereich eingeben“ oder Vorschaubilder antippen), „KONVERTIEREN (n)“, Ziel wählen.
 * Alles offline auf dem Gerät; mehrere Bilder (JPG/PNG) kommen in einen gewählten Ordner.
 */
class ConvertUi(private val a: ReaderActivity) {

    var dialog: Dialog? = null
        private set
    /** Ausgewählte Seiten (0-basiert) im offenen Dialog. */
    val selected = sortedSetOf<Int>()
    var dpi = 150
    /** Letztes Ergebnis (für Tests): Dateiname(n) und Hinweise. */
    var lastResult: String? = null
        private set
    var lastFiles: List<String> = emptyList()
        private set

    companion object {
        /** Für Tests: Ausgabe in eine Datei statt über die Dateiauswahl. */
        var testOutput: ((String) -> File)? = null
        fun ext(t: Tool) = when (t) { Tool.TO_WORD -> "docx"; Tool.TO_PPT -> "pptx"; Tool.TO_EXCEL -> "xlsx"; Tool.TO_JPG -> "jpg"; Tool.TO_PNG -> "png"; Tool.TO_PDFA -> "pdf"; else -> "html" }
        fun mime(t: Tool) = when (t) {
            Tool.TO_WORD -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            Tool.TO_PPT -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            Tool.TO_EXCEL -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            Tool.TO_JPG -> "image/jpeg"; Tool.TO_PNG -> "image/png"; Tool.TO_PDFA -> "application/pdf"; else -> "text/html"
        }
    }

    private var btn: TextView? = null
    private var range: EditText? = null
    private var grid: RecyclerView? = null
    private var internal = false

    fun open(t: Tool) {
        val s = a.session ?: return
        val n = s.pageBoxes.size
        selected.clear()
        if (t == Tool.TO_PDFA) selected.addAll(0 until n)   // PDF/A immer das ganze Dokument
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = a.resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG) }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(8f), px(8f), px(8f), px(4f)) }
        head.addView(Xo.iconButton(a, LineIcon(a, Ic.BACK, Xo.TEXT, 24f), tr("Zurück"), 44f) { d.dismiss() })
        head.addView(TextView(a).apply { text = t.label; textSize = 20f; setTextColor(Xo.TEXT); typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(px(8f), 0, 0, 0) },
            LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(a).apply {
            text = tr("Alle"); textSize = 15f; setTextColor(Xo.ACCENT); setPadding(px(10f), px(8f), px(10f), px(8f)); contentDescription = tr("Alle Seiten")
            setOnClickListener { if (selected.size == n) selected.clear() else { selected.clear(); selected.addAll(0 until n) }; sync(true) }
        })
        root.addView(head)
        val et = EditText(a).apply {
            hint = tr("Seitenbereich eingeben (z. B. 1-5,10,12)"); isSingleLine = true; textSize = 15f; setTextColor(Xo.TEXT); setHintTextColor(Xo.TEXT2)
            contentDescription = tr("Seitenbereich"); inputType = android.text.InputType.TYPE_CLASS_TEXT
            isEnabled = t != Tool.TO_PDFA
        }
        range = et
        root.addView(et, LinearLayout.LayoutParams(-1, -2).apply { setMargins(px(16f), 0, px(16f), px(4f)) })
        if (t == Tool.TO_PDFA) root.addView(Xo.text(a, tr("PDF/A umfasst immer das ganze Dokument."), 13f, Xo.TEXT2, lines = 2).apply { setPadding(px(18f), 0, px(18f), px(4f)) })
        if (t == Tool.TO_JPG || t == Tool.TO_PNG) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), 0, px(16f), px(4f)) }
            row.addView(Xo.text(a, tr("Auflösung:"), 14f, Xo.TEXT2))
            val chips = ArrayList<TextView>()
            for (v in listOf(96, 150, 300)) {
                val c = TextView(a).apply {
                    text = "$v dpi"; textSize = 14f; setPadding(px(12f), px(6f), px(12f), px(6f)); contentDescription = tr("Auflösung {1} dpi", v)
                    setOnClickListener { dpi = v; chips.forEach { ch -> ch.setTextColor(if (ch === this) Xo.ACCENT else Xo.TEXT) } }
                    setTextColor(if (v == dpi) Xo.ACCENT else Xo.TEXT)
                }
                chips.add(c); row.addView(c)
            }
            root.addView(row)
        }
        val rv = RecyclerView(a).apply { layoutManager = GridLayoutManager(a, if (a.resources.configuration.screenWidthDp > 600) 5 else 3) }
        grid = rv
        val q = a.pages.queue
        val cache = HashMap<Int, Bitmap>()
        val bmW = px(110f)
        rv.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = n
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val cell = FrameLayout(a).apply { setPadding(px(6f), px(6f), px(6f), px(6f)) }
                val iv = ImageView(a).apply { id = android.R.id.icon; adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.WHITE) }
                cell.addView(iv, FrameLayout.LayoutParams(-1, -2))
                cell.addView(CheckBox(a).apply { id = android.R.id.checkbox; isClickable = false }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
                cell.addView(TextView(a).apply { id = android.R.id.text1; setTextColor(Color.WHITE); textSize = 13f
                    background = GradientDrawable().apply { cornerRadius = 8 * dp; setColor(0x99000000.toInt()) }; setPadding(px(6f), px(1f), px(6f), px(1f)) },
                    FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = px(4f) })
                return object : RecyclerView.ViewHolder(cell) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val box = s.pageBoxes[pos]
                val iv = h.itemView.findViewById<ImageView>(android.R.id.icon)
                iv.minimumHeight = (bmW * box.dispH / box.dispW).toInt()
                iv.tag = pos; iv.setImageBitmap(cache[pos])
                if (cache[pos] == null) q.thumb(pos, bmW, box.dispW, box.dispH) { b -> if (b != null) { cache[pos] = b; if (iv.tag == pos) iv.setImageBitmap(b) } }
                h.itemView.findViewById<CheckBox>(android.R.id.checkbox).isChecked = pos in selected
                h.itemView.findViewById<TextView>(android.R.id.text1).text = "${pos + 1}"
                h.itemView.contentDescription = tr("Seite {1}", pos + 1)
                h.itemView.setOnClickListener { if (t == Tool.TO_PDFA) return@setOnClickListener; if (!selected.remove(pos)) selected.add(pos); sync(true) }
            }
        }
        root.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(Xo.text(a, tr("Offline auf dem Gerät. {1}", hint(t)), 12.5f, Xo.TEXT2, lines = 3).apply { setPadding(px(18f), px(4f), px(18f), 0) })
        val b = TextView(a).apply {
            textSize = 16f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); typeface = android.graphics.Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply { cornerRadius = 24 * dp; setColor(Xo.ACCENT) }
            setOnClickListener { if (selected.isNotEmpty()) { d.dismiss(); run(t, selected.toList()) } }
        }
        btn = b
        root.addView(b, LinearLayout.LayoutParams(-1, px(48f)).apply { setMargins(px(16f), px(8f), px(16f), px(16f)) })
        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable?) {
                if (internal) return
                val l = PageOps.parseRanges(e.toString(), n)
                if (l != null) { selected.clear(); selected.addAll(l); sync(false) }
            }
        })
        d.setContentView(root)
        dialog = d
        d.show()
        sync(true)
    }

    private fun hint(t: Tool) = when (t) {
        Tool.TO_WORD -> tr("Text, Überschriften, Hervorhebungen und Bilder werden übernommen; komplexe Layouts werden vereinfacht.")
        Tool.TO_EXCEL -> tr("Je Seite ein Tabellenblatt; Textzeilen werden an großen Lücken in Spalten geteilt, Zahlen bleiben Zahlen.")
        Tool.TO_PPT -> tr("Je Seite eine Folie mit dem Seitenbild (samt Anmerkungen).")
        Tool.TO_JPG, Tool.TO_PNG -> tr("Je Seite ein Bild samt Anmerkungen; mehrere Seiten kommen in einen Ordner.")
        Tool.TO_PDFA -> tr("PDF/A-2b mit sRGB-Farbprofil; JavaScript, Anhänge und Ton-Anmerkungen werden entfernt.")
        else -> tr("Eine einzelne HTML-Datei mit Text, Überschriften, Links und Bildern.")
    }

    /** Auswahl ↔ Seitenbereich und Knopf „KONVERTIEREN (n)“. */
    fun sync(updateText: Boolean) {
        btn?.text = tr("KONVERTIEREN ({1})", selected.size)
        btn?.alpha = if (selected.isEmpty()) 0.5f else 1f
        btn?.contentDescription = tr("Konvertieren ({1})", selected.size)
        if (updateText) { internal = true; range?.setText(compact(selected.toList())); internal = false }
        grid?.adapter?.notifyDataSetChanged()
    }

    private fun compact(l: List<Int>): String {
        if (l.isEmpty()) return ""
        val out = ArrayList<String>(); var st = l[0]; var pr = l[0]
        for (x in l.drop(1) + listOf(Int.MIN_VALUE)) {
            if (x == pr + 1) { pr = x; continue }
            out.add(if (st == pr) "${st + 1}" else "${st + 1}-${pr + 1}")
            st = x; pr = x
        }
        return out.joinToString(",")
    }

    // ================================================================== Umwandeln

    fun run(t: Tool, pages: List<Int>) {
        val s = a.session ?: return
        // V40 (Punkt 2): Bei größeren PDFs wird der Lesemodus-Text erst bei Bedarf vorbereitet. Word, Excel und HTML
        // brauchen ihn – bisher brach die Umwandlung dann ab und hinterließ eine leere Datei. Jetzt: erst vorbereiten.
        val needsText = t == Tool.TO_WORD || t == Tool.TO_EXCEL || t == Tool.TO_HTML
        if (needsText && !s.reflowReady) {
            Snackbar.make(a.pages, tr("{1}: Text wird vorbereitet …", t.label), 2500).show()
            a.needReflow { run(t, pages) }
            return
        }
        val name = "${s.source.baseName}${if (pages.size < s.pageBoxes.size && t != Tool.TO_PDFA) "_S${compact(pages).replace(',', '_')}" else ""}"
        if ((t == Tool.TO_JPG || t == Tool.TO_PNG) && pages.size > 1) { toFolder(t, pages, name); return }
        val file = "$name${if (t == Tool.TO_PDFA) "_PDFA" else ""}.${ext(t)}"
        a.lifecycleScope.launch {
            // erst vollständig in eine Arbeitsdatei umwandeln, dann das Ziel wählen und kopieren – nie leere Dateien
            val bar = Snackbar.make(a.pages, tr("{1}: wird umgewandelt …", t.label), Snackbar.LENGTH_INDEFINITE).also { it.show() }
            val tmp = withContext(Dispatchers.IO) {
                val wd = File(a.cacheDir, "konvert_arbeit").apply { mkdirs() }
                // liegengebliebene Arbeitsdateien (Zielauswahl abgebrochen) nach einer Stunde entfernen
                wd.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000L }?.forEach { it.delete() }
                File(wd, "${System.nanoTime()}_$file")
            }
            val info = try {
                produce(t, pages, name, withContext(Dispatchers.IO) { tmp.outputStream() })
            } catch (e: Exception) {
                bar.dismiss(); DebugLog.e(t.label, e); tmp.delete()
                MaterialAlertDialogBuilder(a).setTitle(tr("{1} fehlgeschlagen", t.label)).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                return@launch
            }
            bar.dismiss()
            if (tmp.length() == 0L) {
                tmp.delete()
                MaterialAlertDialogBuilder(a).setTitle(tr("{1} fehlgeschlagen", t.label)).setMessage(tr("Es ist nichts entstanden (leere Datei).")).setPositiveButton("OK", null).show()
                return@launch
            }
            DebugLog.i("${t.label}: $file umgewandelt (${tmp.length()} B, ${pages.size} Seite(n)) ${info ?: ""}")
            target(t, file, mime(t)) { out, done ->
                a.lifecycleScope.launch {
                    try {
                        withContext(Dispatchers.IO) { try { out.use { o -> tmp.inputStream().use { it.copyTo(o) } } } finally { tmp.delete() } }
                        done()
                        lastFiles = listOf(file); lastResult = listOfNotNull(file, info).joinToString(" – ")
                        Snackbar.make(a.pages, listOfNotNull(tr("{1}: „{2}“ gespeichert", t.label, file), info).joinToString(" – "), 7000).show()
                    } catch (e: Exception) {
                        DebugLog.e("${t.label} speichern", e)
                        MaterialAlertDialogBuilder(a).setTitle(tr("Speichern fehlgeschlagen")).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                    }
                }
            }
        }
    }

    /** Ziel einer Datei: Testausgabe, fester Standardordner oder Dateiauswahl. Liefert den Ausgabestrom. */
    private fun target(t: Tool, name: String, mime: String, use: (OutputStream, () -> Unit) -> Unit) {
        testOutput?.let { f -> val file = f(name); val o = file.outputStream(); use(o) { o.close() }; return }
        // V49 (Punkt 13): Speicherort je Werkzeug (Einstellungen › Speicherorte festlegen)
        val uri: Uri? = StorePlaces.direct(a, t, name, mime, a.session?.source?.path)
        if (uri != null) { open(uri, name, use); return }
        a.createAnyDocument(name, mime) { u -> open(u, name, use) }
    }

    private fun open(uri: Uri, name: String, use: (OutputStream, () -> Unit) -> Unit) {
        val o = try { a.contentResolver.openOutputStream(uri, "wt") } catch (e: Exception) { DebugLog.e("Ziel $name", e); null }
        if (o == null) { Snackbar.make(a.pages, tr("„{1}“ kann nicht geschrieben werden.", name), 4000).show(); return }
        use(o) {
            o.close()
            if (name.endsWith(".pdf")) a.lifecycleScope.launch { try { FileStore.addProcessed(a, withContext(Dispatchers.IO) { DocSource.from(a, uri) }, "PDF/A") } catch (_: Exception) {} }
        }
    }

    /** Erzeugt die Datei; Rückgabe: Hinweis für die Meldung. */
    private suspend fun produce(t: Tool, pages: List<Int>, title: String, out: OutputStream): String? {
        val s = a.session ?: throw IllegalStateException(tr("Kein Dokument"))
        return when (t) {
            Tool.TO_WORD, Tool.TO_HTML -> {
                if (!s.reflowReady) throw IllegalStateException(tr("Der Text wird noch vorbereitet – bitte gleich noch einmal versuchen."))
                val imgs = images(pages)
                withContext(Dispatchers.IO) { out.use { o -> if (t == Tool.TO_WORD) Convert.docx(s.rd, pages, imgs, title, o) else Convert.html(s.rd, pages, imgs, title, o) } }
                tr("{1} Seite(n){2}", pages.size, if (imgs.isNotEmpty()) tr(", {1} Bild(er)", imgs.size) else "")
            }
            Tool.TO_EXCEL -> {
                if (!s.reflowReady) throw IllegalStateException(tr("Der Text wird noch vorbereitet – bitte gleich noch einmal versuchen."))
                val sheets = withContext(Dispatchers.Default) { pages.map { p -> tr("Seite {1}", p + 1) to Convert.rows(s.rd, p) } }
                withContext(Dispatchers.IO) { out.use { o -> Convert.xlsx(sheets, title, o) } }
                tr("{1} Tabellenblatt/-blätter, {2} Zeilen", sheets.size, sheets.sumOf { it.second.size })
            }
            Tool.TO_PPT -> {
                val slides = pages.map { p -> pageImage(p, 150, jpeg = true) }
                withContext(Dispatchers.IO) { out.use { o -> Convert.pptx(slides, title, o) } }
                tr("{1} Folie(n)", slides.size)
            }
            Tool.TO_JPG, Tool.TO_PNG -> {
                val img = pageImage(pages.first(), dpi, jpeg = t == Tool.TO_JPG)
                withContext(Dispatchers.IO) { out.use { o -> o.write(img.jpeg) } }
                tr("{1}×{2} Pixel", img.wPx, img.hPx)
            }
            Tool.TO_PDFA -> {
                val f = withContext(Dispatchers.IO) { File(a.cacheDir, "pdfa").apply { mkdirs(); listFiles()?.forEach { it.delete() } } }
                val snap = s.snapshot(File(f, "quelle.pdf"))
                val icc = withContext(Dispatchers.IO) { a.assets.open("srgb.icc").use { it.readBytes() } }
                val notes = withContext(Dispatchers.IO) {
                    com.tom_roush.pdfbox.pdmodel.PDDocument.load(snap, s.password ?: "").use { doc ->
                        val n = Convert.pdfa(doc, icc, title)
                        out.use { o -> doc.save(o) }
                        n
                    }
                }
                if (notes.isEmpty()) "PDF/A-2b" else tr("PDF/A-2b – ") + notes.joinToString("; ")
            }
            else -> null
        }
    }

    /** Mehrere Seiten als Bilder in einen Ordner (Standardordner oder Ordnerwahl). */
    private fun toFolder(t: Tool, pages: List<Int>, name: String) {
        val s = a.session ?: return
        fun write(dir: DocumentFile?, plain: File?) {
            a.lifecycleScope.launch {
                val bar = Snackbar.make(a.pages, tr("{1}: {2} Seiten …", t.label, pages.size), Snackbar.LENGTH_INDEFINITE).also { it.show() }
                val names = ArrayList<String>()
                try {
                    for (p in pages) {
                        val img = pageImage(p, dpi, jpeg = t == Tool.TO_JPG)
                        val fn = "${s.source.baseName}_S${p + 1}.${ext(t)}"
                        withContext(Dispatchers.IO) {
                            if (plain != null) File(plain, fn).writeBytes(img.jpeg)
                            else if (dir == null) { val u = StorePlaces.media(a, fn, mime(t)) ?: throw IllegalStateException(tr("Datei {1} nicht anlegbar", fn)); a.contentResolver.openOutputStream(u, "w")!!.use { it.write(img.jpeg) } }
                            else { val df = dir.createFile(mime(t), fn) ?: throw IllegalStateException(tr("Datei {1} nicht anlegbar", fn)); a.contentResolver.openOutputStream(df.uri, "wt")!!.use { it.write(img.jpeg) } }
                        }
                        names.add(fn)
                    }
                    bar.dismiss()
                    lastFiles = names; lastResult = tr("{1} Bilder", names.size)
                    DebugLog.i("${t.label}: ${names.size} Bilder (${name})")
                    Snackbar.make(a.pages, tr("{1}: {2} Bilder gespeichert ({3})", t.label, names.size, dir?.name ?: plain?.name ?: StorePlaces.where(a, t)), 6000).show()
                } catch (e: Exception) {
                    bar.dismiss(); DebugLog.e(t.label, e)
                    MaterialAlertDialogBuilder(a).setTitle(tr("{1} fehlgeschlagen", t.label)).setMessage(e.message ?: e.toString()).setPositiveButton("OK", null).show()
                }
            }
        }
        testOutput?.let { f -> write(null, f("ordner").apply { mkdirs() }); return }
        // V49 (Punkt 13): Speicherort je Werkzeug; „Galerie“ schreibt jedes Bild nach Bilder/<App-Ordner>
        if (StorePlaces.mode(a, t) == StorePlaces.MEDIA) { write(null, null); return }
        val dir = StorePlaces.directDir(a, t, s.source.path)
        if (dir != null) { write(dir, null); return }
        a.folderPicked = { tree -> DocumentFile.fromTreeUri(a, tree)?.let { write(it, null) } }
        a.pickFolder.launch(null)
    }

    /** Seitenbild samt Anmerkungen (wie auf dem Bildschirm) in [dpiV]. */
    private suspend fun pageImage(p: Int, dpiV: Int, jpeg: Boolean): Convert.Img {
        val s = a.session ?: throw IllegalStateException(tr("Kein Dokument"))
        val box = s.pageBoxes[p]
        val w = (box.dispW / 72f * dpiV).roundToInt().coerceIn(64, 6000)
        val raw = suspendCancellableCoroutine<Bitmap?> { c -> a.pages.queue.thumb(p, w, box.dispW, box.dispH) { b -> c.resume(b) } }
            ?: throw IllegalStateException(tr("Seite {1} konnte nicht gezeichnet werden.", p + 1))
        val bmp = PageOverlay(a, s).paint(p, raw)
        val bytes = withContext(Dispatchers.Default) {
            ByteArrayOutputStream().also { o -> PdfImages.opaque(bmp).compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 90, o) }.toByteArray()
        }
        return Convert.Img(p, bytes, bmp.width, bmp.height, box.dispW, box.dispH, 0f)
    }

    /** Eingebettete Bilder der Seiten (für Word/HTML), höchstens 1600 Pixel Kantenlänge. */
    private suspend fun images(pages: List<Int>): List<Convert.Img> {
        val s = a.session ?: return emptyList()
        return s.withDoc { doc ->
            val out = ArrayList<Convert.Img>()
            for (p in pages) {
                val page = doc.getPage(p)
                val h = page.cropBox.upperRightY
                for (pl in PdfImages.find(page, p)) {
                    if (pl.rect[2] - pl.rect[0] < 40f || pl.rect[3] - pl.rect[1] < 40f) continue
                    val b = PdfImages.bitmap(page, p, pl.index) ?: continue
                    val sc = minOf(1f, 1600f / max(b.width, b.height))
                    val bb = if (sc < 1f) Bitmap.createScaledBitmap(b, (b.width * sc).toInt().coerceAtLeast(1), (b.height * sc).toInt().coerceAtLeast(1), true) else b
                    val bytes = ByteArrayOutputStream().also { bb.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
                    out.add(Convert.Img(p, bytes, bb.width, bb.height, pl.rect[2] - pl.rect[0], pl.rect[3] - pl.rect[1], h - pl.rect[3]))
                    if (out.size > 200) return@withDoc out
                }
            }
            out
        }.orEmpty()
    }
}
