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
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputLayout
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
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.FieldKind
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.ConvertUi
import open.pdfreader.ultimate.ui.PageView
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * V40: 1 Kontrollkästchen ohne Namensabfrage, sofort verschieb-/größenveränderbar; 2 Word-Export bei aufgeschobenem
 * Lesemodus; 3/6 Werkzeuge mit dem Finger; 4/11 kleine Griffe, Auswahlliste ohne Vorgaben, Liste statt Dropdown;
 * 5 Ausrichten an Textzeilen; 7 Suchverlauf; 8 X im Suchfeld; 9 Gehe zu Seite; 10 Audio-Button; 12 flüssiges Verschieben.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V40Test {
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
    /** Seitenbild anfordern und fertig zeichnen lassen, dann Bildschirmfoto (sonst nur „Seite 1“-Platzhalter). */
    private fun shotPage(a: ReaderActivity, name: String) {
        val b = Bitmap.createBitmap(a.pages.width.coerceAtLeast(1), a.pages.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        a.pages.draw(Canvas(b)); waitUntil(5) { false }
        shot(a.window.decorView, name)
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
    private fun norm(r: FloatArray) = floatArrayOf(minOf(r[0], r[2]), minOf(r[1], r[3]), maxOf(r[0], r[2]), maxOf(r[1], r[3]))
    private fun noDialogShowing() = ShadowDialog.getLatestDialog()?.isShowing != true

    // ==================================================================== 1, 4, 6, 12: Kontrollkästchen

    @Test fun checkboxWithoutNameDialogMovableResizableByFinger() {
        val f = textPdf("V40_Kaestchen.pdf")
        val a = open(f)
        val s = a.session!!
        assertFalse("ohne „Mit dem Finger zeichnen“", a.prefs.fingerDraw)
        a.showToolbar("Formular vorbereiten"); idle(200)
        a.selectTool(Tool.FIELD_CHECK); idle()
        // Punkt 6: mit dem Finger antippen legt das Kästchen an – Punkt 1: ohne Namensabfrage
        fingerTap(a, 0, 450f, 400f)
        assertTrue(waitUntil(60) { s.fields.any { it.kind == FieldKind.CHECK } }); idle(500)
        assertTrue("kein Namensdialog", noDialogShowing())
        val fld = s.fields.single { it.kind == FieldKind.CHECK }
        assertEquals("Kontrollkästchen", fld.name)
        assertTrue("gleich ausgewählt", a.pages.selShapeId == PageView.FIELD_PREFIX + fld.name)
        assertTrue("winzige Griffe", PageView.HANDLE_R <= 3f)
        shotPage(a, "v40_01_kaestchen_neu.png")
        val r0 = norm(fld.widgets.first().rect)
        val structBefore = s.newestIsStructure
        assertTrue(structBefore)
        // gleich verschieben (innen ziehen) – Punkt 12: ohne Umbau/Neuöffnen, die Auswahl bleibt
        fingerDrag(a, 0, (r0[0] + r0[2]) / 2, (r0[1] + r0[3]) / 2, (r0[0] + r0[2]) / 2 - 60f, (r0[1] + r0[3]) / 2 - 50f)
        val r1 = norm(s.fields.single().widgets.first().rect)
        assertEquals(-60f, r1[0] - r0[0], 2f); assertEquals(-50f, r1[1] - r0[1], 2f)
        assertEquals("nur verschoben", r0[2] - r0[0], r1[2] - r1[0], 0.5f)
        assertFalse("kein Umbau (kein Flackern)", s.newestIsStructure)
        assertTrue("Auswahl bleibt", a.pages.selShapeId == PageView.FIELD_PREFIX + fld.name)
        PDDocument.load(f).use { d -> assertEquals("Datei erst beim Speichern", r0[0], d.getPage(0).annotations.single { it.subtype == "Widget" }.rectangle.lowerLeftX, 0.6f) }
        // Größe am rechten Rand ändern (kein Zielen auf einen Punkt: etwas außerhalb des Rahmens greifen)
        val my = (r1[1] + r1[3]) / 2
        fingerDrag(a, 0, r1[2] + 3f, my, r1[2] + 33f, my)
        val r2 = norm(s.fields.single().widgets.first().rect)
        assertEquals("breiter", (r1[2] - r1[0]) + 30f, r2[2] - r2[0], 3f)
        assertEquals("links fest", r1[0], r2[0], 0.6f)
        shotPage(a, "v40_02_kaestchen_groesser.png")
        // Rand antippen ohne Bewegung ändert nichts
        touch(a, 0, listOf(r2[2] + 2f to my), MotionEvent.TOOL_TYPE_FINGER); idle(300)
        assertArrayEquals(r2, norm(s.fields.single().widgets.first().rect), 0.01f)
        // Rückgängig/Wiederholen über den Pfeil
        a.undoAny(); idle(200)
        assertArrayEquals(r1, norm(s.fields.single().widgets.first().rect), 0.6f)
        s.redo(); idle(200)
        assertArrayEquals(r2, norm(s.fields.single().widgets.first().rect), 0.6f)
        save(a)
        PDDocument.load(f).use { d ->
            val w = d.getPage(0).annotations.single { it.subtype == "Widget" }.rectangle
            assertEquals(r2[0], w.lowerLeftX, 0.6f); assertEquals(r2[2], w.upperRightX, 0.6f)
        }
        // später: Hand – Antippen kreuzt an, langes Drücken wählt aus und verschiebt
        a.selectHand(); a.clearPageSelection(); idle(200)
        fingerTap(a, 0, (r2[0] + r2[2]) / 2, (r2[1] + r2[3]) / 2)
        assertEquals("Yes", s.fieldValue(s.fields.single()))
        fingerDrag(a, 0, (r2[0] + r2[2]) / 2, (r2[1] + r2[3]) / 2, (r2[0] + r2[2]) / 2, (r2[1] + r2[3]) / 2 + 80f, holdMs = 900)
        val r3 = norm(s.fields.single().widgets.first().rect)
        assertEquals("lange gedrückt verschoben", 80f, r3[1] - r2[1], 3f)
        assertEquals("Haken bleibt", "Yes", s.fieldValue(s.fields.single()))
        // Name nur über „Eigenschaften“ (Schnellmenü)
        a.v38.fieldProperties(s.fields.single()); idle(200)
        val d = a.v38.lastDialog!!
        views(d.window!!.decorView).filterIsInstance<EditText>().first().setText("Zustimmung")
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(waitUntil(60) { s.fields.singleOrNull()?.name == "Zustimmung" })
        idle(300)
        PDDocument.load(f).use { doc -> assertNotNull(doc.documentCatalog.acroForm.getField("Zustimmung")) }
    }

    // ==================================================================== 11: Auswahlliste

    @Test fun listFieldWithoutDefaultsAndListMode() {
        val f = textPdf("V40_Liste.pdf")
        val a = open(f)
        val s = a.session!!
        a.showToolbar("Formular vorbereiten"); idle(200)
        a.selectTool(Tool.FIELD_LIST); idle()
        fingerTap(a, 0, 450f, 400f)
        assertTrue(waitUntil(60) { s.fields.any { it.kind == FieldKind.COMBO } }); idle(500)
        assertTrue("kein Namensdialog", noDialogShowing())
        val c = s.fields.single()
        assertTrue("keine „Option 1/2“", c.options.isEmpty())
        assertTrue(a.pages.selShapeId == PageView.FIELD_PREFIX + c.name)
        PDDocument.load(f).use { d -> val fl = d.documentCatalog.acroForm.getField(c.name); assertTrue(fl is PDComboBox); assertTrue((fl as PDComboBox).options.isEmpty()) }
        shotPage(a, "v40_03_liste_neu.png")
        // Eigenschaften: Optionen und „Als Liste statt Dropdown“
        a.v38.fieldProperties(c); idle(200)
        val d = a.v38.lastDialog!!
        val texts = views(d.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue(texts.any { it.startsWith("Liste: alle Optionen") })
        views(d.window!!.decorView).filterIsInstance<EditText>().first { it.hint == "Eine Option pro Zeile" }.setText("Rot\nGrün\nBlau")
        views(d.window!!.decorView).filterIsInstance<MaterialSwitch>().first { it.text.toString() == "Als Liste statt Dropdown" }.isChecked = true
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(waitUntil(60) { s.fields.singleOrNull()?.kind == FieldKind.LIST }); idle(400)
        val l = s.fields.single()
        assertEquals(listOf("Rot", "Grün", "Blau"), l.options.map { it.second })
        // Liste vergrößern, damit alle Zeilen sichtbar sind (Rand unten ziehen), dann die zweite Zeile antippen
        a.v38.selectField(l, l.widgets.first()); idle(200)
        val r = norm(l.widgets.first().rect)
        val cx = (r[0] + r[2]) / 2
        fingerDrag(a, 0, cx, r[1] - 3f, cx, r[1] - 33f)
        val r2 = norm(s.fields.single().widgets.first().rect)
        assertEquals((r[3] - r[1]) + 30f, r2[3] - r2[1], 3f)
        a.selectHand(); a.clearPageSelection(); idle(200)
        val l2 = s.fields.single()
        val rowH = open.pdfreader.ultimate.ui.ShapeDraw.listRowH(l2, l2.widgets.first())
        fingerTap(a, 0, cx, r2[3] - rowH * 1.5f)
        assertEquals("zweite Zeile gewählt", "Grün", s.fieldValue(s.fields.single()))
        shotPage(a, "v40_04_liste_gruen.png")
        save(a)
        PDDocument.load(f).use { doc ->
            val fl = doc.documentCatalog.acroForm.getField(l.name)
            assertTrue("Listenfeld in der PDF", fl is PDListBox)
            assertEquals(listOf("Rot", "Grün", "Blau"), (fl as PDListBox).optionsDisplayValues)
            assertEquals(listOf("Grün"), fl.value)
        }
        // leere Auswahlliste antippen → Hinweis „Optionen eintragen“
        a.selectTool(Tool.FIELD_LIST); idle()
        fingerTap(a, 0, 450f, 250f)
        assertTrue(waitUntil(60) { s.fields.size == 2 }); idle(500)
        a.selectHand(); a.clearPageSelection(); idle(200)
        val e = s.fields.first { it.options.isEmpty() }
        val er = norm(e.widgets.first().rect)
        fingerTap(a, 0, (er[0] + er[2]) / 2, (er[1] + er[3]) / 2)
        val hint = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(views(hint.window!!.decorView).filterIsInstance<TextView>().any { it.text.toString().contains("noch keine Optionen") })
    }

    // ==================================================================== 2: Word-Export

    @Test fun wordExportNotEmptyWhenReadingTextIsDeferred() {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString("default_view", "page").commit()
        val f = textPdf("V40_Word.pdf", pages = 36)
        val a = open(f)
        val s = a.session!!
        assertFalse("großes PDF in der Seitenansicht: Lesemodus-Text aufgeschoben", s.reflowReady)
        val dir = File(ctx.cacheDir, "v40word").apply { deleteRecursively(); mkdirs() }
        ConvertUi.testOutput = { File(dir, it) }
        a.convert.run(Tool.TO_WORD, listOf(5))
        assertTrue(waitUntil(120) { a.convert.lastResult != null })
        val docx = dir.listFiles()!!.single { it.name.endsWith(".docx") }
        assertTrue("nicht leer: ${docx.length()}", docx.length() > 1000)
        ZipFile(docx).use { z -> val xml = z.getInputStream(z.getEntry("word/document.xml")).readBytes().decodeToString(); assertTrue(xml.contains("la page 6")) }
    }

    // ==================================================================== 3/6: Ausschnitt mit dem Finger

    @Test fun snapshotWorksWithFinger() {
        val f = textPdf("V40_Ausschnitt.pdf", pages = 1)
        val a = open(f)
        a.selectTool(Tool.SNAPSHOT); idle(200)
        a.snapshot.mode = SnapshotUi.RECT
        fingerDrag(a, 0, 60f, 780f, 300f, 600f)
        assertTrue("Finger zieht einen Ausschnitt auf", waitUntil(10) { a.snapshot.lastBitmap != null })
        assertTrue(Tool.FIELD_CHECK.fingerOk && Tool.SNAPSHOT.fingerOk && Tool.AUDIO_BTN.fingerOk)
        assertFalse("Zeichnen bleibt beim Stift", Tool.PEN.fingerOk || Tool.HIGHLIGHT.fingerOk)
    }

    // ==================================================================== 5: Ausrichten an Textzeilen

    @Test fun fieldSnapsBetweenTextOnSameLine() {
        val f = File(ctx.cacheDir, "V40_Ausrichten.pdf")
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                for ((x, t) in listOf(60f to "Nom :", 330f to "Prénom :")) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(x, 700f); cs.showText(t); cs.endText() }
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, 640f); cs.showText("Adresse : ______________________"); cs.endText()
            }
            d.save(f)
        }
        val a = open(f)
        val s = a.session!!
        assertTrue(waitUntil(60) { s.reflowReady })
        val ln = a.v40.linesOf(s, 0).single { abs(it.base - 700f) < 1f }
        assertEquals("zwei Textteile", 2, ln.runs.size)
        val nomEnd = ln.runs[0][1]
        val lc = (ln.top + ln.bottom) / 2
        a.showToolbar("Formular vorbereiten"); idle(200)
        a.selectTool(Tool.FIELD_TEXT); idle()
        penDrag(a, 0, 120f, 500f, 240f, 484f)
        assertTrue(waitUntil(60) { s.fields.any { it.kind == FieldKind.TEXT } }); idle(500)
        val r0 = norm(s.fields.single().widgets.first().rect)
        val h = r0[3] - r0[1]
        // in die Lücke hinter „Nom :“ ziehen, etwas zu hoch und mit Abstand – rastet ein
        val cx = (r0[0] + r0[2]) / 2; val cy = (r0[1] + r0[3]) / 2
        val tx = nomEnd + 10f + (r0[2] - r0[0]) / 2; val ty = lc + 3f
        fingerDrag(a, 0, cx, cy, tx, ty)
        val r1 = norm(s.fields.single().widgets.first().rect)
        assertEquals("links an „Nom :“", nomEnd + 3f, r1[0], 0.8f)
        assertEquals("Mitte der Zeile", lc, (r1[1] + r1[3]) / 2, 0.8f)
        assertEquals("Höhe bleibt", h, r1[3] - r1[1], 0.3f)
        shotPage(a, "v40_05_ausgerichtet.png")
        // weit weg von Text: kein Einrasten
        val c1x = (r1[0] + r1[2]) / 2; val c1y = (r1[1] + r1[3]) / 2
        fingerDrag(a, 0, c1x, c1y, c1x + 40f, c1y - 150f)
        val r2 = norm(s.fields.single().widgets.first().rect)
        assertEquals(r1[0] + 40f, r2[0], 2f)
        assertEquals(r1[1] - 150f, r2[1], 2f)
        // Füllstriche „____“ gelten als Lücke: Feld rastet hinter „Adresse :“ ein
        val la = a.v40.linesOf(s, 0).single { abs(it.base - 640f) < 1f }
        assertEquals("Unterstriche sind kein Text", 1, la.runs.size)
        val snapped = a.v40.snapFieldRect(0, floatArrayOf(la.runs[0][1] + 8f, 636f, la.runs[0][1] + 128f, 652f))!!
        assertEquals(la.runs[0][1] + 3f, snapped.first[0], 0.5f)
        // abschaltbar
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putBoolean("field_snap", false).commit()
        assertNull(a.v40.snapFieldRect(0, floatArrayOf(la.runs[0][1] + 8f, 636f, la.runs[0][1] + 128f, 652f)))
    }

    // ==================================================================== 7, 8: Suchverlauf und X

    @Test fun searchHistoryAndClearButton() {
        val f = textPdf("V40_Suche.pdf")
        val a = open(f)
        val s = a.session!!
        assertTrue(waitUntil(60) { s.reflowReady })
        a.openSearch("officiel"); idle(200)
        a.openSearch("ligne 3"); idle(200)
        assertEquals(listOf("ligne 3", "officiel"), a.prefs.searchHistory)
        assertTrue(a.pages.searchHits.isNotEmpty())
        val clear = a.findViewById<View>(R.id.searchClear)
        assertEquals("X sichtbar", View.VISIBLE, clear.visibility)
        shotPage(a, "v40_06_suche_x.png")
        clear.performClick(); idle(200)
        val et = a.findViewById<EditText>(R.id.searchText)
        assertEquals("", et.text.toString())
        assertTrue("Treffer zurückgesetzt", a.pages.searchHits.isEmpty())
        assertEquals("Suchleiste bleibt", View.VISIBLE, a.findViewById<View>(R.id.searchBar).visibility)
        assertEquals(View.GONE, clear.visibility)
        assertEquals("Verlauf angezeigt", listOf("ligne 3", "officiel"), a.v40.shownHistory)
        shotPage(a, "v40_07_suchverlauf.png")
        // Tippen filtert
        et.setText("off"); idle(100)
        assertEquals(listOf("officiel"), a.v40.shownHistory)
        // Eintrag antippen: ins Suchfeld und suchen
        a.v40.pick("officiel"); idle(200)
        assertEquals("officiel", et.text.toString())
        assertEquals(3 * 12, a.pages.searchHits.size)
        assertNull(a.v40.shownHistory)
        assertEquals("Doppelte nur einmal, neuester vorn", listOf("officiel", "ligne 3"), a.prefs.searchHistory)
        a.closeSearch(); idle(100)
    }

    // ==================================================================== 9: Gehe zu Seite

    @Test fun pageIndicatorOpensGoToPage() {
        val f = textPdf("V40_Seite.pdf", pages = 5)
        val a = open(f)
        a.findViewById<View>(R.id.pageChip).performClick(); idle(200)
        val d = a.v40.lastGoto!!
        assertTrue(d.isShowing)
        val til = views(d.window!!.decorView).filterIsInstance<TextInputLayout>().first()
        assertEquals("Seitenzahl (1 - 5)", til.hint.toString())
        val texts = views(d.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue(texts.toString(), texts.contains("Gehe zu Seite"))
        assertEquals("ABBRECHEN", d.getButton(AlertDialog.BUTTON_NEGATIVE).text.toString())
        shot(d.window!!.decorView, "v40_08_gehe_zu_seite.png")
        val et = views(d.window!!.decorView).filterIsInstance<EditText>().first()
        et.setText("9"); d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        assertTrue("ungültig: bleibt offen", d.isShowing)
        assertNotNull(til.error)
        et.setText("4"); et.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO); idle(400)
        assertFalse(d.isShowing)
        assertTrue(waitUntil(10) { a.pages.currentPage == 3 })
    }

    // ==================================================================== 10: Audio-Button

    private fun wav(seconds: Float = 0.5f): ByteArray {
        val rate = 8000; val n = (rate * seconds).toInt()
        val data = ByteArray(n * 2) { if (it % 2 == 0) ((it / 2 % 40) * 3).toByte() else 0 }
        val b = java.nio.ByteBuffer.allocate(44 + data.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + data.size); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(rate); b.putInt(rate * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(data.size); b.put(data)
        return b.array()
    }

    @Test fun audioButtonLinkedToAttachmentAndToOwnFile() {
        val f = textPdf("V40_AudioButton.pdf", pages = 2)
        PDDocument.load(f).use { d ->
            val bytes = wav()
            val ef = PDEmbeddedFile(d, bytes.inputStream()); ef.size = bytes.size; ef.subtype = "audio/wav"
            val spec = PDComplexFileSpecification().apply { file = "Piste 01.wav"; fileUnicode = "Piste 01.wav"; embeddedFile = ef; embeddedFileUnicode = ef; fileDescription = "Piste 01 - p. 1" }
            val tree = PDEmbeddedFilesNameTreeNode(); tree.names = mapOf("Piste 01.wav" to spec)
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { embeddedFiles = tree }
            d.save(f)
        }
        val a = open(f)
        val s = a.session!!
        assertTrue(Tool.AUDIO_BTN in Toolbars.byName(ctx, "Einfügen").tools)
        a.selectTool(Tool.AUDIO_BTN); idle()
        fingerTap(a, 0, 420f, 300f)
        assertTrue(waitUntil(30) { a.v40.lastChooser?.isShowing == true })
        assertEquals(listOf("Piste 01.wav"), a.v40.lastChoices.map { it.name })
        shot(a.v40.lastChooser!!.window!!.decorView, "v40_09_audio_waehlen.png")
        a.v40.lastChooser!!.listView.performItemClick(null, 0, 0); idle(300)
        val btn = s.shapes.single { it.kind == ShapeKind.AUDIO_BTN }
        assertEquals("Piste 01.wav", ShapeData.str(btn.data, "ref"))
        assertEquals("Piste 01 - p. 1", btn.text)
        assertEquals("ausgewählt", btn.id, a.pages.selShapeId)
        shotPage(a, "v40_10_audio_button.png")
        // Antippen (Hand) spielt das verknüpfte Audio
        a.selectHand(); a.clearPageSelection(); idle(200)
        val c = btn.bounds()
        fingerTap(a, 0, (c[0] + c[2]) / 2, (c[1] + c[3]) / 2)
        assertTrue(waitUntil(20) { a.v40.lastPlayed?.first == btn.id })
        assertEquals("Piste 01.wav", a.v40.lastPlayed!!.second.name)
        save(a)
        PDDocument.load(f).use { d ->
            val an = d.getPage(0).annotations.single { it.subtype == "Link" }
            assertTrue(an.cosObject.getString(COSName.getPDFName("LMData"))!!.contains("abtn"))
            assertNotNull("Darstellung für andere Apps", an.appearance?.normalAppearance)
        }
        // eigene Audiodatei vom Gerät: am Button eingebettet, auch unter „Anhänge“
        val src = File(ctx.cacheDir, "Ansage.wav").apply { writeBytes(wav(0.3f)) }
        val (data, label) = bg { a.v40.importAudio(Uri.fromFile(src)) }!!
        assertEquals("Ansage", label)
        val now = System.currentTimeMillis()
        val own = open.pdfreader.ultimate.core.Shape(PageView.newId(), ShapeKind.AUDIO_BTN, 1, listOf(floatArrayOf(100f, 100f, 200f, 124f)), 0xFF43A047.toInt(),
            width = 1f, text = label, created = now, modified = now, data = data)
        s.addShape(own); idle(100)
        save(a)
        val item = bg { a.v40.resolve(s, s.shape(own.id)!!) }
        assertNotNull(item); assertEquals("Ansage.wav", item!!.name)
        assertTrue(bg { s.attachments() }.any { it.name == "Ansage.wav" })
        // nach dem Neuöffnen wieder Audio-Buttons
        a.finish(); idle(300)
        val b2 = open(f)
        assertEquals(2, b2.session!!.shapes.count { it.kind == ShapeKind.AUDIO_BTN })
    }
}
