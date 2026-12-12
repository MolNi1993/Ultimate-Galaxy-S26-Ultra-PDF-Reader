package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.documentfile.provider.DocumentFile
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDPageLabelRange
import com.tom_roush.pdfbox.pdmodel.common.PDPageLabels
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationFileAttachment
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.Attachments
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.ReflowExtractor
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.AttachmentsUi
import open.pdfreader.ultimate.ui.DocumentPanel
import open.pdfreader.ultimate.ui.MainActivity
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
import org.junit.After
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * V33: Gliederung sofort speichern (1), Audio-Anhänge abspielen (2), „Anhänge exportieren“ (3),
 * Lesemodus erst bei Bedarf vorbereiten und dauerhaft ablegen, Ordner wählbar (4).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V33Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    @After fun done() { ReflowExtractor.testFailPage = null }

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun clickText(root: View, label: String) { views(root).filterIsInstance<TextView>().first { it.text.toString() == label && it.isClickable && it.isShown }.performClick(); idle(160) }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun <T> run(block: suspend () -> T): T {
        var r: Result<T>? = null
        DocSession.scope.launch { r = runCatching { block() } }
        assertTrue(waitUntil(120) { r != null })
        return r!!.getOrThrow()
    }

    /** Textseiten mit Gliederung (ein Punkt je 10 Seiten); optional eine Textmarkierung auf Seite 2. */
    private fun textPdf(name: String, pages: Int, highlight: Boolean = false): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            for (p in 0 until pages) {
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 20f); cs.newLineAtOffset(60f, 780f); cs.showText("Kapitel ${p / 10 + 1} Seite ${p + 1}"); cs.endText()
                    for (l in 0 until 10) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(60f, 740f - l * 16f); cs.showText("Zeile ${l + 1} auf Seite ${p + 1} mit etwas Inhalt zum Lesen."); cs.endText() }
                }
            }
            if (highlight) {
                val hl = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
                hl.rectangle = PDRectangle(58f, 736f, 250f, 14f)
                hl.quadPoints = floatArrayOf(58f, 750f, 308f, 750f, 58f, 736f, 308f, 736f)
                hl.color = PDColor(floatArrayOf(1f, 0.9f, 0f), PDDeviceRGB.INSTANCE)
                hl.annotationName = "v33-hl"
                d.getPage(1).annotations.add(hl)
            }
            PageOps.writeOutline(d, (0 until pages step 10).map { PageOps.ONode("Kapitel ${it / 10 + 1}", it) })
            d.save(f)
        }
        return f
    }

    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        idle(300)
        return a
    }
    private fun outlineOnDisk(f: File) = PDDocument.load(f).use { PageOps.readOutline(it) }
    private fun titles(n: List<PageOps.ONode>): List<String> = n.flatMap { listOf(it.title) + titles(it.children) }

    // ==================================================================== Punkt 1

    @Test fun outlineChangesAreInstantAndWrittenInBackground() {
        val f = textPdf("V33_Gliederung.pdf", 120)
        sp.edit().putString("default_view", "page").commit()
        val a = open(f)
        val s = a.session!!
        val rdBefore = s.rd
        val diskBefore = f.lastModified()
        val nodes = run { s.withDoc(PageOps::readOutline)!! }
        nodes.add(PageOps.ONode("Neuer Punkt", 55))
        val t0 = System.nanoTime()
        assertTrue(run { s.setOutline("Gliederung gespeichert", nodes, autoSave = false) })
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("V33 setOutline: $ms ms")
        assertTrue("Gliederung ohne Neuladen in $ms ms", ms < 1500)
        assertSame("kein Neuöffnen", rdBefore, s.rd)
        assertTrue(s.rd.outline.any { it.title == "Neuer Punkt" && it.page == 55 })
        assertTrue(s.outlinePending); assertTrue(s.hasPending)
        idle(500)
        assertEquals("Datei wird erst auf Anforderung geschrieben", diskBefore, f.lastModified())
        assertFalse("Neuer Punkt" in titles(outlineOnDisk(f)))
        // Rückgängig: ohne Dateikopie im Speicher
        assertEquals("Gliederung gespeichert", s.structUndoLabel)
        assertTrue(run { s.undoStructure() })
        assertFalse(s.rd.outline.any { it.title == "Neuer Punkt" })
        assertSame(rdBefore, s.rd)
        // erneut, diesmal mit Speichern im Hintergrund
        assertTrue(run { s.setOutline("Gliederung gespeichert", nodes) })
        assertTrue(waitUntil(60) { "Neuer Punkt" in titles(outlineOnDisk(f)) })
        assertTrue(waitUntil(30) { !s.outlinePending && s.state == DocSession.SaveState.SAVED })
        // zum Vergleich: der bisherige Weg über den Umbau (Datei schreiben + neu öffnen)
        val t1 = System.nanoTime()
        assertTrue(run { s.restructure("Vergleich") { PageOps.writeOutline(it, nodes) } })
        println("V33 Umbau (bis V32): ${(System.nanoTime() - t1) / 1_000_000} ms")
        assertNotSame(rdBefore, s.rd)
    }

    @Test fun editorOkAndBackAreQuick() {
        val f = textPdf("V33_Editor.pdf", 60)
        sp.edit().putString("default_view", "page").commit()
        val a = open(f)
        val s = a.session!!
        a.goToPage(14); idle(200)
        a.v4.outlineEditor()
        assertTrue(waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true && ShadowDialog.getLatestDialog() !is AlertDialog })
        idle(260)
        val ed = ShadowDialog.getLatestDialog()
        val root = ed.window!!.decorView
        clickText(root, "Hinzufügen")
        val d = ShadowDialog.getLatestDialog() as AlertDialog
        views(d.window!!.decorView).filterIsInstance<EditText>().first().setText("Lektion 2b")
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        // „Zurück“ sofort danach – wird nicht mehr verschluckt
        (ed as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        assertTrue(waitUntil(20) { !ed.isShowing })
        assertTrue(s.rd.outline.any { it.title == "Lektion 2b" && it.page == 14 })
        assertTrue(waitUntil(60) { "Lektion 2b" in titles(outlineOnDisk(f)) })
        assertTrue(waitUntil(30) { !s.hasPending })
        assertEquals(listOf("Kapitel 1", "Kapitel 2", "Kapitel 3", "Kapitel 4", "Kapitel 5", "Kapitel 6", "Lektion 2b"), titles(outlineOnDisk(f)))
    }

    @Test fun outlineWrittenEvenInAppOnlyMode() {
        val f = textPdf("V33_NurApp.pdf", 12)
        sp.edit().putBoolean("write_pdf", false).putString("default_view", "page").commit()
        val a = open(f)
        val s = a.session!!
        val nodes = run { s.withDoc(PageOps::readOutline)!! }.apply { add(PageOps.ONode("Anhang", 11)) }
        assertTrue(run { s.setOutline("Gliederung gespeichert", nodes) })
        assertTrue(waitUntil(60) { "Anhang" in titles(outlineOnDisk(f)) })
        assertTrue(waitUntil(20) { !s.outlinePending })
    }

    // ==================================================================== Punkte 2 und 3

    private val mp3 = ByteArray(4096) { (it * 7 % 251).toByte() }

    /** 3 Seiten mit Bezeichnungen 7, 8, 9; MP3 als Dokumentanhang („p. 8“), Text-Dateianhang auf S. 3, Ton-Anmerkung auf S. 1. */
    private fun attachmentPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(3) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(60f, 760f); cs.showText("Hörverstehen Seite ${p + 7}"); cs.endText() }
            }
            d.documentCatalog.pageLabels = PDPageLabels(d).apply { setLabelItem(0, PDPageLabelRange().apply { style = PDPageLabelRange.STYLE_DECIMAL; start = 7 }) }
            fun spec(file: String, bytes: ByteArray, mime: String, desc: String) = PDComplexFileSpecification().apply {
                val ef = PDEmbeddedFile(d, bytes.inputStream()); ef.subtype = mime; ef.size = bytes.size
                this.file = file; fileUnicode = file; embeddedFile = ef; embeddedFileUnicode = ef; fileDescription = desc
            }
            val tree = PDEmbeddedFilesNameTreeNode()
            tree.names = mapOf("01 Track.mp3" to spec("01 Track.mp3", mp3, "audio/mpeg", "Piste 01 - p. 8 - La nomophobie"))
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { embeddedFiles = tree }
            d.documentCatalog.cosObject.setName(COSName.PAGE_MODE, "UseAttachments")
            d.getPage(2).annotations.add(PDAnnotationFileAttachment().apply {
                rectangle = PDRectangle(500f, 700f, 20f, 24f)
                file = spec("Lösungen.txt", "Lösungen: 1a 2c 3b".toByteArray(), "text/plain", "")
                contents = "Lösungen zum Test"
            })
            val snd = d.document.createCOSStream().apply {
                setItem(COSName.R, COSInteger.get(8000)); setInt(COSName.getPDFName("B"), 8); setInt(COSName.getPDFName("C"), 1)
                createOutputStream().use { o -> o.write(ByteArray(800) { (128 + 60 * kotlin.math.sin(it / 4.0)).toInt().toByte() }) }
            }
            val ann = COSDictionary().apply {
                setName(COSName.TYPE, "Annot"); setName(COSName.SUBTYPE, "Sound")
                setItem(COSName.RECT, COSArray().apply { listOf(60f, 600f, 80f, 620f).forEach { add(COSFloat(it)) } })
                setItem(COSName.getPDFName("Sound"), snd); setString(COSName.CONTENTS, "Aussprache")
            }
            d.getPage(0).annotations.add(PDAnnotation.createAnnotation(ann))
            d.save(f)
        }
        return f
    }

    @Test fun attachmentsListPlayAndExport() {
        val f = attachmentPdf("V33_Anhaenge.pdf")
        // Kern: Liste, Seitenverweis über die Seitenbezeichnung, WAV aus Ton-Anmerkung
        PDDocument.load(f).use { d ->
            val items = Attachments.list(d, arrayOf("7", "8", "9"))
            assertEquals(listOf("01 Track.mp3", "Aussprache", "Lösungen.txt"), items.map { it.name })
            assertEquals(listOf(Attachments.Kind.FILE, Attachments.Kind.SOUND, Attachments.Kind.ANNOT), items.map { it.kind })
            assertEquals(1, items[0].refPage); assertEquals(1, items[0].anyPage)
            assertTrue(items[0].isAudio); assertTrue(items[1].isAudio); assertFalse(items[2].isAudio)
            assertEquals(4096L, items[0].size); assertEquals("audio/mpeg", items[0].mimeType)
            assertEquals(2, items[2].page); assertEquals("Lösungen zum Test", items[2].desc)
            assertEquals("Aussprache.wav", items[1].fileName); assertEquals(0, items[1].page)
            val wav = java.io.ByteArrayOutputStream().also { Attachments.write(items[1], it) }.toByteArray()
            assertEquals("RIFF", String(wav, 0, 4)); assertEquals("WAVE", String(wav, 8, 4)); assertEquals(44 + 800, wav.size)
            assertEquals(8000, java.nio.ByteBuffer.wrap(wav, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
        }
        assertEquals(0, Attachments.pageRef("Piste 02 - p. 7 - Bella", arrayOf("7", "8"), 2))
        assertEquals(11, Attachments.pageRef("siehe S. 12", null, 40))
        assertEquals(-1, Attachments.pageRef("Kapitel 12", null, 40))

        sp.edit().putString("default_view", "page").putBoolean("attachments_hint", true).commit()  // V43: Hinweis standardmäßig aus
        val a = open(f)
        val s = a.session!!
        // Hinweis beim Öffnen
        assertTrue(waitUntil(30) { s.attachmentsLoaded != null && s.attachmentsHinted })
        idle(200)
        assertTrue(texts(a.window.decorView).any { it == "Diese PDF enthält 3 Anhänge, davon 2 Audio." })
        // Registerkarte „Anhänge“
        val panel = requireNotNull(a.chrome.panel(DocumentPanel.TAB_ATTACHMENTS)); idle(300)
        val proot = panel.window!!.decorView
        val shown = texts(proot)
        assertTrue(shown.toString(), "01 Track.mp3" in shown && "Lösungen.txt" in shown && "Aussprache.wav" in shown)
        assertTrue(shown.any { it.startsWith("Piste 01 - p. 8 - La nomophobie") && it.contains("Seite 8") })
        shot(proot, "v33_01_anhaenge.png")
        panel.dismiss(); idle(100)

        // Abspielen
        val track = s.attachmentsLoaded!!.first()
        val file = run { s.attachmentFile(track) }
        assertArrayEquals(mp3, file.readBytes())
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath), ShadowMediaPlayer.MediaInfo(65_000, 0))
        // Knopf auf der Seite, auf die die Beschreibung verweist (Seite „8“ = zweite Seite)
        a.goToPage(1); idle(400)
        val chip = a.findViewById<TextView>(R.id.attachChip)
        assertTrue(waitUntil(10) { chip.isShown })
        assertEquals("▶  Piste 01 - p. 8 - La nomophobie", chip.text.toString())
        chip.performClick()
        assertTrue(waitUntil(20) { a.findViewById<View>(R.id.audioBar).isShown })
        assertEquals("Piste 01 - p. 8 - La nomophobie", a.findViewById<TextView>(R.id.audioTitle).text.toString())
        assertEquals(track.id, a.attach.playing?.id)
        assertFalse("Knopf weg, solange der Track läuft", chip.isShown)
        idle(1200)
        shot(a.window.decorView, "v33_02_audio_wiedergabe.png")
        a.findViewById<View>(R.id.audioStop).performClick(); idle(200)
        assertFalse(a.findViewById<View>(R.id.audioBar).isShown)
        assertNull(a.attach.playing)

        // Dateianhang-Anmerkung auf Seite 3 antippen trifft den Anhang
        assertEquals("Lösungen.txt", a.attach.hit(s, 2, 510f, 712f, 2f)?.name)
        assertNull(a.attach.hit(s, 2, 300f, 300f, 2f))

        // Punkt 3: exportieren (alle, Ton als WAV)
        val dir = File(ctx.cacheDir, "export_v33").apply { deleteRecursively(); mkdirs() }
        AttachmentsUi.lastExport = -1
        a.attach.exportInto(s, s.attachmentsLoaded!!, DocumentFile.fromFile(dir))
        assertTrue(waitUntil(30) { AttachmentsUi.lastExport == 3 })
        // (Dateinamen über File, weil die Test-JVM Umlaute in Dateinamen je nach Gebietsschema ersetzt)
        assertEquals(3, dir.list()!!.size)
        assertTrue(listOf("01 Track.mp3", "Lösungen.txt", "Aussprache.wav").all { File(dir, it).exists() })
        assertArrayEquals(mp3, File(dir, "01 Track.mp3").readBytes())
        assertEquals("Lösungen: 1a 2c 3b", File(dir, "Lösungen.txt").readText())
        // gleicher Name nochmals → „(2)“
        AttachmentsUi.lastExport = -1
        a.attach.exportInto(s, listOf(s.attachmentsLoaded!!.first()), DocumentFile.fromFile(dir))
        assertTrue(waitUntil(30) { AttachmentsUi.lastExport == 1 })
        assertTrue(File(dir, "01 Track (2).mp3").exists())

        // Werkzeug „Anhänge exportieren“: Auswahl mit allen Anhängen
        AttachmentsUi.lastDialog = null
        a.runStartAction("attachments")
        assertTrue(waitUntil(20) { AttachmentsUi.lastDialog?.isShowing == true })
        idle(400)
        val lv = AttachmentsUi.lastDialog!!.listView
        assertEquals(3, lv.count)
        assertTrue((0 until 3).all { lv.isItemChecked(it) })
        shot(AttachmentsUi.lastDialog!!.window!!.decorView, "v33_03_anhaenge_exportieren.png")
        AttachmentsUi.lastDialog!!.dismiss(); idle(100)
    }

    /** PDF 2 des Nutzers (nur wenn V33_PDF gesetzt ist): 5 MP3-Tracks mit Seitenverweis über die Seitenbezeichnungen. */
    @Test fun userPdfWithAudioTracks() {
        val path = System.getenv("V33_PDF") ?: return
        val src = File(path)
        val f = File(ctx.cacheDir, "V33_PDF2.pdf").also { src.copyTo(it, overwrite = true) }
        sp.edit().putString("default_view", "page").commit()
        val a = open(f)
        val s = a.session!!
        val items = run { s.attachments() }
        println("V33 PDF 2: " + items.joinToString { "${it.name} → S. ${it.anyPage}" })
        assertEquals(5, items.size)
        assertTrue(items.all { it.isAudio && it.mimeType == "audio/mpeg" })
        assertEquals(listOf(8, 9, 10, 14, 15), items.map { it.anyPage })
        assertEquals(listOf("8", "9", "10", "14", "15"), items.map { s.pageLabel(it.anyPage) })
        val file = run { s.attachmentFile(items[0]) }
        assertEquals(items[0].size, file.length())
        assertTrue(file.readBytes().let { b -> (b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte()) || (b[0].toInt() and 0xFF) == 0xFF })
        val panel = requireNotNull(a.chrome.panel(DocumentPanel.TAB_ATTACHMENTS)); idle(400)
        shot(panel.window!!.decorView, "v33_06_pdf2_anhaenge.png")
        panel.dismiss(); idle(100)
        a.goToPage(8); idle(400)
        assertTrue(waitUntil(10) { a.findViewById<TextView>(R.id.attachChip).isShown })
        assertEquals("▶  Piste 01 - p. 8 - La nomophobie", a.findViewById<TextView>(R.id.attachChip).text.toString())
        shot(a.window.decorView, "v33_07_pdf2_seite8.png")
    }

    @Test fun exportAttachmentsToolAndMenuEntry() {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle(300)
        assertTrue(texts(main.window.decorView).any { it == "Anhänge exportieren" } ||
            views(main.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Anhänge exportieren" })
        val f = textPdf("V33_Menue.pdf", 3)
        val a = open(f)
        val m = androidx.appcompat.widget.PopupMenu(a, a.reader).also { a.menuInflater.inflate(R.menu.reader, it.menu) }.menu
        val sub = m.findItem(R.id.action_file_menu).subMenu!!
        val labels = (0 until sub.size()).map { sub.getItem(it).title.toString() }
        assertEquals("Exportiere annotierte Seiten", labels.last())
        assertEquals("Anhänge exportieren", labels[labels.size - 2])
        // ohne Anhänge: Hinweis
        a.runStartAction("attachments"); idle(300)
        assertTrue(waitUntil(10) { ShadowDialog.getLatestDialog()?.let { it.isShowing && texts(it.window!!.decorView).contains("Diese PDF enthält keine Anhänge.") } == true })
    }

    // ==================================================================== Punkt 4

    @Test fun readingModeIsPreparedOnFirstUseAndKept() {
        val f = textPdf("V33_Gross.pdf", 45)
        val gate = CountDownLatch(1)
        ReflowExtractor.testFailPage = { if (it == 20) gate.await(60, TimeUnit.SECONDS) }
        val a = open(f)   // Standard: neue Dokumente im Lesemodus
        val s = a.session!!
        // geöffnet ohne Warten: Seitenansicht, Vorbereitung läuft im Hintergrund
        assertFalse(s.reflowReady)
        assertTrue(a.pageMode)
        assertEquals(0, s.rd.length)
        assertTrue(waitUntil(20) { a.findViewById<View>(R.id.prepBar).isShown })
        assertTrue(waitUntil(20) { a.findViewById<TextView>(R.id.prepText).text.toString().startsWith("Lesemodus wird vorbereitet … Seite") })
        assertTrue(waitUntil(30) { s.renderFile != null })
        shot(a.window.decorView, "v33_04_lesemodus_vorbereitung.png")
        // Seitenansicht bleibt benutzbar, auch Zeichnen und Speichern
        a.goToPage(3); idle(200); assertEquals(3, a.pages.currentPage)
        s.addShape(open.pdfreader.ultimate.core.Shape("v33-ink", open.pdfreader.ultimate.core.ShapeKind.INK, 3,
            listOf(floatArrayOf(100f, 100f, 150f, 160f, 200f, 200f)), 0xFFFF0000.toInt(), width = 2f))
        assertTrue(waitUntil(30) { !s.hasPending })
        gate.countDown()
        assertTrue(waitUntil(120) { s.reflowReady && !a.pageMode })
        assertTrue(s.rd.length > 1000)
        assertEquals(1, s.shapes.size)
        assertFalse(a.findViewById<View>(R.id.prepBar).isShown)
        assertTrue(s.rd.outline.all { it.offset >= 0 })
        // dauerhaft gespeichert – neue Sitzung (wie nach Neustart der App) liest es sofort
        val stored = File(ctx.filesDir, "reflow").listFiles()!!.filter { it.name.endsWith(".bin") }
        assertEquals(1, stored.size)
        ReflowExtractor.testFailPage = { fail("darf nicht neu vorbereitet werden") }
        val s2 = DocSession(ctx, DocSource.from(ctx, Uri.fromFile(f)))
        run { s2.open { } }
        assertTrue(s2.reflowReady); assertEquals(s.rd.length, s2.rd.length); assertEquals(1, s2.shapes.size)
        s2.close(false)
        // PDF mit vorhandenen Textmarkierungen: wie bisher gleich beim Öffnen (Markierungen sofort zugeordnet)
        ReflowExtractor.testFailPage = null
        val g = textPdf("V33_Markiert.pdf", 45, highlight = true)
        val s3 = DocSession(ctx, DocSource.from(ctx, Uri.fromFile(g)))
        run { s3.open { } }
        assertTrue(s3.reflowReady); assertEquals(1, s3.marks.size); assertEquals("v33-hl", s3.marks[0].id)
        s3.close(false)
    }

    @Test fun preparationOnlyWhenNeededAndSettings() {
        val f = textPdf("V33_Seiten.pdf", 40)
        sp.edit().putString("default_view", "page").commit()
        val gate = CountDownLatch(1)
        ReflowExtractor.testFailPage = { if (it == 10) gate.await(60, TimeUnit.SECONDS) }
        val a = open(f)
        val s = a.session!!
        idle(800)
        assertFalse(s.reflowReady)
        assertFalse("ohne Bedarf keine Vorbereitung", s.preparingReflow)
        // Suche in der Seitenansicht braucht den Text → vorbereiten, danach suchen
        a.runSearch("Zeile 3 auf Seite 33")
        assertTrue(s.preparingReflow)
        assertTrue(waitUntil(10) { a.findViewById<View>(R.id.prepBar).isShown })
        // abbrechen
        a.findViewById<View>(R.id.prepCancel).performClick()
        gate.countDown()
        assertTrue(waitUntil(60) { !s.preparingReflow })
        assertFalse(s.reflowReady)
        assertFalse(a.findViewById<View>(R.id.prepBar).isShown)
        assertTrue(File(ctx.filesDir, "reflow").listFiles().orEmpty().none { it.name.endsWith(".bin") })
        // Textwerkzeug in der Seitenansicht → vorbereiten
        ReflowExtractor.testFailPage = null
        a.onNeedText()
        assertTrue(waitUntil(120) { s.reflowReady })
        assertTrue("bleibt in der Seitenansicht", a.pageMode)
        idle(300)
        a.runSearch("Zeile 3 auf Seite 33")
        idle(300)
        assertEquals("1/1", a.findViewById<TextView>(R.id.searchCount).text.toString())

        // Einstellung „Gleich beim Öffnen“ und kleine PDFs: sofort bereit
        sp.edit().putString("reflow_when", "open").commit()
        val big = textPdf("V33_Sofort.pdf", 35)
        val s3 = DocSession(ctx, DocSource.from(ctx, Uri.fromFile(big)))
        run { s3.open { } }
        assertTrue(s3.reflowReady); assertTrue(s3.rd.length > 0); s3.close(false)
        sp.edit().putString("reflow_when", "first").commit()
        val small = textPdf("V33_Klein.pdf", 30)
        val s4 = DocSession(ctx, DocSource.from(ctx, Uri.fromFile(small)))
        run { s4.open { } }
        assertTrue("bis 30 Seiten immer sofort", s4.reflowReady); s4.close(false)
        val lazyOne = textPdf("V33_Spaeter.pdf", 31)
        val s5 = DocSession(ctx, DocSource.from(ctx, Uri.fromFile(lazyOne)))
        run { s5.open { } }
        assertFalse(s5.reflowReady); s5.close(false)

        // Ablage: nicht erreichbarer Ordner → App-Speicher
        Prefs(ctx).reflowFolder = "content://com.android.externalstorage.documents/tree/primary%3AGibtsNicht"
        assertEquals("Ordner nicht erreichbar – es wird der App-Speicher verwendet", ReflowStore(ctx).folderLabel())
        assertNotNull(ReflowStore(ctx).load(s.key))
        Prefs(ctx).reflowFolder = null
        assertEquals("App-Speicher (Standard)", ReflowStore(ctx).folderLabel())
    }

    @Test fun settingsForReadingModeData() {
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        idle(300)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_general")!!.performClick(); idle(300)
        val pf = frag()
        val when_ = pf.findPreference<ListPreference>("reflow_when")!!
        assertEquals("first", when_.value)
        assertEquals("Beim ersten Wechsel in den Lesemodus", when_.entry.toString())
        assertEquals("App-Speicher (Standard)", pf.findPreference<Preference>("reflow_folder_pick")!!.summary.toString())
        assertFalse(pf.findPreference<Preference>("reflow_folder_reset")!!.isVisible)
        assertEquals("Lesemodus-Daten löschen", pf.findPreference<Preference>("clear_cache")!!.title.toString())
        // Löschen entfernt die Fassungen
        File(ctx.filesDir, "reflow").apply { mkdirs() }.resolve("abc.bin").writeBytes(ByteArray(10))
        pf.findPreference<Preference>("clear_cache")!!.performClick(); idle(100)
        assertTrue(File(ctx.filesDir, "reflow").listFiles().orEmpty().isEmpty())
        shot(pf.requireView(), "v33_05_einstellungen_lesemodus.png")
    }
}
