package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.PdfImages
import open.pdfreader.ultimate.io.DebugLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * V39 (Punkt 7): „Ausschnitt als JPEG“ – Bereich des Bildschirms als Bild speichern.
 * - Rechteck: Rahmen aufziehen,
 * - Frei: Umriss zeichnen (außerhalb wird weiß),
 * - Bilder: eingebettete Bilder der sichtbaren Seiten werden umrandet; Antippen speichert das Bild in Originalauflösung.
 * Gespeichert wird unter Bilder/PDF Reader (MediaStore); der Hinweis bietet „Teilen“.
 */
class SnapshotUi(private val a: ReaderActivity) {
    companion object {
        const val RECT = 0; const val FREE = 1; const val IMAGES = 2
        val LABELS = listOf(tr("Rechteck"), tr("Frei"), tr("Bilder"))
        private const val KEY = "snapshot_mode"
    }

    var mode: Int
        get() = PreferenceManager.getDefaultSharedPreferences(a).getInt(KEY, RECT)
        set(v) { PreferenceManager.getDefaultSharedPreferences(a).edit().putInt(KEY, v).apply(); refreshImages() }

    /** Zuletzt gespeichertes Bild (für Tests) und sein Ort. */
    var lastBitmap: Bitmap? = null
        private set
    var lastUri: Uri? = null
        private set
    /** Erkannte Bilder der sichtbaren Seiten: (Seite, Index, Rechteck). */
    var images: List<PdfImages.Placed> = emptyList()
        private set

    fun active() = a.activeTool?.isSnapshot == true

    /** V49 (Punkt 15): Format des aktiven Werkzeugs (JPEG, PNG oder PDF). */
    private val tool: Tool get() = a.activeTool?.takeIf { it.isSnapshot } ?: Tool.SNAPSHOT
    /** Zuletzt gespeicherter Dateiname (für Tests). */
    var lastName: String? = null
        private set

    /** Werkzeug gewählt/abgewählt oder Seite gewechselt: im Modus „Bilder“ die Bilder umranden. */
    fun refreshImages() {
        if (!active() || mode != IMAGES || !a.pageMode) { if (images.isNotEmpty() || a.pages.overlayRects.isNotEmpty()) { images = emptyList(); a.pages.overlayRects = emptyList() }; return }
        val s = a.session ?: return
        val cur = a.currentPage()
        val range = (cur - 1).coerceAtLeast(0)..(cur + 1).coerceAtMost(s.pageBoxes.size - 1)
        a.lifecycleScope.launch {
            val found = s.withDoc { doc -> range.flatMap { p -> PdfImages.find(doc.getPage(p), p) } }.orEmpty()
            if (!active() || mode != IMAGES) return@launch
            images = found
            a.pages.overlayRects = found.map { it.page to it.rect }
            if (found.isEmpty()) a.readerNotice(a.pages, tr("Auf diesen Seiten sind keine eingebetteten Bilder."), 2500)
        }
    }

    /** Rechteck bzw. freier Umriss (Bildschirmkoordinaten der Seitenansicht). */
    fun capture(rect: RectF, lasso: FloatArray?) = captureFrom(a.pages, rect, lasso)

    /** V49 (Punkt 4): Ausschnitt im Lesemodus (Koordinaten der Leseansicht). Leeres Rechteck = nur angetippt. */
    fun captureRead(rect: RectF, lasso: FloatArray?) {
        if (rect.width() < 2f || rect.height() < 2f) { a.readerNotice(a.reader, if (mode == FREE) tr("Umriss um den Bereich zeichnen") else tr("Rahmen um den Bereich aufziehen"), 2200); return }
        captureFrom(a.reader, rect, lasso)
    }

    /** Modus für den Lesemodus: „Bilder“ gilt dort als Rechteck. */
    fun readMode(): Int = if (!active()) -1 else if (mode == FREE) FREE else RECT

