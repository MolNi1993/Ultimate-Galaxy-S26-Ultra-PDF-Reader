package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.DefaultResourceCache
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import open.pdfreader.ultimate.core.ReflowExtractor
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import org.junit.After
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

/**
 * V30: Absturz (OutOfMemoryError) bei Seite ≈ 71 eines gescannten Buches mit Texterkennung (155 MB, 314 Seiten).
 * Ursache: Die Lesemodus-Vorbereitung hielt jede geladene Schrift fest; solche PDFs haben je Seite eine eigene
 * OCR-Schrift („HiddenHorzOCR“) mit ≈ 25 000 Unicode-Einträgen → ≈ 7 MB je Seite. Zusätzlich: Seiten werden bei
 * Speichermangel einzeln ausgelassen statt die App abstürzen zu lassen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V30Test {
    private lateinit var ctx: Context

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        ReflowExtractor.testFailPage = null
    }
    @After fun done() { ReflowExtractor.testFailPage = null }

    private fun idle(ms: Long = 25) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun usedMb(): Long { repeat(3) { System.gc(); Thread.sleep(40) }; val r = Runtime.getRuntime(); return (r.totalMemory() - r.freeMemory()) shr 20 }

    private fun n(s: String) = COSName.getPDFName(s)

    /** Wie die gescannten Bücher: jede Seite hat ihre eigene Type0-OCR-Schrift mit Identitäts-ToUnicode (96 × 256 Einträge). */
    private fun ocrBook(name: String, pages: Int): File {
        val cmap = buildString {
            append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n")
            append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n")
            append("1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n96 beginbfrange\n")
            for (i in 0 until 96) append("<%02X00> <%02XFF> <%02X00>\n".format(i, i, i))
            append("endbfrange\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        }.toByteArray(Charsets.US_ASCII)
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            for (p in 1..pages) {
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                val tu = d.document.createCOSStream().also { s -> s.createOutputStream().use { it.write(cmap) } }
                val fd = COSDictionary().apply {
                    setName(n("Type"), "FontDescriptor"); setName(n("FontName"), "HiddenHorzOCR"); setInt(n("Flags"), 4)
                    setItem(n("FontBBox"), COSArray().apply { listOf(0, -250, 1000, 1000).forEach { add(COSInteger.get(it.toLong())) } })
                    setInt(n("Ascent"), 1000); setInt(n("Descent"), -250); setInt(n("CapHeight"), 1000); setInt(n("ItalicAngle"), 0); setInt(n("StemV"), 100)
                }
                val cid = COSDictionary().apply {
                    setName(n("Type"), "Font"); setName(n("Subtype"), "CIDFontType2"); setName(n("BaseFont"), "HiddenHorzOCR")
                    setItem(n("CIDSystemInfo"), COSDictionary().apply { setString(n("Registry"), "Adobe"); setString(n("Ordering"), "Identity"); setInt(n("Supplement"), 0) })
                    setItem(n("FontDescriptor"), fd); setInt(n("DW"), 500)
                }
                val font = COSDictionary().apply {
                    setName(n("Type"), "Font"); setName(n("Subtype"), "Type0"); setName(n("BaseFont"), "HiddenHorzOCR")
                    setName(n("Encoding"), "Identity-H"); setItem(n("DescendantFonts"), COSArray().apply { add(cid) }); setItem(n("ToUnicode"), tu)
                }
                page.resources = PDResources().also { it.cosObject.setItem(n("Font"), COSDictionary().apply { setItem(n("C0_0"), font) }) }
                val content = buildString {
                    for (l in 0 until 4) {
                        val words = "Seite$p Zeile$l la presse régionale"
                        append("BT /C0_0 11 Tf 60 ${760 - l * 16} Td <").append(words.map { "%04X".format(it.code) }.joinToString("")).append("> Tj ET\n")
                    }
                }
                page.cosObject.setItem(n("Contents"), d.document.createCOSStream().also { s -> s.createOutputStream().use { it.write(content.toByteArray(Charsets.US_ASCII)) } })
            }
            d.save(f)
        }
        return f
    }

    // ==================================================================== Ursache: Schriften wurden festgehalten

    @Test fun ocrFontsAreNotKeptDuringExtraction() {
        val f = ocrBook("ocr60.pdf", 60)
        PDDocument.load(f, MemoryUsageSetting.setupMixed(24L * 1024 * 1024)).use { doc ->
            // PdfBox' eigener (weicher) Schriftzwischenspeicher würde die Messung verfälschen
            doc.resourceCache = object : DefaultResourceCache() { override fun put(indirect: COSObject, font: PDFont) {} }
            var at10 = -1L; var atEnd = -1L
            val rd = ReflowExtractor(doc).extract { p, total -> if (p == 10) at10 = usedMb(); if (p == total - 1) atEnd = usedMb() }
            val growth = atEnd - at10
            println("Speicher Seite 11: $at10 MB, Seite 60: $atEnd MB (+$growth MB)")
            assertTrue("Speicher wächst je Seite (+$growth MB für 49 Seiten)", growth < 40)
            assertTrue(rd.text.contains("Seite1 Zeile0 la presse régionale"))
            assertTrue(rd.text.contains("Seite60 Zeile3 la presse régionale"))
        }
    }

    // ==================================================================== Absicherung: Seite auslassen statt Absturz

    @Test fun pageWithoutMemoryIsSkippedInsteadOfCrash() {
        val f = ocrBook("ocr6.pdf", 6)
        PDDocument.load(f).use { doc ->
            ReflowExtractor.testFailPage = { if (it == 2) throw OutOfMemoryError("Test") }
            val ex = ReflowExtractor(doc)
            val rd = ex.extract()
            assertEquals(listOf(2), ex.skipped)
            for (p in listOf(1, 2, 4, 5, 6)) assertTrue("Seite $p", rd.text.contains("Seite$p Zeile0"))
            assertFalse(rd.text.contains("Seite3"))
        }
        PDDocument.load(f).use { doc ->
            // dreimal in Folge zu wenig Speicher → Rest auslassen (kein endloses Weiterprobieren)
            val tried = ArrayList<Int>()
            ReflowExtractor.testFailPage = { tried.add(it); if (it >= 1) throw OutOfMemoryError("Test") }
            val ex = ReflowExtractor(doc)
            val rd = ex.extract()
            assertEquals(listOf(0, 1, 2, 3), tried)
            assertEquals(listOf(1, 2, 3, 4, 5), ex.skipped)
            assertTrue(rd.text.contains("Seite1 Zeile3"))
            assertFalse(rd.text.contains("Seite2"))
        }
    }

    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil { a.session?.opened == true })
        idle(300)
        return a
    }

    @Test fun readerOpensWithNoteWhenMemoryRunsShort() {
        File(ctx.filesDir, "reflow").deleteRecursively()
        // eine Seite ohne Speicher: Lesemodus ohne diese Seite, Hinweis, nicht zwischengespeichert
        ReflowExtractor.testFailPage = { if (it == 1) throw OutOfMemoryError("Test") }
        val a = open(ocrBook("ocr_kurz.pdf", 4))
        val s = a.session!!
        assertEquals("Lesemodus unvollständig: Text von 1 Seite(n) fehlt (S. 2).", a.lastReflowNote)
        assertNull(s.reflowNote)
        assertTrue(s.rd.text.contains("Seite1 Zeile0") && s.rd.text.contains("Seite3 Zeile0"))
        assertFalse(s.rd.text.contains("Seite2"))
        assertTrue("unvollständig → nicht zwischengespeichert", File(ctx.filesDir, "reflow").listFiles().orEmpty().isEmpty())

        // gar kein Speicher: PDF öffnet trotzdem in der Seitenansicht
        ReflowExtractor.testFailPage = { throw OutOfMemoryError("Test") }
        val b = open(ocrBook("ocr_leer.pdf", 5))
        assertEquals(0, b.session!!.rd.length)
        assertTrue(b.pageMode)
        assertEquals("Lesemodus unvollständig: Text von 5 Seite(n) fehlt (S. 1–5).", b.lastReflowNote)
    }

    /** Die echte Datei komplett in der App öffnen (nur wenn V30_PDF gesetzt ist; sinnvoll mit 512 MB Heap wie auf dem Gerät). */
    @Test fun realOcrBookOpensInReader() {
        val src = File(System.getenv("V30_PDF") ?: "/nonexistent")
        assumeTrue(src.exists())
        File(ctx.filesDir, "reflow").deleteRecursively()
        val f = File(ctx.cacheDir, "dalf.pdf"); src.copyTo(f, overwrite = true)
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(600) { a.session?.opened == true })
        idle(300)
        val s = a.session!!
        println("Geöffnet: ${s.rd.length} Zeichen, Hinweis ${a.lastReflowNote}, Speicher ${usedMb()} MB von ${Runtime.getRuntime().maxMemory() shr 20} MB")
        assertNull(a.lastReflowNote)
        assertTrue(s.rd.length > 1_000_000)
        a.setPageMode(false); idle(500)
        assertTrue(waitUntil(60) { a.reader.childCount > 0 })
        f.delete()
    }

    /** Messung mit der echten Datei (nur wenn V30_PDF gesetzt ist). */
    @Test fun realOcrBookMemory() {
        val f = File(System.getenv("V30_PDF") ?: "/nonexistent")
        assumeTrue(f.exists())
        val log = StringBuilder("Start ${usedMb()} MB, max ${Runtime.getRuntime().maxMemory() shr 20} MB\n")
        PDDocument.load(f, MemoryUsageSetting.setupMixed(24L * 1024 * 1024)).use { doc ->
            log.append("geladen ${usedMb()} MB\n")
            val t = System.currentTimeMillis()
            val ex = ReflowExtractor(doc) { if (it.startsWith("Extraktion")) log.append("$it, ${usedMb()} MB\n") else log.append(it).append('\n') }
            val rd = ex.extract { p, total -> if (p % 40 == 0 || p == total - 1) log.append("Seite ${p + 1}/$total: ${usedMb()} MB\n") }
            log.append("fertig ${System.currentTimeMillis() - t} ms, ${rd.paras.size} Absätze, ${rd.length} Zeichen, ausgelassen ${ex.skipped}, ${usedMb()} MB\n")
            assertTrue(ex.skipped.isEmpty())
        }
        println(log)
        System.getenv("V30_LOG")?.let { File(it).writeText(log.toString()) }
    }
}
