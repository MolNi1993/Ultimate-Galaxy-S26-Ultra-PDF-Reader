package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.io.DebugLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * V39 (Punkt 5, Videos 5a/5b): Werkzeug „Kamera“ in „Einfügen“.
 *
 * 1. Dokumentscanner der Google Play-Dienste (nur wenn mitgebaut, siehe [DocScanner]): Rahmen erkennen, automatische oder manuelle
 *    Aufnahme, Ecken anpassen, Zuschneiden und drehen, Filter, Säubern, mehrere Seiten, Import aus der Galerie.
 * 2. Kontrollseite „Scannen Sie <Datum>“: Seiten blättern, „Nach links“/„Nach rechts“ drehen, „Löschen“.
 * 3. „SPEICHERN“ fügt die Seiten hinter der aktuellen Seite ein (Rückgängig über den Pfeil).
 *
 * Ohne Play-Dienste (oder wenn der Scanner nicht startet) öffnet die Kamera-App für ein einzelnes Foto.
 */
class ScanUi(private val a: ReaderActivity) {

    /** Gescannte Seite: Bilddatei im App-Speicher und Drehung (0/90/180/270). */
    data class Page(val file: File, var rotate: Int = 0)

    val pages = ArrayList<Page>()
    var index = 0
        private set
    var dialog: Dialog? = null
        private set
    private var photoFile: File? = null

    /** Für Tests: statt des Scanners diese Bilder liefern. */
    companion object { var testImages: (() -> List<Uri>)? = null }

    private fun dir() = File(a.cacheDir, "scan").apply { mkdirs() }

    fun start() {
        val s = a.session ?: return
        if (s.pageBoxes.isEmpty()) return
        testImages?.let { got(it()); return }
        DocScanner.start(a) { e -> if (e != null) DebugLog.w("Scanner nicht verfügbar: $e"); cameraFallback() }
    }

    /** Ergebnis des Scanners. */
    fun onScanResult(res: ActivityResult) {
        if (res.resultCode != android.app.Activity.RESULT_OK) return
        val uris = DocScanner.pages(res.data)
        if (uris.isEmpty()) { snack(tr("Keine Seiten gescannt.")).show(); return }
        got(uris)
    }

    /** Ersatz: Kamera-App für ein Foto (ohne Zuschneiden). */
    private fun cameraFallback() {
        val f = File(dir(), "foto_${System.currentTimeMillis()}.jpg")
        photoFile = f
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
        try { a.takePhoto.launch(uri) } catch (e: Exception) { DebugLog.e("Kamera", e); snack(tr("Keine Kamera-App verfügbar.")).show() }
    }

    fun onPhoto(ok: Boolean) {
        val f = photoFile.also { photoFile = null } ?: return
        if (!ok || !f.exists() || f.length() == 0L) return
        got(listOf(Uri.fromFile(f)))
    }

    /** Bilder in den App-Speicher kopieren und die Kontrollseite zeigen. */
    private fun got(uris: List<Uri>) {
        a.lifecycleScope.launch {
            val files = withContext(Dispatchers.IO) {
                uris.mapIndexedNotNull { i, u ->
                    try {
                        val f = File(dir(), "seite_${System.currentTimeMillis()}_$i.jpg")
                        if (u.scheme == "file" && u.path == f.path) f else {
                            (if (u.scheme == "file") File(u.path!!).inputStream() else a.contentResolver.openInputStream(u))!!.use { inp -> f.outputStream().use { inp.copyTo(it) } }
                            f
                        }
                    } catch (e: Exception) { DebugLog.e("Scan-Seite", e); null }
                }
            }
            if (files.isEmpty()) { snack(tr("Die gescannten Seiten konnten nicht gelesen werden.")).show(); return@launch }
            pages.clear(); pages.addAll(files.map { Page(it) }); index = 0
            DebugLog.i("Gescannt: ${pages.size} Seite(n)")
            showReview()
        }
    }

    private lateinit var img: ImageView
    private lateinit var counter: TextView

