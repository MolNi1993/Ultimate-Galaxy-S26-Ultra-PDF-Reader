package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.ReaderImages
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.TimeUnit

/** V42: Bilder im Lesemodus – an ihrer Stelle, Größen Original / Angepasst / Miniatur / Prozent, Vollbild, abschaltbar. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V42Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putString("default_view", "reflow").commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        DocSession.knownPasswords.clear()
        org.robolectric.shadows.ShadowLog.stream = null
    }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun prefs() = PreferenceManager.getDefaultSharedPreferences(ctx)

    private fun solid(w: Int, h: Int, c: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(c) }

    /** S.1: Text, magentafarbenes Bild (200 × 120 pt) zwischen Absatz 2 und 3, ein kleines Symbol (16 pt); S.2: nur ein Foto; S.3: Text, blaues Bild am Ende. */
    private fun imagePdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val red = LosslessFactory.createFromImage(d, solid(100, 60, Color.rgb(210, 20, 210)))   // Magenta: unabhängig von der Kanalreihenfolge im Test
            val icon = LosslessFactory.createFromImage(d, solid(16, 16, Color.rgb(20, 160, 20)))
            val photo = LosslessFactory.createFromImage(d, solid(120, 170, Color.rgb(250, 190, 30)))
            val blue = LosslessFactory.createFromImage(d, solid(80, 80, Color.rgb(20, 60, 230)))
            fun para(cs: PDPageContentStream, y: Float, t: String) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, y); cs.showText(t); cs.endText() }
            val p1 = PDPage(PDRectangle.A4); d.addPage(p1)
            PDPageContentStream(d, p1).use { cs ->
                para(cs, 760f, "Absatz eins auf Seite eins.")
                para(cs, 700f, "Absatz zwei auf Seite eins.")
                cs.drawImage(red, 120f, 540f, 200f, 120f)
                cs.drawImage(icon, 400f, 600f, 16f, 16f)
                para(cs, 500f, "Absatz drei unter dem Bild.")
                para(cs, 440f, "Absatz vier auf Seite eins.")
            }
            val p2 = PDPage(PDRectangle.A4); d.addPage(p2)
            PDPageContentStream(d, p2).use { cs -> cs.drawImage(photo, 0f, 0f, 595f, 842f) }
            val p3 = PDPage(PDRectangle.A4); d.addPage(p3)
            PDPageContentStream(d, p3).use { cs ->
                para(cs, 760f, "Seite drei beginnt hier.")
                para(cs, 700f, "Letzter Absatz der Datei.")
                cs.drawImage(blue, 200f, 400f, 150f, 150f)
            }
            d.save(f)
        }
        return f
    }

    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true && a.session!!.reflowReady })
        idle(400)
        return a
    }

    /** Liste zeichnen, bis alle Bildlagen gelesen und die Bildausschnitte fertig sind. */
    private fun settle(a: ReaderActivity, pages: Int = 3): Bitmap {
        val b = Bitmap.createBitmap(a.reader.width.coerceAtLeast(1), a.reader.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        assertTrue(waitUntil(60) { a.reader.requestLayout(); idle(50); a.readerImages.loadedPages.containsAll((0 until pages).toList()) })
        repeat(6) { a.reader.draw(Canvas(b)); waitUntil(1) { false } }
        a.reader.draw(Canvas(b))
        return b
    }
    private fun shot(v: View, name: String) {
        val b = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun tap(a: ReaderActivity, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val d = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0); a.reader.dispatchTouchEvent(d); d.recycle()
        idle(40)
        val u = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0); a.reader.dispatchTouchEvent(u); u.recycle()
        idle(400)
    }

    @Test fun imagesInReadingModeAtTheirPlace() {
        val a = open(imagePdf("V42_Bilder.pdf"))
        val s = a.session!!
        assertFalse(a.pageMode)
        val bmp = settle(a)
        val im = a.readerImages
        val all = im.allImages()
        assertEquals("rotes Bild, Foto-Seite, blaues Bild – Symbol ausgelassen: ${all.map { it.page to it.disp }}", listOf(0, 1, 2), all.map { it.page })
        // rotes Bild vor „Absatz drei“, Foto vor „Seite drei“, blaues nach dem letzten Absatz
        val p3 = s.rd.paras.indexOfFirst { s.rd.text.substring(it.start, it.end).startsWith("Absatz drei") }
        val s3 = s.rd.paras.indexOfFirst { s.rd.text.substring(it.start, it.end).startsWith("Seite drei") }
        assertEquals(listOf(0), im.imagesBefore(p3).map { it.page })
        assertEquals(listOf(1), im.imagesBefore(s3).map { it.page })
        assertEquals(listOf(2), im.imagesBefore(s.rd.paras.size).map { it.page })
        // Original: Anteil an der Seitenbreite (200 / 595)
        val cw = a.reader.width - 2 * a.adapter.style.marginPx
        val red = all.first { it.page == 0 }
        val (w, h) = im.sizeOf(red, cw, a.reader.height)
        assertEquals(200f / 595f * cw, w, 2f); assertEquals(w * 0.6f, h, 2f)
        // gezeichnet (rot) über dem Absatz
        val r = im.lastDrawn().first { it.second.page == 0 }.first
        val px = bmp.getPixel(r.centerX().toInt(), r.centerY().toInt())
        assertTrue("Bildfarbe: ${Integer.toHexString(px)}", Color.red(px) > 170 && Color.green(px) < 90 && Color.blue(px) > 170)
        val v3 = (0 until a.reader.childCount).map { a.reader.getChildAt(it) }.first { a.reader.getChildAdapterPosition(it) == p3 }
        assertTrue("Bild über dem Absatz", r.bottom <= v3.top + 1)
        File(out, "v42_01_lesemodus_bilder.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // Antippen: Vollbild
        tap(a, r.centerX(), r.centerY())
        assertTrue(im.lastViewer?.isShowing == true)
        waitUntil(3) { false }
        shot(im.lastViewer!!.window!!.decorView, "v42_02_vollbild.png")
        im.lastViewer!!.dismiss(); idle(100)
    }

    @Test fun sizeModesThumbnailAndPercent() {
        val a = open(imagePdf("V42_Groessen.pdf"))
        settle(a)
        val im = a.readerImages
        val cw = a.reader.width - 2 * a.adapter.style.marginPx
        val sh = a.reader.height
        val red = im.allImages().first { it.page == 0 }
        val orig = 200f / 595f * cw
        val d = a.resources.displayMetrics.density
        // Angepasst: Spaltenbreite
        prefs().edit().putString("reader_image_size", "fit").commit(); a.applyStyle(true); idle(100)
        assertEquals(ReaderImages.Size.FIT, im.size)
        assertEquals(cw.toFloat(), im.sizeOf(red, cw, sh).first, 1f)
        // Prozent: 50 % der Originalgröße
        prefs().edit().putString("reader_image_size", "percent").putInt("reader_image_percent", 50).commit(); a.applyStyle(true); idle(100)
        assertEquals(orig * 0.5f, im.sizeOf(red, cw, sh).first, 2f)
        prefs().edit().putInt("reader_image_percent", 400).commit(); a.applyStyle(true); idle(100)
        assertEquals("höchstens Spaltenbreite", cw.toFloat(), im.sizeOf(red, cw, sh).first, 1f)
        // Miniatur: 72 dp hoch, Antippen klappt auf (Spaltenbreite) und wieder zu
        prefs().edit().putString("reader_image_size", "thumb").commit(); a.applyStyle(true); idle(100)
        assertEquals(72f * d, im.sizeOf(red, cw, sh).second, 1f)
        val b = settle(a)
        File(out, "v42_03_miniaturen.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val r = im.lastDrawn().first { it.second.page == 0 }.first
        tap(a, r.centerX(), r.centerY())
        assertTrue(red.key in im.expanded)
        assertEquals(cw.toFloat(), im.sizeOf(red, cw, sh).first, 1f)
        assertNull("kein Vollbild bei Miniaturen", im.lastViewer)
        val b2 = settle(a)
        File(out, "v42_04_miniatur_aufgeklappt.png").outputStream().use { b2.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val r2 = im.lastDrawn().first { it.second.page == 0 }.first
        tap(a, r2.centerX(), r2.centerY())
        assertFalse(red.key in im.expanded)
        // aus: kein Platz, nichts gezeichnet
        prefs().edit().putBoolean("reader_images", false).commit(); a.applyStyle(true); idle(100)
        settle(a)
        assertTrue(im.lastDrawn().isEmpty())
        assertEquals(0, im.topExtra(1, a.reader))
    }

    @Test fun viewSheetHasImageControls() {
        val a = open(imagePdf("V42_Blatt.pdf"))
        a.dialogs.viewSheet(); idle(300)
        val (sw, sizes, pct) = a.dialogs.lastImageControls!!
        assertTrue(sw.isChecked)
        assertEquals(View.GONE, pct.visibility)
        val ids = (0 until sizes.childCount).map { sizes.getChildAt(it) as com.google.android.material.button.MaterialButton }
        assertEquals(listOf("Original", "Angepasst", "Miniatur", "Prozent"), ids.map { it.text.toString() })
        ids[3].performClick(); idle(100)
        assertEquals("percent", prefs().getString("reader_image_size", null))
        assertEquals(View.VISIBLE, pct.visibility)
        assertEquals(ReaderImages.Size.PERCENT, a.readerImages.size)
        sw.isChecked = false; idle(100)
        assertFalse(prefs().getBoolean("reader_images", true))
        assertEquals(View.GONE, sizes.visibility)
        assertFalse(a.readerImages.enabled)
    }
}
