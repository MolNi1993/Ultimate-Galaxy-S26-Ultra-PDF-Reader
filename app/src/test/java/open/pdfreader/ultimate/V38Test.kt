package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.Attachments
import open.pdfreader.ultimate.core.FieldKind
import open.pdfreader.ultimate.core.Forms
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.AudioRecorderUi
import open.pdfreader.ultimate.ui.LinkTemplates
import open.pdfreader.ultimate.ui.MediaShapes
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.RedactSearch
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.ToolHelp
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * V38: 1 Rückgängig-Pfeil für Formularfelder, 2 Textfeld wie Xodo, 3 Schwärzung durch Suche, 4 Überblick gruppiert,
 * 5 Seiten- und Bereichsredaktion, 6 Link-Werkzeug mit Vorlagen, 7 Anhänge löschen, 8 Anhang-Werkzeug, 9 Audio aufnehmen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V38Test {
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
        AudioRecorderUi.sourceFactory = null; AudioRecorderUi.assumePermission = false
        org.robolectric.shadows.ShadowLog.stream = System.out
        MediaShapes.last = null; open.pdfreader.ultimate.ui.AttachmentsUi.lastDeleted = -2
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

    private fun textPdf(name: String, pages: Int = 3): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(pages) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    for (l in 0 until 14) {
                        cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, 760f - l * 22f)
                        cs.showText(if (l % 4 == 1) "Le projet sera fini en 2027, selon la page ${p + 1}, ligne ${l + 1}." else "Une ligne ordinaire du texte, page ${p + 1}, ligne ${l + 1}.")
                        cs.endText()
                    }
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

    private fun touch(a: ReaderActivity, page: Int, pts: List<Pair<Float, Float>>, tool: Int) {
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
        for (p in xy.drop(1)) { idle(8); ev(MotionEvent.ACTION_MOVE, p) }
        idle(4); ev(MotionEvent.ACTION_UP, xy.last()); idle(80)
    }
    private fun penDrag(a: ReaderActivity, page: Int, x0: Float, y0: Float, x1: Float, y1: Float) =
        touch(a, page, (0..8).map { k -> (x0 + (x1 - x0) * k / 8f) to (y0 + (y1 - y0) * k / 8f) }, MotionEvent.TOOL_TYPE_STYLUS)
    private fun penTap(a: ReaderActivity, page: Int, x: Float, y: Float) { touch(a, page, listOf(x to y), MotionEvent.TOOL_TYPE_STYLUS); idle(300) }
    private fun fingerTap(a: ReaderActivity, page: Int, x: Float, y: Float) { touch(a, page, listOf(x to y), MotionEvent.TOOL_TYPE_FINGER); idle(450) }

    private fun undoButton(a: ReaderActivity) = views(a.findViewById(R.id.toolEnd)).first { it.contentDescription == "Rückgängig" }
    private fun pdfText(f: File) = PDDocument.load(f).use { PDFTextStripper().getText(it) }
    /** Sitzungsarbeit im Hintergrund, Hauptschleife läuft weiter (runBlocking auf dem Hauptthread würde blockieren). */
    private fun <T> bg(block: suspend () -> T): T {
        var r: Result<T>? = null
        open.pdfreader.ultimate.io.DocSession.scope.launch { r = runCatching { block() } }
        assertTrue("Zeitüberschreitung", waitUntil(120) { r != null })
        return r!!.getOrThrow()
    }
    private fun save(a: ReaderActivity) { val s = a.session!!; assertTrue(bg { s.save(force = true) }); idle(200) }

    // ==================================================================== 1 + 2

    @Test fun undoArrowAndTextFieldLikeXodo() {
        val f = textPdf("V38_Formular.pdf")
        val a = open(f)
        val s = a.session!!
        a.showToolbar("Formular vorbereiten"); idle(200)
        // vorher eine Anmerkung (Rechteck), danach ein Formularfeld → der Pfeil macht zuerst das Feld rückgängig
        a.selectTool(Tool.RECT); idle()
        penDrag(a, 0, 100f, 300f, 220f, 250f)
        assertEquals(1, s.shapes.count { it.kind == ShapeKind.RECT })
        a.selectTool(Tool.FIELD_TEXT); idle()
        penDrag(a, 0, 300f, 200f, 480f, 178f)
        assertTrue("Feld angelegt", waitUntil(60) { s.fields.any { it.kind == FieldKind.TEXT } })
        idle(400)
        assertNull("kein Namensdialog (wie Xodo)", ShadowDialog.getLatestDialog()?.takeIf { it.isShowing && it is AlertDialog })
        val fld = s.fields.first { it.kind == FieldKind.TEXT }
        assertEquals("Textfeld", fld.name)
        val (font, size, color) = Forms.styleOf(fld)
        assertEquals("Sans", font); assertEquals(12f, size, 0.01f); assertEquals(android.graphics.Color.BLACK, color)
        // Schnellmenü des neuen Feldes: Stil, Eigenschaften, Ausfüllen, Löschen
        assertTrue(a.barPage.isShowing)
        val menu = views(a.barPage.content).mapNotNull { it.contentDescription?.toString() }.toList()
        assertTrue("$menu", listOf("Stil", "Eigenschaften", "Löschen").all { it in menu })
        shot(a.window.decorView, "v38_01_textfeld_neu.png")
        // Punkt 1: Pfeil ist aktiv und macht den Umbau (Feld) rückgängig
        assertTrue(s.newestIsStructure)
        assertTrue(s.canUndoAny)
        assertEquals("Rückgängig: Formular-Textfeld erstellt", undoButton(a).tooltipText)
        undoButton(a).performClick()
        assertTrue("Feld rückgängig", waitUntil(60) { s.fields.isEmpty() })
        idle(300)
        assertEquals("Rechteck bleibt", 1, s.shapes.count { it.kind == ShapeKind.RECT })
        assertFalse(s.newestIsStructure)
        undoButton(a).performClick(); idle(200)
        assertEquals("dann das Rechteck", 0, s.shapes.count { it.kind == ShapeKind.RECT })

        // Feld erneut anlegen und später direkt ausfüllen (Video 2: antippen → Tastatur → tippen)
        a.selectTool(Tool.FIELD_TEXT); idle()
        penDrag(a, 0, 300f, 200f, 480f, 178f)
        assertTrue(waitUntil(60) { s.fields.any { it.kind == FieldKind.TEXT } }); idle(400)
        a.selectHand(); idle(100)
        fingerTap(a, 0, 390f, 189f)
        assertTrue("direkt im Feld", a.inlineField.active)
        assertEquals("Textfeld", a.inlineField.fieldName)
        assertNull("kein Dialog", ShadowDialog.getLatestDialog()?.takeIf { it.isShowing && it is AlertDialog })
        a.inlineField.editText!!.setText("123"); idle(100)
        shot(a.window.decorView, "v38_02_textfeld_ausfuellen.png")
        fingerTap(a, 0, 200f, 600f)
        assertFalse(a.inlineField.active)
        assertEquals("123", s.fieldValue(s.fields.first { it.kind == FieldKind.TEXT }))
        shot(a.window.decorView, "v38_03_textfeld_ausgefuellt.png")
        // Stil ändern (Textfarbe/Größe/Schrift in /DA) und Feld löschen; Rückgängig über den Pfeil
        assertTrue(bg { s.restructure("Feldstil geändert") { doc -> Forms.setAppearance(doc, "Textfeld", Forms.appearanceString("Serif", 16f, android.graphics.Color.RED)) } })
        assertTrue("${s.fields.map { it.name + " " + it.da }}", waitUntil(30) { s.opened && Forms.styleOf(s.fields.first()).first == "Serif" })
        assertEquals(16f, Forms.styleOf(s.fields.first()).second, 0.01f)
        a.v38.deleteField(s.fields.first())
        assertTrue(waitUntil(30) { s.fields.isEmpty() })
        a.undoAny()
        assertTrue("Löschen rückgängig", waitUntil(30) { s.fields.size == 1 })
        // mit aktivem Werkzeug: vorhandenes Feld antippen → Schnellmenü statt Ausfüllen
        idle(300)
        a.selectTool(Tool.FIELD_TEXT); idle()
        penTap(a, 0, 390f, 189f)
        assertFalse(a.inlineField.active)
        assertTrue(a.barPage.isShowing)
        assertEquals("Textfeld", a.v38.lastFieldMenu)
    }

    // ==================================================================== 3 + 5

    @Test fun searchPageAndAreaRedaction() {
        val f = textPdf("V38_Schwaerzen.pdf")
        val a = open(f)
        val s = a.session!!
        // Leiste „Redigieren“: ANWENDEN vorn, vier Werkzeuge wie Xodo
        a.showToolbar("Redigieren"); idle(200)
        val row = a.findViewById<LinearLayout>(R.id.toolRow)
        val descs = views(row).mapNotNull { it.contentDescription?.toString() }.toList()
        assertTrue("$descs", descs.indexOf("Schwärzungen anwenden") in 0 until descs.indexOf("Schwärzen"))
        for (t in listOf(Tool.REDACT, Tool.REDACT_AREA, Tool.REDACT_PAGE, Tool.REDACT_SEARCH)) assertTrue(t.label, t in Toolbars.byName(ctx, "Redigieren").tools)
        shot(a.window.decorView, "v38_04_leiste_redigieren.png")

        // Punkt 3: Schwärzung durch Suche
        views(row).first { it.contentDescription == Tool.REDACT_SEARCH.label }.performClick(); idle(600)   // V49: Werkzeuge mit Dialog wirken nach 0,38 s
        assertNull("bleibt kein Dauerwerkzeug", a.activeTool)
        val rs = RedactSearch.last!!
        assertTrue(RedactSearch.lastDialog!!.isShowing)
        rs.search("2027"); idle(100)
        val n = rs.results.size
        assertEquals("je Seite 4 Zeilen mit 2027", 12, n)
        assertTrue(rs.results.all { it.snippet.contains("2027") })
        shot(RedactSearch.lastDialog!!.window!!.decorView, "v38_05_suche_treffer.png")
        rs.select(rs.results.indices.toList()); idle(100)
        shot(RedactSearch.lastDialog!!.window!!.decorView, "v38_06_suche_alle.png")
        val marked = rs.markSelected()
        assertEquals(n, marked.size)
        assertFalse(RedactSearch.lastDialog!!.isShowing)
        assertEquals(n, s.shapes.count { it.kind == ShapeKind.REDACT })
        // Groß-/Kleinschreibung, ganze Wörter
        assertEquals(0, RedactSearch.find("Projet 2027x", IntArray(12) { 0 }, "2027", false, true).size)
        assertEquals(1, RedactSearch.find("Projet 2027x", IntArray(12) { 0 }, "2027", false, false).size)
        assertEquals(0, RedactSearch.find("Projet", IntArray(6) { 0 }, "projet", true, false).size)

        // Punkt 5: Seitenredaktion (Dialog) – Seite 2
        idle(600)   // Sprung zur ersten Fundstelle (nachgereicht) abwarten
        a.goToPage(1); idle(300)
        assertTrue("Seite 2 angezeigt: ${a.pageMode} ${a.currentPage()}", waitUntil(10) { a.currentPage() == 1 })
        views(row).first { it.contentDescription == Tool.REDACT_PAGE.label }.performClick(); idle(600)
        val dlg = a.v38.lastDialog!!
        assertTrue(dlg.isShowing)
        val dTexts = views(dlg.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue("$dTexts", "Aktuelle Seite markieren: 2" in dTexts)
        shot(dlg.window!!.decorView, "v38_07_seitenredaktion.png")
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(300)
        val pageRedact = s.shapes.filter { it.kind == ShapeKind.REDACT && it.page == 1 && it.pts.size == 1 && it.pts[0][2] - it.pts[0][0] > 500f }
        assertEquals("ganze Seite 2 vorgemerkt", 1, pageRedact.size)
        // Bereichsredaktion: Rechteck auf Seite 1 über „Une ligne ordinaire …“ (Zeile 1)
        a.goToPage(0); idle(300)
        a.selectTool(Tool.REDACT_AREA); idle()
        penDrag(a, 0, 55f, 775f, 500f, 752f)
        val area = s.shapes.last()
        assertEquals(ShapeKind.REDACT, area.kind)
        assertEquals(android.graphics.Color.BLACK, area.fill)
        shot(a.window.decorView, "v38_08_bereichsredaktion.png")

        // ANWENDEN → endgültig
        val r = bg { s.applyRedactions() }
        assertNotNull(r)
        assertTrue(waitUntil(60) { s.opened && s.shapes.none { it.kind == ShapeKind.REDACT } }); idle(300)
        val txt = pdfText(f)
        assertFalse("2027 geschwärzt", txt.contains("2027"))
        assertFalse("Seite 2 leer", txt.contains("page 2"))
        assertTrue("Seite 3 bleibt", txt.contains("page 3, ligne 3."))
        assertFalse("Zeile 1 auf Seite 1 entfernt", txt.contains("page 1, ligne 1."))
        assertTrue("übriger Text bleibt", txt.contains("page 1, ligne 3."))
        shot(a.window.decorView, "v38_09_geschwaerzt.png")
    }

    // ==================================================================== 4

    @Test fun helpOverviewGroupedAndNotDraggable() {
        val a = open(textPdf("V38_Hilfe.pdf"))
        val groups = ToolHelp.groups(ctx)
        assertEquals(listOf("Annotieren", "Funktionsmarker", "Zeichnen", "Ausfüllen und Unterschreiben", "Formular vorbereiten", "Einfügen", "Messen", "Stifte", "Redigieren"),
            groups.map { it.first }.take(9))
        assertEquals(Toolbars.byName(ctx, "Redigieren").tools, groups.first { it.first == "Redigieren" }.second)
        for (t in ToolHelp.tools()) assertTrue("${t.label} in einer Gruppe", groups.any { t in it.second })
        val sh = ToolHelp.overview(a); idle(300)
        assertFalse("Scrollen zieht das Blatt nicht mit", sh.behavior.isDraggable)
        val heads = views(sh.window!!.decorView).filter { it.tag == "group" }.map { (it as TextView).text.toString() }.toList()
        assertEquals(groups.map { it.first }, heads)
        assertFalse("kein ✕ – Schließen mit Zurück", views(sh.window!!.decorView).any { it.contentDescription == "Schließen" })
        shot(sh.window!!.decorView, "v38_10_ueberblick_gruppiert.png")
        sh.onBackPressedDispatcher.onBackPressed(); idle(200)
        assertFalse(sh.isShowing)
        for (t in listOf(Tool.REDACT_AREA, Tool.REDACT_PAGE, Tool.REDACT_SEARCH, Tool.LINK, Tool.SOUND, Tool.ATTACH))
            assertTrue(t.label, ToolHelp.info(t).how.length > 20)
    }

    // ==================================================================== 6

    @Test fun linkToolWebsiteAndPage() {
        val f = textPdf("V38_Link.pdf")
        val a = open(f)
        val s = a.session!!
        LinkTemplates.add(ctx, "Google", "www.google.com")
        assertEquals("https://www.google.com", LinkTemplates.all(ctx).single().url)
        assertTrue(Tool.LINK in Toolbars.byName(ctx, "Einfügen").tools)
        a.selectTool(Tool.LINK); idle()
        penDrag(a, 0, 60f, 560f, 300f, 530f)
        val dlg = a.v38.lastDialog!!
        assertTrue(dlg.isShowing)
        val texts = views(dlg.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue(texts.containsAll(listOf("Link zu einer Website", "Link zu einer Seite in diesem PDF", "▾ Vorlagen")))
        shot(dlg.window!!.decorView, "v38_11_link_dialog.png")
        views(dlg.window!!.decorView).filterIsInstance<android.widget.EditText>().first { it.contentDescription == "Adresse" }.setText("www.google.com")
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        val link = s.shapes.single { it.kind == ShapeKind.LINK }
        assertEquals("https://www.google.com", ShapeData.str(link.data, "url"))
        assertEquals("ausgewählt", link.id, a.pages.selShapeId)
        // Seiten-Link
        penDrag(a, 0, 60f, 460f, 300f, 430f)
        val dlg2 = a.v38.lastDialog!!
        views(dlg2.window!!.decorView).filterIsInstance<android.widget.EditText>().first { it.contentDescription == "Seitenzahl" }.apply { requestFocus(); setText("3") }
        dlg2.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        assertEquals(2, s.shapes.filter { it.kind == ShapeKind.LINK }.maxByOrNull { it.created }!!.let { ShapeData.int(it.data, "page", -1) })
        save(a)
        // in der PDF: /Link mit /URI bzw. /Dest
        PDDocument.load(f).use { d ->
            val links = d.getPage(0).annotations.filter { it.subtype == "Link" }
            assertEquals(2, links.size)
            assertTrue(links.any { ((it.cosObject.getDictionaryObject(COSName.A) as? COSDictionary)?.getString(COSName.getPDFName("URI"))) == "https://www.google.com" })
            assertTrue(links.any { it.cosObject.getDictionaryObject(COSName.DEST) != null })
        }
        // Antippen (Hand): Website → Rückfrage „Webseite öffnen“; Seite → springt
        a.selectHand(); a.clearPageSelection(); idle(100)
        fingerTap(a, 0, 180f, 545f)
        val ask = a.v38.lastDialog!!
        assertTrue(ask.isShowing)
        assertTrue(views(ask.window!!.decorView).any { it is TextView && it.text.toString().contains("https://www.google.com") })
        shot(ask.window!!.decorView, "v38_12_webseite_oeffnen.png")
        ask.dismiss(); idle(100)
        fingerTap(a, 0, 180f, 445f)
        assertTrue("springt zu Seite 3", waitUntil(10) { a.pages.currentPage == 2 })
        // nach Neuöffnen wieder als Link-Form da
        val a2 = open(f)
        assertEquals(2, a2.session!!.shapes.count { it.kind == ShapeKind.LINK })
    }

    // ==================================================================== 7 + 8

    @Test fun attachmentToolAndDelete() {
        val f = textPdf("V38_Anhang.pdf")
        val a = open(f)
        val s = a.session!!
        val src = File(ctx.cacheDir, "notiz.txt").apply { writeText("Hallo Anhang V38") }
        a.selectTool(Tool.ATTACH); idle()
        penTap(a, 0, 400f, 600f)
        assertNotNull("Dateiauswahl angefordert", a.filePicked)
        a.filePicked!!.invoke(Uri.fromFile(src))
        assertTrue(waitUntil(20) { s.shapes.any { it.kind == ShapeKind.ATTACH } })
        val att = s.shapes.single { it.kind == ShapeKind.ATTACH }
        assertEquals("attach", ShapeData.str(att.data, "lmk"))
        assertEquals(att.id, a.pages.selShapeId)
        val menu = views(a.barPage.content).mapNotNull { it.contentDescription?.toString() }.toList()
        assertTrue("$menu", listOf("Öffnen", "Exportieren", "Stil", "Löschen").all { it in menu })
        shot(a.window.decorView, "v38_13_anhang.png")
        // Öffnen holt die eingebettete Datei aus der gespeicherten PDF
        a.media.open(att)
        assertTrue(waitUntil(20) { MediaShapes.last != null })
        val item = MediaShapes.last!!
        val bytes = java.io.ByteArrayOutputStream().also { o -> bg { s.writeAttachment(item, o) } }.toByteArray()
        assertEquals("Hallo Anhang V38", String(bytes))
        // in der PDF: FileAttachment mit eingebetteter Datei; Anhangliste kennt ihn
        PDDocument.load(f).use { d -> assertEquals(1, d.getPage(0).annotations.count { it.subtype == "FileAttachment" }) }
        val list = bg { s.attachments() }
        assertEquals(1, list.size)
        // nach Neuöffnen wieder eine Anhang-Form (eigene) – fremde Anhänge bleiben außen vor
        val a2 = open(f)
        val s2 = a2.session!!
        assertEquals(1, s2.shapes.count { it.kind == ShapeKind.ATTACH })
        // Punkt 7: Anhang aus der PDF löschen (Menü der Anhangliste)
        val items = bg { s2.attachments() }
        assertTrue(items.single().deletable)
        a2.attach.delete(s2, items)
        assertTrue(waitUntil(30) { open.pdfreader.ultimate.ui.AttachmentsUi.lastDeleted == 1 })
        idle(300)
        assertTrue(bg { s2.attachments() }.isEmpty())
        assertEquals(0, s2.shapes.count { it.kind == ShapeKind.ATTACH })
        PDDocument.load(f).use { d -> assertEquals(0, d.getPage(0).annotations.count { it.subtype == "FileAttachment" }) }
        // Rückgängig über den Pfeil
        a2.undoAny()
        assertTrue(waitUntil(30) { s2.shapes.count { it.kind == ShapeKind.ATTACH } == 1 })
    }

    // ==================================================================== 9

    @Test fun recordAudioAsSoundAnnotation() {
        val f = textPdf("V38_Audio.pdf")
        val a = open(f)
        val s = a.session!!
        AudioRecorderUi.assumePermission = true
        var phase = 0.0
        AudioRecorderUi.sourceFactory = { object : AudioRecorderUi.PcmSource {
            override fun start() = true
            override fun read(buf: ByteArray): Int {
                Thread.sleep(20)
                var i = 0
                while (i + 1 < buf.size) { val v = (sin(phase) * 12000).toInt(); phase += 2 * PI * 440 / AudioRecorderUi.RATE; buf[i] = (v and 0xFF).toByte(); buf[i + 1] = (v shr 8).toByte(); i += 2 }
                return buf.size
            }
            override fun stop() {}
        } }
        a.selectTool(Tool.SOUND); idle()
        penTap(a, 0, 420f, 640f)
        assertTrue("Aufnahmeleiste", a.recorder.showing)
        shot(a.window.decorView, "v38_14_aufnahmeleiste.png")
        a.recorder.startRecording()
        Thread.sleep(400); idle(200)
        assertTrue(a.recorder.isRecording)
        a.recorder.stopRecording()
        val secs = a.recorder.seconds
        assertTrue("aufgenommen: $secs s", secs > 0.1f)
        a.recorder.commit(); idle(200)
        assertFalse(a.recorder.showing)
        val snd = s.shapes.single { it.kind == ShapeKind.SOUND }
        assertEquals("sound", ShapeData.str(snd.data, "lmk"))
        val menu = views(a.barPage.content).mapNotNull { it.contentDescription?.toString() }.toList()
        assertTrue("$menu", listOf("Abspielen", "Exportieren", "Stil", "Löschen").all { it in menu })
        shot(a.window.decorView, "v38_15_audio.png")
        save(a)
        // PDF: Ton-Anmerkung 16 Bit, 22,05 kHz; als WAV exportierbar
        PDDocument.load(f).use { d ->
            val an = d.getPage(0).annotations.single { it.subtype == "Sound" }
            val st = an.cosObject.getDictionaryObject(COSName.getPDFName("Sound")) as com.tom_roush.pdfbox.cos.COSStream
            assertEquals(AudioRecorderUi.RATE, st.getInt(COSName.R))
            assertEquals(16, st.getInt(COSName.getPDFName("B")))
            assertEquals("Signed", st.getNameAsString(COSName.getPDFName("E")))
            val raw = st.createInputStream().use { it.readBytes() }
            assertEquals((secs * AudioRecorderUi.RATE * 2).toInt().toFloat(), raw.size.toFloat(), 4f)
            val items = Attachments.list(d)
            val wav = java.io.ByteArrayOutputStream().also { Attachments.write(items.single(), it) }.toByteArray()
            assertEquals("RIFF", String(wav.copyOfRange(0, 4)))
            assertEquals(raw.size + 44, wav.size)
        }
        a.media.play(snd)
        assertTrue(waitUntil(20) { MediaShapes.last?.kind == Attachments.Kind.SOUND })
        // ✕ verwirft ohne Form
        penTap(a, 0, 200f, 300f)
        a.recorder.discard(); idle()
        assertEquals(1, s.shapes.count { it.kind == ShapeKind.SOUND })
    }
}