    /** Kontrollseite wie Xodo: Titel mit Datum, Nach links / Nach rechts / Löschen, Blättern, SPEICHERN. */
    private fun showReview() {
        val d = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp = a.resources.displayMetrics.density
        fun px(v: Float) = (v * dp).toInt()
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG) }
        val head = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(8f), px(8f), px(8f), px(4f)) }
        head.addView(Xo.iconButton(a, LineIcon(a, Ic.BACK, Xo.TEXT, 24f), tr("Zurück"), 44f) { d.dismiss() })
        head.addView(TextView(a).apply {
            text = tr("Scannen Sie {1}", SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date())); textSize = 20f; setTextColor(Xo.TEXT)
            typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(px(8f), 0, 0, 0)
        })
        root.addView(head)
        val acts = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun act(ic: Ic, label: String, run: () -> Unit) = acts.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; contentDescription = label
            background = Xo.ripple(a, radiusDp = 10f); setPadding(px(14f), px(4f), px(14f), px(4f))
            addView(ImageView(a).apply { setImageDrawable(LineIcon(a, ic, Xo.TEXT, 24f)) }, LinearLayout.LayoutParams(px(26f), px(26f)))
            addView(TextView(a).apply { text = label; textSize = 13f; setTextColor(Xo.TEXT) })
            setOnClickListener { run() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        act(Ic.ROTATE_L, tr("Nach links")) { rotate(-90) }
        act(Ic.ROTATE, tr("Nach rechts")) { rotate(90) }
        act(Ic.TRASH, tr("Löschen")) { deleteCurrent() }
        root.addView(acts)
        img = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(px(16f), px(12f), px(16f), px(12f)); contentDescription = tr("Gescannte Seite") }
        root.addView(FrameLayout(a).apply { addView(img, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        nav.addView(Xo.iconButton(a, LineIcon(a, Ic.BACK, Xo.TEXT, 18f), tr("Vorige Seite"), 40f) { go(-1) })
        counter = TextView(a).apply { textSize = 15f; setTextColor(Xo.TEXT); setPadding(px(10f), 0, px(10f), 0) }
        nav.addView(counter)
        nav.addView(Xo.iconButton(a, LineIcon(a, Ic.CHEV_RIGHT, Xo.TEXT, 18f), tr("Nächste Seite"), 40f) { go(1) })
        root.addView(nav)
        root.addView(TextView(a).apply {
            text = tr("SPEICHERN"); textSize = 16f; gravity = Gravity.CENTER; setTextColor(android.graphics.Color.WHITE)
            typeface = android.graphics.Typeface.DEFAULT_BOLD; contentDescription = tr("Speichern")
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 24 * dp; setColor(Xo.ACCENT) }
            setOnClickListener { save() }
        }, LinearLayout.LayoutParams(-1, px(48f)).apply { setMargins(px(16f), px(8f), px(16f), px(16f)) })
        d.setContentView(root)
        dialog = d
        d.show()
        refresh()
    }

    private fun go(dir: Int) { if (pages.isEmpty()) return; index = (index + dir).coerceIn(0, pages.size - 1); refresh() }

    fun rotate(deg: Int) { pages.getOrNull(index)?.let { it.rotate = ((it.rotate + deg) % 360 + 360) % 360; refresh() } }

    fun deleteCurrent() {
        if (pages.isEmpty()) return
        pages.removeAt(index)
        if (pages.isEmpty()) { dialog?.dismiss(); snack(tr("Alle gescannten Seiten verworfen.")).show(); return }
        index = index.coerceAtMost(pages.size - 1)
        refresh()
    }

    private fun refresh() {
        val p = pages.getOrNull(index) ?: return
        counter.text = "${index + 1} / ${pages.size}"
        val bmp = decode(p.file, 1400) ?: return
        img.setImageBitmap(if (p.rotate != 0) Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(p.rotate.toFloat()) }, true) else bmp)
    }

    private fun decode(f: File, max: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var smp = 1; while (o.outWidth / smp > max || o.outHeight / smp > max) smp *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = smp })
    }

    /** Seiten hinter der aktuellen Seite einfügen. */
    fun save() {
        val s = a.session ?: return
        if (pages.isEmpty()) return
        val after = a.currentPage().coerceIn(0, s.pageBoxes.size - 1)
        val items = pages.toList()
        dialog?.dismiss()
        a.lifecycleScope.launch {
            val label = if (items.size == 1) tr("Gescannte Seite eingefügt") else tr("{1} gescannte Seiten eingefügt", items.size)
            val ok = s.restructure(label) { doc ->
                val n = doc.numberOfPages
                val plan = ArrayList<PageOps.Item>()
                for (i in 0 until n) {
                    plan.add(PageOps.Item(PageOps.Src.Own(i)))
                    if (i == after) for (p in items) plan.add(PageOps.Item(PageOps.Src.Image(p.file), rotate = p.rotate))
                }
                PageOps.apply(doc, plan, image = { decode(it, 2400) }) { DebugLog.i(it) }
            }
            if (!ok || a.session !== s) { snack(tr("Einfügen nicht möglich.")).show(); return@launch }
            DebugLog.i("$label nach Seite ${after + 1}")
            a.goToPage(after + 1)
            a.readerNotice(a.pages, tr("{1} (ab Seite {2})", label, after + 2), 3500) { setAction(tr("Rückgängig")) { a.undoAny() } }
        }
    }

    private fun snack(msg: String) = Snackbar.make(a.pages, msg, 3500)

}