    private fun captureFrom(v: android.view.View, rect: RectF, lasso: FloatArray?) {
        val r = RectF(rect); r.intersect(0f, 0f, v.width.toFloat(), v.height.toFloat())
        if (r.width() < 2f || r.height() < 2f) return
        val keep = a.pages.overlayRects
        if (v === a.pages) a.pages.overlayRects = emptyList()
        val bmp = Bitmap.createBitmap(r.width().toInt(), r.height().toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        c.translate(-r.left, -r.top)
        v.draw(c)
        if (v === a.pages) a.pages.overlayRects = keep
        if (lasso != null) {
            val path = Path(); path.moveTo(lasso[0] - r.left, lasso[1] - r.top)
            for (k in 2 until lasso.size - 1 step 2) path.lineTo(lasso[k] - r.left, lasso[k + 1] - r.top)
            path.close(); path.fillType = Path.FillType.INVERSE_WINDING
            Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL })
        }
        save(bmp, if (lasso != null) tr("Freiform") else tr("Ausschnitt"))
    }

    /** Antippen: im Modus „Bilder“ das getroffene Bild exportieren. */
    fun tap(x: Float, y: Float) {
        if (mode != IMAGES) { a.readerNotice(a.pages, if (mode == RECT) tr("Rahmen um den Bereich aufziehen") else tr("Umriss um den Bereich zeichnen"), 2200); return }
        val s = a.session ?: return
        val (p, ux, uy) = a.pages.hitPage(x, y) ?: return
        val img = images.filter { it.page == p && ux >= it.rect[0] && ux <= it.rect[2] && uy >= it.rect[1] && uy <= it.rect[3] }
            .minByOrNull { (it.rect[2] - it.rect[0]) * (it.rect[3] - it.rect[1]) }
        if (img == null) { a.readerNotice(a.pages, tr("Ein umrandetes Bild antippen."), 2200); return }
        a.lifecycleScope.launch {
            val bmp = s.withDoc { doc -> PdfImages.bitmap(doc.getPage(p), p, img.index) }
            if (bmp == null) { a.readerNotice(a.pages, tr("Das Bild konnte nicht gelesen werden."), 2500); return@launch }
            save(bmp, tr("Bild"))
        }
    }

    private fun save(bmp: Bitmap, kind: String) {
        val s = a.session
        val t = tool
        val ext = when (t) { Tool.SNAPSHOT_PNG -> "png"; Tool.SNAPSHOT_PDF -> "pdf"; else -> "jpg" }
        val mime = when (t) { Tool.SNAPSHOT_PNG -> "image/png"; Tool.SNAPSHOT_PDF -> "application/pdf"; else -> "image/jpeg" }
        val base = (s?.source?.name ?: "PDF").substringBeforeLast('.').take(40).replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val name = "${kind}_${base}_S${a.currentPage() + 1}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date())}.$ext"
        lastBitmap = bmp
        lastName = name
        val anchor: android.view.View = if (a.pageMode) a.pages else a.reader
        StorePlaces.create(a, t, name, mime) { uri ->
            a.lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        a.contentResolver.openOutputStream(uri, "w")?.use { out -> write(bmp, t, out) } ?: throw IllegalStateException(tr("kein Ausgabestrom"))
                        true
                    } catch (e: Exception) { DebugLog.e("Ausschnitt speichern", e); false }
                }
                lastUri = if (ok) uri else null
                if (!ok) { a.readerNotice(anchor, tr("Speichern nicht möglich."), 3000); return@launch }
                if (t == Tool.SNAPSHOT_PDF) try {
                    open.pdfreader.ultimate.io.FileStore.addProcessed(a, withContext(Dispatchers.IO) { open.pdfreader.ultimate.io.DocSource.from(a, uri) }, tr("Ausschnitt"))
                } catch (_: Exception) {}
                DebugLog.i("$kind als ${ext.uppercase()}: $name (${bmp.width}×${bmp.height})")
                val where = StorePlaces.where(a, t).ifEmpty { name }
                a.readerNotice(anchor, tr("{1} gespeichert: {2} ({3}×{4})", kind, where, bmp.width, bmp.height), 5000) {
                    setAction(tr("Teilen")) {
                        val share = if (uri.scheme == "file") androidx.core.content.FileProvider.getUriForFile(a, "${a.packageName}.files", File(uri.path!!)) else uri
                        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, share)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Teilen")))
                    }
                }
            }
        }
    }

    /** Bild als JPEG, PNG oder einseitige PDF (Seite in der Größe des Ausschnitts, 72 dpi ≙ Bildschirmpixel × 0,75). */
    private fun write(bmp: Bitmap, t: Tool, out: java.io.OutputStream) {
        when (t) {
            Tool.SNAPSHOT_PNG -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            Tool.SNAPSHOT_PDF -> com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
                val w = bmp.width * 0.75f; val h = bmp.height * 0.75f
                val page = com.tom_roush.pdfbox.pdmodel.PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(w, h))
                doc.addPage(page)
                val img = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(doc, bmp)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { cs -> cs.drawImage(img, 0f, 0f, w, h) }
                doc.save(out)
            }
            else -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
    }
}
