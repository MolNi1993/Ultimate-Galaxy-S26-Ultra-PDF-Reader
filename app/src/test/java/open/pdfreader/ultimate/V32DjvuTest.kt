package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.io.DjVu
import open.pdfreader.ultimate.io.DjVuNative
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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
import kotlinx.coroutines.launch

/**
 * V32 (Punkt 4): DjVu-Dateien lesen. Die native Bibliothek (DjVuLibre) läuft hier in ihrer Linux-Fassung
 * (Gradle-Aufgabe hostDjvu). Testdatei V32_Test.djvu: S. 1 Text (300 dpi, Textebene), S. 2 Foto (75 dpi),
 * S. 3 Text; Inhaltsverzeichnis „Kapitel 1“ (S. 1) › „Abschnitt 1.1“ (S. 2), „Kapitel 2“ (S. 3).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V32DjvuTest {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        assumeTrue("DjVu-Bibliothek (Linux-Fassung) nicht gebaut", DjVuNative.loaded)
    }

    private fun idle(ms: Long = 25) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun fixture(name: String = "V32_Test.djvu") = File(ctx.cacheDir, name).also { f ->
        Fixtures.stream("V32_Test.djvu").use { i -> f.outputStream().use { i.copyTo(it) } }
    }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun convertsDjvuToPdf() {
        assertTrue(DjVuNative.version().startsWith("DjVuLibre-3.5.30"))
        val f = fixture()
        assertTrue(DjVu.isDjvuFile(f)); assertTrue(DjVu.isDjvuName("a.DJVU")); assertTrue(DjVu.isDjvuName("b.djv")); assertFalse(DjVu.isDjvuName("c.pdf"))
        val pdf = File(ctx.cacheDir, "V32_Test.pdf")
        val steps = ArrayList<Int>()
        val r = DjVu.convertFile(ctx, f, pdf, "V32_Test") { done, total -> assertEquals(3, total); steps.add(done) }
        assertEquals(listOf(1, 2, 3), steps)
        assertEquals(3, r.pages); assertEquals(2, r.textPages); assertTrue(r.failed.isEmpty())
        PDDocument.load(pdf).use { d ->
            assertEquals(3, d.numberOfPages)
            // Seitengröße aus Pixelmaß und dpi: 1240 × 1754 px bei 300 dpi
            assertEquals(1240 * 72f / 300, d.getPage(0).mediaBox.width, 0.1f)
            assertEquals(1754 * 72f / 300, d.getPage(0).mediaBox.height, 0.1f)
            assertEquals(620 * 72f / 75, d.getPage(1).mediaBox.width, 0.1f)
            // Schwarzweiß verlustfrei (G4, volle Auflösung), Foto als JPEG
            val i1 = d.getPage(0).resources.xObjectNames.map { d.getPage(0).resources.getXObject(it) }.filterIsInstance<PDImageXObject>().single()
            assertEquals(COSName.CCITTFAX_DECODE, i1.cosObject.getDictionaryObject(COSName.FILTER))
            assertEquals(1240, i1.width); assertEquals(1754, i1.height)
            val i2 = d.getPage(1).resources.xObjectNames.map { d.getPage(1).resources.getXObject(it) }.filterIsInstance<PDImageXObject>().single()
            assertEquals(COSName.DCT_DECODE, i2.cosObject.getDictionaryObject(COSName.FILTER))
            // Polarität: Schrift schwarz, Rand weiß
            val bmp = i1.image
            assertEquals(0xFFFFFFFF.toInt(), bmp.getPixel(20, 20))
            val blacks = (0 until 300).count { x -> bmp.getPixel(150 + x, 200) and 0xFFFFFF == 0 }
            assertTrue("schwarze Pixel in der Überschrift: $blacks", blacks > 10)
            // unsichtbare Textebene
            val t = PDFTextStripper().getText(d)
            assertTrue(t, t.contains("L'information a été relayée"))
            assertTrue(t, t.contains("débordent «souvent»."))
            assertTrue(t, t.contains("Chapitre deux"))
            // Inhaltsverzeichnis → Gliederung
            val o = PageOps.readOutline(d)
            assertEquals(listOf("Kapitel 1", "Kapitel 2"), o.map { it.title }); assertEquals(listOf(0, 2), o.map { it.page })
            assertEquals("Abschnitt 1.1", o[0].children.single().title); assertEquals(1, o[0].children.single().page)
        }
        // keine DjVu
        try { DjVu.convertFile(ctx, File(ctx.cacheDir, "V32_Test.pdf"), File(ctx.cacheDir, "x.pdf"), "x"); fail() } catch (e: java.io.IOException) { assertTrue(e.message!!.contains("DjVu")) }
    }

    private fun open(f: File, mime: String = "image/vnd.djvu"): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), mime)
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        idle(300)
        return a
    }

    @Test fun readerOpensDjvuAndKeepsMarks() {
        File(ctx.filesDir, "djvu").deleteRecursively()
        val a = open(fixture())
        val s = a.session!!
        // geöffnet wird die PDF-Fassung im App-Speicher; die DjVu bleibt unverändert
        assertEquals("V32_Test.pdf", s.source.name)
        assertTrue(s.source.path!!.startsWith(File(ctx.filesDir, "djvu").path))
        assertEquals(3, s.pageBoxes.size)
        assertTrue(s.rd.text.contains("Les rivières débordent «souvent»."))
        assertEquals(listOf("Kapitel 1", "Abschnitt 1.1", "Kapitel 2"), s.rd.outline.map { it.title })
        // Lesemodus mit Markieren
        a.setPageMode(false); idle(300)
        assertTrue(waitUntil(30) { a.reader.childCount > 0 })
        val o = s.rd.text.indexOf("relayée")
        val m = s.createFromDrag(o, o + "relayée".length)!!
        var saved = false
        open.pdfreader.ultimate.io.DocSession.scope.launch { s.save(force = true); saved = true }
        assertTrue(waitUntil(60) { saved })
        idle(300)
        shot(a.window.decorView, "v32_05_djvu_lesemodus.png")
        a.setPageMode(true); idle(500)
        shot(a.window.decorView, "v32_06_djvu_seitenansicht.png")
        a.finish(); idle(200)
        open.pdfreader.ultimate.ui.Sessions.remove(s.source.uri.toString())

        // erneut öffnen: vorhandene PDF-Fassung samt Markierung
        val b = open(fixture("V32_Test.djvu"))
        assertEquals(s.source.path, b.session!!.source.path)
        assertTrue(b.session!!.marks.any { it.start == m.start && it.end == m.end })
    }

    /** Mit der echten Datei (nur wenn V32_DJVU gesetzt ist). */
    @Test fun realDjvu() {
        val src = File(System.getenv("V32_DJVU") ?: "/nonexistent")
        assumeTrue(src.exists())
        val pdf = File(ctx.cacheDir, "real.pdf")
        val t = System.currentTimeMillis()
        val r = DjVu.convertFile(ctx, src, pdf, "real")
        println("DjVu ${src.name}: ${r.pages} Seiten, Text ${r.textPages}, unlesbar ${r.failed}, ${pdf.length() / 1024} KB, ${System.currentTimeMillis() - t} ms")
        assertTrue(r.failed.isEmpty())
        System.getenv("V32_OUT")?.let { pdf.copyTo(File(it), overwrite = true) }
        // Lesemodus mit der umgewandelten Datei (Seite 13)
        val a = open(pdf, "application/pdf")
        a.setPageMode(false); idle(300)
        assertTrue(waitUntil(60) { a.reader.childCount > 0 })
        a.goToPage(12); idle(800)
        shot(a.window.decorView, "v32_10_djvu_echt_lesemodus.png")
        a.setPageMode(true); idle(300); a.goToPage(12); idle(1500)
        shot(a.window.decorView, "v32_11_djvu_echt_seite.png")
    }
}
