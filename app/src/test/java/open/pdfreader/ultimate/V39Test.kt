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
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.Attachments
import open.pdfreader.ultimate.core.FieldDetect
import open.pdfreader.ultimate.core.FieldKind
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.ConvertUi
import open.pdfreader.ultimate.ui.LinkColors
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.ScanUi
import open.pdfreader.ultimate.ui.SnapshotUi
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.Toolbars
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
import java.util.zip.ZipFile

/**
 * V39: 1 Link verschieben, 2 Textfeld Größe/Verschieben, 3 Text-Link (Farben, Vorschau), 4 Anhänge bearbeiten,
 * 5 Kamera (Scanner), 6 Konvertieren, Formularfelder erkennen, Sicheres PDF, 7 Ausschnitt als JPEG.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V39Test {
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
        ScanUi.testImages = null; ConvertUi.testOutput = null
        DocSession.knownPasswords.clear()
        org.robolectric.shadows.ShadowLog.stream = null
    }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun <T> bg(block: suspend () -> T): T {
        var r: Result<T>? = null
        DocSession.scope.launch { r = runCatching { block() } }
        assertTrue("Zeitüberschreitung", waitUntil(120) { r != null })
        return r!!.getOrThrow()
    }

    private fun textPdf(name: String, pages: Int = 3, extra: (PDDocument, PDPage, PDPageContentStream, Int) -> Unit = { _, _, _, _ -> }): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(pages) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    for (l in 0 until 12) {
                        cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, 760f - l * 22f)
                        cs.showText("Voir le site officiel pour la page ${p + 1}, ligne ${l + 1}.")
                        cs.endText()
                    }
                    extra(d, page, cs, p)
                }
            }
            d.save(f)
        }
        return f
    }

    private fun open(f: File, page: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        if (page) a.setPageMode(true)
        idle(400)
        return a
    }

    private fun touch(a: ReaderActivity, page: Int, pts: List<Pair<Float, Float>>, tool: Int, holdMs: Long = 0) {
        val m = a.pages.userToScreen(page)!!
        val xy = pts.map { (x, y) -> floatArrayOf(x, y).also { m.mapPoints(it) } }
        val down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        fun ev(action: Int, p: FloatArray) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = p[0]; y = p[1]; pressure = 0.5f; size = 0.1f })
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, c, 0, 0, 1f, 1f, 0, 0,
                if (tool == MotionEvent.TOOL_TYPE_STYLUS) 0x4002 else 0x1002, 0)
            try { a.pages.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        ev(MotionEvent.ACTION_DOWN, xy.first())
        if (holdMs > 0) idle(holdMs)
        for (p in xy.drop(1)) { idle(8); ev(MotionEvent.ACTION_MOVE, p) }
        idle(4); ev(MotionEvent.ACTION_UP, xy.last()); idle(80)
    }
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float) = (0..8).map { k -> (x0 + (x1 - x0) * k / 8f) to (y0 + (y1 - y0) * k / 8f) }
    private fun penDrag(a: ReaderActivity, page: Int, x0: Float, y0: Float, x1: Float, y1: Float) = touch(a, page, line(x0, y0, x1, y1), MotionEvent.TOOL_TYPE_STYLUS)
    private fun fingerDrag(a: ReaderActivity, page: Int, x0: Float, y0: Float, x1: Float, y1: Float, holdMs: Long = 0) = touch(a, page, line(x0, y0, x1, y1), MotionEvent.TOOL_TYPE_FINGER, holdMs)
    private fun fingerTap(a: ReaderActivity, page: Int, x: Float, y: Float) { touch(a, page, listOf(x to y), MotionEvent.TOOL_TYPE_FINGER); idle(450) }
    private fun save(a: ReaderActivity) { val s = a.session!!; assertTrue(bg { s.save(force = true) }); idle(200) }
    private fun dialogTexts(d: android.app.Dialog) = views(d.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    // ==================================================================== 1: Link verschieben

    @Test fun linkMovableAfterCreationAndByLongPress() {
        val f = textPdf("V39_Link.pdf")
        val a = open(f)
        val s = a.session!!
        a.selectTool(Tool.LINK); idle()
        penDrag(a, 0, 60f, 560f, 200f, 545f)        // schmaler Link um ein Wort (15 pt hoch)
        val dlg = a.v38.lastDialog!!
        views(dlg.window!!.decorView).filterIsInstance<EditText>().first { it.contentDescription == "Adresse" }.setText("google.com")
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        val link = s.shapes.single { it.kind == ShapeKind.LINK }
        assertEquals(link.id, a.pages.selShapeId)
        val b0 = link.bounds()
        // Video 1a: gleich nach dem Erstellen in der Mitte ziehen verschiebt (nicht Größe ändern)
        fingerDrag(a, 0, 130f, 552f, 130f, 452f)
        val moved = s.shape(link.id)!!.bounds()
        assertEquals("verschoben, nicht gestreckt", b0[3] - b0[1], moved[3] - moved[1], 0.5f)
        assertEquals(-100f, moved[1] - b0[1], 3f)
        shot(a.window.decorView, "v39_01_link_verschoben.png")
        // Video 1b: später – Antippen folgt dem Link, langes Drücken wählt ihn aus und Weiterziehen verschiebt
        a.selectHand(); a.clearPageSelection(); idle(100)
        fingerDrag(a, 0, 130f, 452f, 230f, 452f, holdMs = 900)
        assertEquals("lange gedrückt = ausgewählt", link.id, a.pages.selShapeId)
        val m2 = s.shape(link.id)!!.bounds()
        assertEquals(100f, m2[0] - moved[0], 3f)
        save(a)
        PDDocument.load(f).use { d -> val r = d.getPage(0).annotations.single { it.subtype == "Link" }.rectangle; assertEquals(m2[0], r.lowerLeftX, 4f) }
    }

    // ==================================================================== 2: Textfeld

    @Test fun textFieldMoveAndResize() {
        val f = textPdf("V39_Feld.pdf")
        val a = open(f)
        val s = a.session!!
        a.showToolbar("Formular vorbereiten"); idle(200)
        a.selectTool(Tool.FIELD_TEXT); idle()
        penDrag(a, 0, 300f, 200f, 480f, 178f)
        assertTrue(waitUntil(60) { s.fields.any { it.kind == FieldKind.TEXT } }); idle(500)
        // Video 2: gleich nach dem Erstellen ausgewählt – Rahmen mit Griffen
        assertTrue("Feld ausgewählt", a.pages.selShapeId?.startsWith("field:") == true)
        shot(a.window.decorView, "v39_02_textfeld_griffe.png")
        // verschieben
        fingerDrag(a, 0, 390f, 189f, 390f, 289f)
        assertTrue("verschoben", waitUntil(60) { s.fields.firstOrNull()?.widgets?.first()?.rect?.let { minOf(it[1], it[3]) > 270f } == true })
        idle(500)
        val r1 = s.fields.first().widgets.first().rect.let { floatArrayOf(minOf(it[0], it[2]), minOf(it[1], it[3]), maxOf(it[0], it[2]), maxOf(it[1], it[3])) }
        assertEquals(180f, r1[2] - r1[0], 1f)
        assertTrue(a.pages.selShapeId?.startsWith("field:") == true)
        // Größe ändern: Griff rechts Mitte nach rechts ziehen
        fingerDrag(a, 0, r1[2], (r1[1] + r1[3]) / 2, r1[2] + 60f, (r1[1] + r1[3]) / 2)
        assertTrue("breiter", waitUntil(60) { s.fields.first().widgets.first().rect.let { kotlin.math.abs(it[2] - it[0]) > 230f } })
        idle(500)
        shot(a.window.decorView, "v39_03_textfeld_groesser.png")
        // Rückgängig über den Pfeil nimmt die Größe zurück
        a.undoAny()
        assertTrue(waitUntil(60) { s.fields.first().widgets.first().rect.let { kotlin.math.abs(kotlin.math.abs(it[2] - it[0]) - 180f) < 1f } })
        idle(400)
        // später: Hand, langes Drücken wählt das Feld aus, Weiterziehen verschiebt
        a.selectHand(); a.clearPageSelection(); idle(100)
        val r2 = s.fields.first().widgets.first().rect
        val cx = (r2[0] + r2[2]) / 2; val cy = (r2[1] + r2[3]) / 2
        fingerDrag(a, 0, cx, cy, cx - 100f, cy, holdMs = 900)
        assertTrue("lang gedrückt verschoben", waitUntil(60) { s.fields.first().widgets.first().rect.let { kotlin.math.abs(minOf(it[0], it[2]) - (minOf(r2[0], r2[2]) - 100f)) < 3f } })
        // kurzes Antippen füllt weiterhin direkt aus
        idle(500); a.clearPageSelection(); idle(100)
        val r3 = s.fields.first().widgets.first().rect
        fingerTap(a, 0, (r3[0] + r3[2]) / 2, (r3[1] + r3[3]) / 2)
        assertTrue(a.inlineField.active)
    }

    // ==================================================================== 3: Text-Link

    @Test fun textLinkColorsHoverAndPersistence() {
        val f = textPdf("V39_TextLink.pdf")
        val a = open(f)
        val s = a.session!!
        assertTrue(waitUntil(60) { s.reflowReady })
        assertTrue(Tool.TEXT_LINK in Toolbars.byName(ctx, "Einfügen").tools)
        a.selectTool(Tool.TEXT_LINK); idle()
        // „site officiel“ in Zeile 1 (y ≈ 764)
        penDrag(a, 0, 87f, 764f, 152f, 764f)
        val dlg = a.v38.lastDialog!!
        views(dlg.window!!.decorView).filterIsInstance<EditText>().first { it.contentDescription == "Adresse" }.setText("https://www.example.org/docs/2026/very/long/path/to/the/official/page.html?x=1")
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        val tl = s.shapes.single { it.kind == ShapeKind.TEXT_LINK }
        assertEquals("Website = Blau", LinkColors.WEB, tl.color)
        assertTrue(ShapeData.str(tl.data, "url")!!.startsWith("https://www.example.org"))
        assertTrue(tl.text, tl.text.contains("site"))
        // Seitenverweis (lila) in Zeile 3
        penDrag(a, 0, 87f, 720f, 152f, 720f)
        val d2 = a.v38.lastDialog!!
        views(d2.window!!.decorView).filterIsInstance<EditText>().first { it.contentDescription == "Seitenzahl" }.apply { requestFocus(); setText("2") }
        d2.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        val pl = s.shapes.filter { it.kind == ShapeKind.TEXT_LINK }.first { ShapeData.int(it.data, "page", -1) == 1 }
        assertEquals("Seite = Lila", LinkColors.PAGE, pl.color)
        a.selectHand(); a.clearPageSelection(); idle(200)
        // Text erscheint in der Linkfarbe: Pixel der Schrift sind blau statt schwarz
        val m = a.pages.userToScreen(0)!!
        val vb = Bitmap.createBitmap(a.pages.width, a.pages.height, Bitmap.Config.ARGB_8888)
        a.pages.draw(Canvas(vb))                // Seitenbild anfordern …
        waitUntil(8) { false }                  // … zeichnen lassen …
        vb.eraseColor(Color.TRANSPARENT); a.pages.draw(Canvas(vb))   // … und mit Text-Links zeichnen
        File(out, "v39_04b_seite.png").outputStream().use { vb.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val rr = tl.bounds().let { b -> floatArrayOf(b[0], b[1], b[2], b[3]).also { m.mapPoints(it) } }
        var blue = 0; var black = 0
        for (x in minOf(rr[0], rr[2]).toInt() until maxOf(rr[0], rr[2]).toInt()) for (y in minOf(rr[1], rr[3]).toInt() until maxOf(rr[1], rr[3]).toInt()) {
            val c = vb.getPixel(x.coerceIn(0, vb.width - 1), y.coerceIn(0, vb.height - 1))
            if (Color.blue(c) > 150 && Color.red(c) < 110) blue++
            if (Color.blue(c) < 80 && Color.red(c) < 80 && Color.green(c) < 80) black++
        }
        assertTrue("blaue Schrift: $blue, schwarz: $black", blue > 20 && black < blue / 4)
        shot(a.window.decorView, "v39_04_textlinks.png")
        // S-Pen-Vorschau (schweben)
        val p = floatArrayOf((tl.bounds()[0] + tl.bounds()[2]) / 2, (tl.bounds()[1] + tl.bounds()[3]) / 2); m.mapPoints(p)
        val hover = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_HOVER_MOVE, 1,
            arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }),
            arrayOf(MotionEvent.PointerCoords().apply { x = p[0]; y = p[1] }), 0, 0, 1f, 1f, 0, 0, 0x4002, 0)
        a.pages.dispatchGenericMotionEvent(hover); hover.recycle(); idle(50)
        val label = a.pages.linkHover?.first
        assertNotNull("Vorschau beim Schweben", label)
        assertTrue(label!!, label.startsWith("example.org/…") && label.length <= 42 && label.endsWith("page.html"))
        shot(a.window.decorView, "v39_05_hover.png")
        assertEquals("→ Seite 2", LinkColors.preview(pl.data))
        assertEquals("google.com", LinkColors.shorten("https://www.google.com/"))
        // Antippen folgt dem Link (Website: Rückfrage)
        val q = floatArrayOf((tl.bounds()[0] + tl.bounds()[2]) / 2, (tl.bounds()[1] + tl.bounds()[3]) / 2)
        fingerTap(a, 0, q[0], q[1])
        assertTrue(dialogTexts(a.v38.lastDialog!!).any { it.contains("example.org") })
        a.v38.lastDialog!!.dismiss()
        // Einstellung: andere Farben für neue Links
        LinkColors.set(ctx, Color.RED, Color.GREEN)
        assertEquals(Color.RED, LinkColors.web(ctx)); assertEquals(Color.GREEN, LinkColors.page(ctx))
        save(a)
        PDDocument.load(f).use { d ->
            val links = d.getPage(0).annotations.filter { it.subtype == "Link" }
            assertEquals(2, links.size)
            assertTrue(links.all { it.cosObject.getDictionaryObject(COSName.getPDFName("QuadPoints")) != null })
        }
        val a2 = open(f)
        assertEquals(2, a2.session!!.shapes.count { it.kind == ShapeKind.TEXT_LINK })
    }

    // ==================================================================== 4: Anhänge bearbeiten

    @Test fun attachmentsEditMode() {
        val f = File(ctx.cacheDir, "V39_Anhaenge.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle.A4))
            val map = LinkedHashMap<String, PDComplexFileSpecification>()
            for ((n, size) in listOf("b.txt" to 30, "a.txt" to 10, "c.txt" to 20)) {
                val ef = PDEmbeddedFile(d, ByteArray(size) { 65 }.inputStream()); ef.size = size; ef.subtype = "text/plain"
                map[n] = PDComplexFileSpecification().apply { file = n; fileUnicode = n; embeddedFile = ef; embeddedFileUnicode = ef }
            }
            val tree = PDEmbeddedFilesNameTreeNode(); tree.names = map
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { embeddedFiles = tree }
            d.save(f)
        }
        val a = open(f)
        val s = a.session!!
        assertEquals(3, bg { s.attachments() }.size)
        val ed = a.attachEdit
        ed.open(s); assertTrue(waitUntil(20) { ed.dialog?.isShowing == true })
        shot(ed.dialog!!.window!!.decorView, "v39_06_anhaenge_bearbeiten.png")
        assertTrue(dialogTexts(ed.dialog!!).containsAll(listOf("Hinzufügen", "Sortieren", "Löschen", "Nach oben", "Nach unten")))
        ed.sort(0)                                  // Name A–Z
        assertEquals(listOf("a.txt", "b.txt", "c.txt"), ed.rows.map { it.name })
        ed.selected.add(ed.rows[2].key); ed.move(-1)  // c nach oben
        assertEquals(listOf("a.txt", "c.txt", "b.txt"), ed.rows.map { it.name })
        ed.selected.clear(); ed.selected.add(ed.rows[0].key); ed.deleteSelected()   // a löschen
        val neu = File(ctx.cacheDir, "notiz.md").apply { writeText("# Neu") }
        bg { ed.addUri(Uri.fromFile(neu)) }
        assertEquals(listOf("c.txt", "b.txt", "notiz.md"), ed.rows.map { it.name })
        ed.apply()
        assertTrue(waitUntil(60) { ed.lastResult != null }); idle(300)
        assertEquals(Triple(1, 1, 0), ed.lastResult)
        val list = bg { a.session!!.attachments() }
        assertEquals(listOf("c.txt", "b.txt", "notiz.md"), list.map { it.name })
        // Rückgängig über den Pfeil
        a.undoAny()
        assertTrue(waitUntil(60) { a.session!!.opened && a.session!!.attachmentsLoaded == null || a.session!!.attachmentsLoaded?.size == 3 })
        assertEquals(3, bg { a.session!!.attachments() }.size)
    }

    // ==================================================================== 5: Kamera

    @Test fun cameraScanInsertsPagesAfterCurrent() {
        val f = textPdf("V39_Scan.pdf", pages = 3)
        val a = open(f)
        val s = a.session!!
        assertTrue(Tool.CAMERA in Toolbars.byName(ctx, "Einfügen").tools)
        fun jpg(name: String, c: Int, w: Int, h: Int) = File(ctx.cacheDir, name).apply {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(c)
            outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        val j1 = jpg("scan1.jpg", Color.rgb(250, 240, 200), 600, 840); val j2 = jpg("scan2.jpg", Color.rgb(200, 220, 250), 600, 840); val j3 = jpg("scan3.jpg", Color.LTGRAY, 600, 840)
        ScanUi.testImages = { listOf(Uri.fromFile(j1), Uri.fromFile(j2), Uri.fromFile(j3)) }
        a.goToPage(0); idle(300)
        a.runAction(Tool.CAMERA)
        assertTrue(waitUntil(20) { a.scan.dialog?.isShowing == true })
        val texts = dialogTexts(a.scan.dialog!!)
        assertTrue("$texts", texts.any { it.startsWith("Scannen Sie ") } && texts.containsAll(listOf("Nach links", "Nach rechts", "Löschen", "SPEICHERN", "1 / 3")))
        shot(a.scan.dialog!!.window!!.decorView, "v39_07_scan_pruefen.png")
        a.scan.rotate(90)
        assertEquals(90, a.scan.pages[0].rotate)
        // dritte Seite löschen
        views(a.scan.dialog!!.window!!.decorView).first { it.contentDescription == "Nächste Seite" }.performClick()
        views(a.scan.dialog!!.window!!.decorView).first { it.contentDescription == "Nächste Seite" }.performClick()
        a.scan.deleteCurrent()
        assertEquals(2, a.scan.pages.size)
        a.scan.save()
        assertTrue(waitUntil(60) { a.session!!.opened && a.session!!.pageBoxes.size == 5 }); idle(500)
        PDDocument.load(f).use { d ->
            assertEquals(5, d.numberOfPages)
            assertEquals("gedreht", 90, d.getPage(1).rotation)
            assertTrue("Seite 2 = Bild", d.getPage(1).resources.xObjectNames.any())
            assertTrue("alte Seite 2 jetzt Seite 4", com.tom_roush.pdfbox.text.PDFTextStripper().apply { startPage = 4; endPage = 4 }.getText(d).contains("page 2"))
        }
        a.undoAny()
        assertTrue(waitUntil(60) { a.session!!.opened && a.session!!.pageBoxes.size == 3 })
    }

    // ==================================================================== 6: Konvertieren, Erkennen, Sicheres PDF

    @Test fun convertToOfficeImagesHtmlAndPdfa() {
        val f = textPdf("V39_Konvert.pdf", pages = 2) { d, _, cs, p ->
            if (p == 0) {
                val bmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(30, 120, 200)) }
                cs.drawImage(LosslessFactory.createFromImage(d, bmp), 300f, 300f, 150f, 100f)
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 12f); cs.newLineAtOffset(60f, 260f); cs.showText("Nom      Prix      Stock"); cs.endText()
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, 240f); cs.showText("Pommes      2,50      120"); cs.endText()
            }
        }
        val a = open(f)
        val s = a.session!!
        assertTrue(waitUntil(60) { s.reflowReady })
        assertEquals(listOf(Tool.TO_WORD, Tool.TO_PPT, Tool.TO_EXCEL, Tool.TO_JPG, Tool.TO_PNG, Tool.TO_PDFA, Tool.TO_HTML, Tool.SNAPSHOT, Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF, Tool.SCREEN_REC), Toolbars.byName(ctx, "Konvertieren").tools)
        val dir = File(ctx.cacheDir, "konvert").apply { deleteRecursively(); mkdirs() }
        ConvertUi.testOutput = { name -> File(dir, name) }
        // Seitenauswahl wie Xodo
        a.runAction(Tool.TO_WORD)
        val dlg = a.convert.dialog!!
        assertTrue(dlg.isShowing)
        val range = views(dlg.window!!.decorView).filterIsInstance<EditText>().first { it.contentDescription == "Seitenbereich" }
        range.setText("1-2"); idle(100)
        assertEquals(listOf(0, 1), a.convert.selected.toList())
        assertTrue(dialogTexts(dlg).contains("KONVERTIEREN (2)"))
        idle(1500)
        shot(dlg.window!!.decorView, "v39_08_konvertieren.png")
        dlg.dismiss()
        for (t in listOf(Tool.TO_WORD, Tool.TO_EXCEL, Tool.TO_PPT, Tool.TO_HTML, Tool.TO_PDFA, Tool.TO_PNG)) {
            val before = a.convert.lastResult
            a.convert.run(t, if (t == Tool.TO_PNG) listOf(0) else listOf(0, 1))
            assertTrue("${t.label} fertig", waitUntil(120) { a.convert.lastResult != before && a.convert.lastResult != null })
        }
        val docx = dir.listFiles()!!.single { it.name.endsWith(".docx") }
        ZipFile(docx).use { z ->
            val xml = z.getInputStream(z.getEntry("word/document.xml")).bufferedReader().readText()
            assertTrue(xml.contains("site officiel"))
            assertTrue("Bild eingebettet", z.entries().toList().any { it.name.startsWith("word/media/") })
        }
        ZipFile(dir.listFiles()!!.single { it.name.endsWith(".xlsx") }).use { z ->
            val sh = z.getInputStream(z.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
            assertTrue("Spalten getrennt", sh.contains(">Pommes<") && sh.contains("<v>2.5</v>") && sh.contains("<v>120"))
            assertNotNull(z.getEntry("xl/worksheets/sheet2.xml"))
        }
        ZipFile(dir.listFiles()!!.single { it.name.endsWith(".pptx") }).use { z ->
            assertNotNull(z.getEntry("ppt/slides/slide2.xml")); assertNotNull(z.getEntry("ppt/media/seite1.jpeg"))
        }
        assertTrue(dir.listFiles()!!.single { it.name.endsWith(".html") }.readText().let { it.contains("site officiel") && it.contains("data:image/jpeg;base64,") })
        val png = dir.listFiles()!!.single { it.name.endsWith(".png") }.readBytes()
        assertEquals(0x89.toByte(), png[0]); assertEquals('P'.code.toByte(), png[1])
        PDDocument.load(dir.listFiles()!!.single { it.name.endsWith("_PDFA.pdf") }).use { d ->
            assertEquals(1, d.documentCatalog.outputIntents.size)
            val xmp = d.documentCatalog.metadata.exportXMPMetadata().bufferedReader().readText()
            assertTrue(xmp.contains("<pdfaid:part>2</pdfaid:part>") && xmp.contains("<pdfaid:conformance>B</pdfaid:conformance>"))
            assertTrue(d.getPage(0).annotations.all { it.isPrinted })
        }
        // mehrere Seiten als JPG → Ordner
        a.convert.run(Tool.TO_JPG, listOf(0, 1))
        assertTrue(waitUntil(120) { a.convert.lastResult == "2 Bilder" })
        assertEquals(2, File(dir, "ordner").listFiles()!!.count { it.name.endsWith(".jpg") })
    }

    @Test fun detectFormFields() {
        val f = File(ctx.cacheDir, "V39_Formular.pdf")
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                fun text(x: Float, y: Float, t: String) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(x, y); cs.showText(t); cs.endText() }
                text(60f, 700f, "Nom :"); cs.moveTo(110f, 698f); cs.lineTo(400f, 698f); cs.stroke()          // Schreiblinie
                text(60f, 660f, "Classe : ____________________")                                             // Unterstriche
                cs.addRect(60f, 616f, 11f, 11f); cs.stroke(); text(78f, 618f, "J'accepte les conditions")      // Kästchen
                cs.addRect(60f, 520f, 300f, 60f); cs.stroke(); text(60f, 590f, "Remarques")                    // leerer Rahmen
            }
            d.save(f)
        }
        val a = open(f)
        val s = a.session!!
        assertTrue(waitUntil(60) { s.reflowReady })
        assertTrue(Tool.FIELD_DETECT in Toolbars.byName(ctx, "Formular vorbereiten").tools)
        val found = bg { s.withDoc { doc -> FieldDetect.detect(doc, s.rd, s.fields) } }!!
        val names = found.map { "${it.kind}:${it.name}" }
        assertTrue(names.toString(), "TEXT:Nom" in names)
        assertTrue(names.toString(), "TEXT:Classe" in names)
        assertTrue(names.toString(), "CHECK:J'accepte les conditions" in names)
        assertTrue(names.toString(), found.any { it.kind == FieldKind.TEXT && it.multiline && it.name == "Remarques" })
        assertEquals(4, found.size)
        a.runAction(Tool.FIELD_DETECT)
        assertTrue(waitUntil(30) { a.fieldDetect.dialog?.isShowing == true }); idle(300)
        assertEquals(4, a.pages.overlayRects.size)
        shot(a.window.decorView, "v39_09_felder_erkannt.png")
        a.fieldDetect.dialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(waitUntil(60) { s.fields.size == 4 })
        assertTrue(s.fields.any { it.name == "Nom" && it.kind == FieldKind.TEXT })
        assertTrue(s.fields.any { it.kind == FieldKind.CHECK })
        idle(800)
        shot(a.window.decorView, "v39_10_felder_angelegt.png")
    }

    @Test fun securePdfProtectOpenAndRemove() {
        val f = textPdf("V39_Sicher.pdf", pages = 2)
        val a = open(f)
        val s = a.session!!
        a.secure.apply(s, "geheim123")
        assertTrue(waitUntil(60) { a.secure.done == 1 && s.opened && s.encrypted })
        PDDocument.load(f, "geheim123").use { d -> assertTrue(d.isEncrypted); assertEquals(256, d.encryption.length) }
        try { PDDocument.load(f).close(); fail("ohne Passwort lesbar") } catch (_: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {}
        // Anmerkung speichern geht weiter (verschlüsselt)
        a.selectTool(Tool.RECT); idle()
        penDrag(a, 0, 100f, 300f, 200f, 250f)
        assertEquals("Rechteck angelegt", 1, s.shapes.count { it.kind == ShapeKind.RECT })
        save(a)
        PDDocument.load(f, "geheim123").use { d -> assertTrue("${d.getPage(0).annotations.map { it.subtype }}", d.getPage(0).annotations.any { it.subtype == "Square" }) }
        // geschützte PDF frisch öffnen: Passwort wird abgefragt
        DocSession.knownPasswords.clear(); open.pdfreader.ultimate.ui.Sessions.all().filter { it.source.name == f.name }.forEach { open.pdfreader.ultimate.ui.Sessions.remove(it.source.uri.toString()) }
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val b = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(60) { b.secure.lastDialog?.isShowing == true })
        assertTrue(dialogTexts(b.secure.lastDialog!!).any { it.contains("Passwort geschützt") })
        shot(b.secure.lastDialog!!.window!!.decorView, "v39_11_passwort.png")
        views(b.secure.lastDialog!!.window!!.decorView).filterIsInstance<EditText>().first().setText("geheim123")
        b.secure.lastDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(waitUntil(120) { b.session?.opened == true })
        assertTrue(b.session!!.encrypted)
        // Passwort entfernen
        b.secure.remove(b.session!!)
        assertTrue(waitUntil(60) { b.secure.done == 1 && b.session!!.opened && !b.session!!.encrypted })
        PDDocument.load(f).use { d -> assertFalse(d.isEncrypted) }
    }

    // ==================================================================== 7: Ausschnitt als JPEG

    @Test fun snapshotRectFreeAndImages() {
        val f = textPdf("V39_Ausschnitt.pdf", pages = 2) { d, _, cs, p ->
            if (p == 0) {
                val bmp = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 60, 60)) }
                cs.drawImage(LosslessFactory.createFromImage(d, bmp), 300f, 300f, 150f, 100f)
            }
        }
        val a = open(f)
        assertTrue(Tool.SNAPSHOT in Toolbars.byName(ctx, "Konvertieren").tools)
        a.selectTool(Tool.SNAPSHOT); idle(200)
        val opts = views(a.findViewById(R.id.toolOptions)).mapNotNull { it.contentDescription?.toString() }.toList()
        assertTrue("$opts", opts.containsAll(listOf("Ausschnitt: Rechteck", "Ausschnitt: Frei", "Ausschnitt: Bilder")))
        shot(a.window.decorView, "v39_12_ausschnitt_leiste.png")
        // Rechteck
        a.snapshot.mode = SnapshotUi.RECT
        val sc = a.pages.userToScreen(0)!!
        val p0 = floatArrayOf(60f, 780f, 300f, 600f); sc.mapPoints(p0)
        penDrag(a, 0, 60f, 780f, 300f, 600f)
        assertTrue(waitUntil(10) { a.snapshot.lastBitmap != null })
        val r = a.snapshot.lastBitmap!!
        assertEquals((p0[2] - p0[0]).toInt().toFloat(), r.width.toFloat(), 3f)
        assertEquals((p0[3] - p0[1]).toInt().toFloat(), r.height.toFloat(), 3f)
        File(out, "v39_13_ausschnitt.jpg").outputStream().use { r.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        // Frei: außerhalb des Umrisses weiß
        a.snapshot.mode = SnapshotUi.FREE
        touch(a, 0, listOf(100f to 760f, 250f to 760f, 250f to 640f, 100f to 640f, 100f to 755f), MotionEvent.TOOL_TYPE_STYLUS)
        assertTrue(waitUntil(10) { a.snapshot.lastBitmap !== r })
        val fr = a.snapshot.lastBitmap!!
        assertTrue(fr.width > 100 && fr.height > 100)
        // Bilder: eingebettetes Bild umrandet, Antippen speichert es in Originalgröße
        a.snapshot.mode = SnapshotUi.IMAGES
        assertTrue(waitUntil(20) { a.pages.overlayRects.isNotEmpty() })
        assertEquals(1, a.snapshot.images.size)
        idle(500)
        shot(a.window.decorView, "v39_14_bilder_umrandet.png")
        touch(a, 0, listOf(375f to 350f), MotionEvent.TOOL_TYPE_STYLUS)
        assertTrue(waitUntil(20) { a.snapshot.lastBitmap?.width == 240 })
        assertEquals(160, a.snapshot.lastBitmap!!.height)
        a.selectHand(); idle(200)
        assertTrue("Rahmen weg", a.pages.overlayRects.isEmpty())
    }
}
