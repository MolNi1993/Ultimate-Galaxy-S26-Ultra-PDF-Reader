package open.pdfreader.ultimate

import android.app.Activity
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
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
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
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.PdfShapes
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.DocumentPanel
import open.pdfreader.ultimate.ui.OutlineEditor
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.TextCard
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

/**
 * V34: (1) Reiter „Anhänge“ nur bei PDFs mit Anhängen (Option „immer“), (2) „Kapitel exportieren“ ohne Löschen,
 * (3) Werkzeug „Spoiler“ (Lösung mit einem Tipp aufdecken). Auftrag B: N1 umwandeln (nur mit V34_N1/V34_N1_OUT).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V34Test {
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

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun clickText(root: View, label: String) = views(root).filterIsInstance<TextView>().first { it.text.toString() == label && it.isClickable }.performClick().also { idle(160) }
    private fun clickDescription(root: View, label: String) = views(root).first { it.contentDescription?.toString() == label && it.visibility == View.VISIBLE }.performClick().also { idle(160) }
    private fun button(d: AlertDialog, label: String) = views(d.window!!.decorView).filterIsInstance<Button>().first { it.text.toString() == label }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    /** Lesebildschirm samt schwebender Spoiler-Karte (eigenes Fenster) in ein Bild. */
    private fun shotWithPopup(a: ReaderActivity, name: String) {
        val root = a.window.decorView
        val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); root.draw(c)
        val card = a.spoiler.view
        val loc = IntArray(2); card.getLocationInWindow(loc)
        val pop = card.rootView
        val pl = IntArray(2); pop.getLocationOnScreen(pl)
        c.save(); c.translate(pl[0].toFloat(), pl[1].toFloat()); pop.draw(c); c.restore()
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun open(f: File, page: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        if (page) a.setPageMode(true)
        idle(300)
        return a
    }
    private fun textPdf(name: String, pages: Int = 3): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(pages) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    for (l in 0 until 12) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 13f); cs.newLineAtOffset(60f, 760f - l * 22f); cs.showText("Frage ${l + 1}: une carte d'identité, Seite ${p + 1}"); cs.endText() }
                }
            }
            d.save(f)
        }
        return f
    }

    /** Fingertipp bzw. Stiftzug auf der Seite (Benutzerraum-Punkte). */
    private fun touch(a: ReaderActivity, page: Int, pts: List<Pair<Float, Float>>, tool: Int) {
        val m = a.pages.userToScreen(page)!!
        val xy = pts.map { (x, y) -> floatArrayOf(x, y).also { m.mapPoints(it) } }
        val down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        fun ev(action: Int, p: FloatArray) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = p[0]; y = p[1]; pressure = 0.5f; size = 0.1f })
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, c, 0, 0, 1f, 1f, 0,
                0, if (tool == MotionEvent.TOOL_TYPE_STYLUS) 0x4002 else 0x1002, 0)
            try { a.pages.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        ev(MotionEvent.ACTION_DOWN, xy.first())
        for (p in xy.drop(1)) { idle(8); ev(MotionEvent.ACTION_MOVE, p) }
        idle(4); ev(MotionEvent.ACTION_UP, xy.last()); idle(60)
    }
    private fun fingerTap(a: ReaderActivity, page: Int, x: Float, y: Float) { touch(a, page, listOf(x to y), MotionEvent.TOOL_TYPE_FINGER); idle(450) }
    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 8) = (0..n).map { i -> (x0 + (x1 - x0) * i / n) to (y0 + (y1 - y0) * i / n) }

    // ==================================================================== Punkt 1

    @Test fun attachmentsTabOnlyWhenThereAreAttachments() {
        // ohne Anhänge: drei Reiter; „Anhänge“ angefragt → Gliederung
        val a = open(textPdf("V34_OhneAnhang.pdf"))
        val s = a.session!!
        assertTrue(waitUntil(20) { s.attachmentsLoaded != null })
        val p1 = requireNotNull(a.chrome.panel(DocumentPanel.TAB_ATTACHMENTS)); idle(300)
        val tabs1 = views(p1.window!!.decorView).filter { it.contentDescription?.toString() in setOf("Lesezeichen", "Gliederung", "Anmerkungen", "Anhänge") }.map { it.contentDescription.toString() }.toList()
        assertEquals(listOf("Lesezeichen", "Gliederung", "Anmerkungen"), tabs1)
        assertTrue(texts(p1.window!!.decorView).contains("Gliederung"))
        shot(p1.window!!.decorView, "v34_01_drei_reiter.png")
        p1.dismiss(); idle(100)
        assertEquals(1, s.panelTab)
        // Option „immer zeigen“
        sp.edit().putBoolean("attachments_tab_always", true).commit()
        val p2 = requireNotNull(a.chrome.panel(DocumentPanel.TAB_ATTACHMENTS)); idle(300)
        assertTrue(views(p2.window!!.decorView).any { it.contentDescription?.toString() == "Anhänge" })
        assertTrue(texts(p2.window!!.decorView).contains("Diese PDF enthält keine Anhänge."))
        p2.dismiss(); idle(100)
        sp.edit().putBoolean("attachments_tab_always", false).commit()
        // mit Anhang: vier Reiter
        val f = File(ctx.cacheDir, "V34_MitAnhang.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle.A4))
            val ef = PDEmbeddedFile(d, "Hallo".toByteArray().inputStream()).apply { subtype = "text/plain"; size = 5 }
            val spec = PDComplexFileSpecification().apply { file = "hallo.txt"; embeddedFile = ef }
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { embeddedFiles = PDEmbeddedFilesNameTreeNode().apply { names = mapOf("hallo.txt" to spec) } }
            d.save(f)
        }
        val b = open(f)
        assertTrue(waitUntil(20) { b.session!!.attachmentsLoaded != null })
        val p3 = requireNotNull(b.chrome.panel(DocumentPanel.TAB_ATTACHMENTS)); idle(300)
        assertTrue(views(p3.window!!.decorView).any { it.contentDescription?.toString() == "Anhänge" })
        assertTrue(texts(p3.window!!.decorView).contains("hallo.txt"))
        p3.dismiss(); idle(100)
        // Einstellung vorhanden (Ansicht), Standard aus
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_view")!!.performClick(); idle(300)
        val pref = frag().findPreference<SwitchPreferenceCompat>("attachments_tab_always")!!
        assertFalse(pref.isChecked)
        assertEquals("Reiter „Anhänge“ immer zeigen", pref.title.toString())
    }

    // ==================================================================== Punkt 2

    /** Sechs Seiten, Gliederung A (S. 1–2), B (S. 3–4), C (S. 5–6). */
    private fun chapterPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val pages = List(6) { PDPage(PDRectangle.A4).also(d::addPage) }
            for ((p, pg) in pages.withIndex()) PDPageContentStream(d, pg).use { cs ->
                val tag = "ABC"[p / 2]
                if (p % 2 == 0) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 18f); cs.newLineAtOffset(60f, 780f); cs.showText("Kapitel $tag"); cs.endText() }
                for (l in 0 until 20) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(60f, 745f - l * 16f); cs.showText("$tag Text Zeile ${l + 1} auf Seite ${p + 1}."); cs.endText() }
            }
            val outline = PDDocumentOutline()
            for (k in 0 until 3) outline.addLast(PDOutlineItem().apply { title = "Kapitel ${"ABC"[k]}"; destination = PDPageXYZDestination().apply { page = pages[k * 2]; top = 805 } })
            d.documentCatalog.documentOutline = outline
            d.save(f)
        }
        return f
    }
    private fun pageText(f: File, page: Int) = PDDocument.load(f).use { d -> PDFTextStripper().apply { startPage = page + 1; endPage = page + 1 }.getText(d).trim() }

    @Test fun exportChapterWithoutDeleting() {
        val f = chapterPdf("V34_Kapitel.pdf")
        val oldB1 = pageText(f, 2); val oldB2 = pageText(f, 3)
        val before = f.readBytes()
        val a = open(f)
        val s = a.session!!
        OutlineEditor.lastDialog = null; OutlineEditor.lastExportNotice = null
        a.v4.outlineEditor()
        assertTrue(waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true && ShadowDialog.getLatestDialog() !is AlertDialog })
        val editor = ShadowDialog.getLatestDialog()
        val root = editor.window!!.decorView
        idle(260)
        clickDescription(root, "Kapitel B")
        clickText(root, "Löschen")
        val d = OutlineEditor.lastDialog!!
        // PDF 2: neue Option unter „Kapitel exportieren und löschen“
        val labels = views(d.window!!.decorView).filterIsInstance<Button>().filter { it.isShown }.map { it.text.toString() }.toList()
        assertEquals(listOf("Auch Seiten löschen", "Kapitel exportieren und löschen", "Kapitel exportieren"), labels.filter { it != "Abbrechen" && it != "Löschen" })
        assertTrue(button(d, "Kapitel exportieren").isEnabled)
        shot(d.window!!.decorView, "v34_02_kapitel_exportieren.png")
        button(d, "Kapitel exportieren").performClick(); idle(100)
        val req = shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, req.intent.action)
        assertEquals("Kapitel B.pdf", req.intent.getStringExtra(Intent.EXTRA_TITLE))
        val target = File(ctx.cacheDir, "Kapitel_B_export.pdf")
        shadowOf(a).receiveResult(req.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))
        assertTrue(waitUntil { OutlineEditor.lastExportNotice != null })
        assertEquals("Kapitel exportiert: Kapitel B.pdf", OutlineEditor.lastExportNotice)
        // neue Datei = Kapitelseiten
        PDDocument.load(target).use { doc ->
            assertEquals(2, doc.numberOfPages)
            assertEquals(listOf("Kapitel B"), PageOps.readOutline(doc).map { it.title })
        }
        assertEquals(oldB1, pageText(target, 0)); assertEquals(oldB2, pageText(target, 1))
        // nichts gelöscht: Editor offen, Punkt noch da, Datei unverändert
        assertTrue(editor.isShowing)
        assertTrue(texts(root).contains("Kapitel B"))
        idle(500)
        assertEquals(6, s.pageBoxes.size)
        assertEquals(listOf("Kapitel A", "Kapitel B", "Kapitel C"), s.rd.outline.map { it.title })
        assertArrayEquals(before, f.readBytes())
        clickText(root, "Fertig")
        assertTrue(waitUntil { !editor.isShowing })
        PDDocument.load(f).use { doc -> assertEquals(6, doc.numberOfPages); assertEquals(3, PageOps.readOutline(doc).size) }
    }

    // ==================================================================== Punkt 3

    @Test fun spoilerToolRevealsWithOneTap() {
        val f = textPdf("V34_Spoiler.pdf")
        val a = open(f)
        val s = a.session!!
        val page = 0
        a.pages.goToPage(page); idle(200)
        assertTrue(Tool.SPOILER in Toolbars.byName(ctx, "Einfügen").tools)
        assertTrue(Tool.SPOILER in Toolbars.byName(ctx, "Alle").tools)
        // anlegen: Kästchen aufziehen → Lösung eingeben (nur beim Anlegen mit Tastatur)
        a.selectTool(Tool.SPOILER); idle()
        touch(a, page, line(40f, 748f, 56f, 766f), MotionEvent.TOOL_TYPE_STYLUS)
        val card = TextCard.last!!
        assertTrue(card.isShowing)
        assertTrue(texts(card.window!!.decorView).contains("Lösung (Spoiler)"))
        TextCard.lastField!!.setText("a) un passeport")
        views(card.window!!.decorView).filterIsInstance<TextView>().first { it.text.toString().equals("Speichern", true) && it.isClickable }.performClick(); idle(200)
        val sp1 = s.shapes.single()
        assertTrue(ShapeData.spoiler(sp1))
        assertEquals(ShapeKind.RECT, sp1.kind)
        assertEquals("a) un passeport", sp1.text)
        assertEquals(sp1.color, sp1.fill)
        assertNull("kein Bearbeitungsmodus nach dem Anlegen", a.pages.selShapeId)
        // zweiter Spoiler mit langer Lösung
        touch(a, page, line(40f, 704f, 56f, 722f), MotionEvent.TOOL_TYPE_STYLUS)
        val long = (1..40).joinToString(" ") { "Satz $it der ausführlichen Lösung." }
        TextCard.lastField!!.setText(long)
        views(TextCard.last!!.window!!.decorView).filterIsInstance<TextView>().first { it.text.toString().equals("Speichern", true) && it.isClickable }.performClick(); idle(200)
        val sp2 = s.shapes.first { it.text == long }
        a.selectHand(); idle(200)
        val lastCard = TextCard.last

        // ein Fingertipp deckt auf – ohne Tastatur, ohne Fenster, ohne Bearbeitungsmodus
        fingerTap(a, page, 48f, 757f)
        assertTrue(a.spoiler.isShowing)
        assertEquals("a) un passeport", a.spoiler.shownText)
        assertTrue("keine Texteingabe (Tastatur)", TextCard.last.let { it == null || (it === lastCard && !it.isShowing) })
        assertNull(a.pages.selShapeId)
        assertFalse(a.barPage.isShowing)
        shotWithPopup(a, "v34_03_spoiler_aufgedeckt.png")
        // daneben tippen schließt (ohne Vollbild umzuschalten)
        val full = a.fullscreen
        fingerTap(a, page, 300f, 400f)
        assertFalse(a.spoiler.isShowing)
        assertEquals(full, a.fullscreen)
        // anderen Spoiler antippen, während einer offen ist → gleich dieser
        a.onTapContent(page, 48f, 757f, -1, false); idle(100)
        assertTrue(a.spoiler.isShowing)
        a.onTapContent(page, 48f, 713f, -1, false); idle(100)
        assertTrue(a.spoiler.isShowing)
        assertEquals(long, a.spoiler.shownText)
        assertTrue("lange Lösung: Höhe begrenzt", a.spoiler.view.height <= (a.pages.height * 0.45f + 2).toInt() + (48 * ctx.resources.displayMetrics.density).toInt())
        shotWithPopup(a, "v34_04_spoiler_lang.png")
        // Zurück-Taste schließt
        a.onBackPressedDispatcher.onBackPressed(); idle(100)
        assertFalse(a.spoiler.isShowing)
        assertFalse(a.isFinishing)
        // Blättern schließt
        a.onTapContent(page, 48f, 757f, -1, false); idle(100)
        assertTrue(a.spoiler.isShowing)
        a.onUserScroll()
        assertFalse(a.spoiler.isShowing)
        // Bearbeiten über den Stift in der Karte → gewohntes Schnellmenü mit „Lösung bearbeiten“
        a.onTapContent(page, 48f, 757f, -1, false); idle(100)
        views(a.spoiler.view).first { it.contentDescription?.toString() == "Spoiler bearbeiten" }.performClick(); idle(200)
        assertFalse(a.spoiler.isShowing)
        assertEquals(sp1.id, a.pages.selShapeId)
        assertTrue(a.barPage.isShowing)
        a.clearPageSelection(); idle(100)
        // Liste der Anmerkungen verrät die Lösung nicht
        val panel = requireNotNull(a.chrome.panel(2)); idle(300)
        val t = texts(panel.window!!.decorView)
        assertTrue(t.toString(), t.any { it.contains("Lösung verborgen") })
        assertFalse(t.any { it.contains("passeport") })
        panel.dismiss(); idle(100)

        // in der PDF: /Square mit /Subj „Spoiler“, LMData, /Contents = Lösung
        assertTrue(waitUntil(30) { !s.hasPending })
        PDDocument.load(f).use { d ->
            val an = d.getPage(page).annotations.filter { it.subtype == "Square" }
            assertEquals(2, an.size)
            val x = an.first { it.contents == "a) un passeport" }.cosObject
            assertEquals("Spoiler", x.getString(COSName.getPDFName("Subj")))
            assertTrue(x.getString(PdfShapes.KEY_DATA)!!.contains("\"spoiler\":1"))
            // wieder eingelesen: Spoiler
            val back = PdfShapes(d, { null }).read(emptyList())
            assertEquals(2, back.count { ShapeData.spoiler(it) })
        }
        // auch ohne LMData (z. B. aus einer anderen App) am Betreff erkannt
        val g = File(ctx.cacheDir, "V34_Fremd.pdf")
        PDDocument.load(f).use { d ->
            for (an in d.getPage(page).annotations) an.cosObject.removeItem(PdfShapes.KEY_DATA)
            d.save(g)
        }
        PDDocument.load(g).use { d -> assertEquals(2, PdfShapes(d, { null }).read(emptyList()).count { ShapeData.spoiler(it) }) }
    }

    // ==================================================================== Auftrag B: N1 umwandeln

    /**
     * Lösungskästchen (grüne Bereichsmarkierungen mit Lösung als Notiz, Betreff „Corrigé“) → Spoiler mit derselben
     * Lage, Farbe, Deckkraft, Kennung und dem Lösungstext 1 zu 1. Nur mit V34_N1 (Eingabe) und V34_N1_OUT (Ausgabe).
     */
    @Test fun convertN1() {
        val src = System.getenv("V34_N1") ?: return
        val dst = File(System.getenv("V34_N1_OUT") ?: return)
        val expected = LinkedHashMap<String, Pair<Int, String>>()
        var others = 0
        PDDocument.load(File(src)).use { d ->
            val shapes = ArrayList<Shape>()
            for (pi in 0 until d.numberOfPages) {
                val page = d.getPage(pi)
                val keep = ArrayList<PDAnnotation>()
                for ((k, an) in page.annotations.withIndex()) {
                    val c = an.cosObject
                    val text = an.contents
                    if (an.subtype != "Highlight" || text.isNullOrEmpty()) { keep.add(an); others++; continue }
                    val q = (c.getDictionaryObject(COSName.getPDFName("QuadPoints")) as? com.tom_roush.pdfbox.cos.COSArray)?.toFloatArray()
                    val r = an.rectangle
                    val box = if (q != null && q.size >= 8) {
                        val xs = (0 until q.size / 2).map { q[it * 2] }; val ys = (0 until q.size / 2).map { q[it * 2 + 1] }
                        floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
                    } else floatArrayOf(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)
                    val col = an.color?.components?.takeIf { it.size >= 3 }?.let { Color.rgb((it[0] * 255).toInt(), (it[1] * 255).toInt(), (it[2] * 255).toInt()) } ?: 0xFF00CC63.toInt()
                    val ca = (c.getDictionaryObject(COSName.CA) as? com.tom_roush.pdfbox.cos.COSNumber)?.floatValue() ?: 0.8f
                    val id = an.annotationName?.takeIf { it.isNotBlank() } ?: "spoiler-$pi-$k"
                    val created = c.getDate(COSName.CREATION_DATE)?.timeInMillis ?: 0L
                    val modified = c.getDate(COSName.M)?.timeInMillis ?: created
                    shapes.add(Shape(id, ShapeKind.RECT, pi, listOf(box), col, fill = col, opacity = ca, width = 1f, text = text,
                        author = c.getString(COSName.T) ?: "", created = created, modified = modified, data = ShapeData.asSpoiler("")))
                    expected[id] = pi to text
                }
                page.annotations = keep
            }
            assertEquals(expected.size, shapes.size)
            PdfShapes(d, { null }).apply(shapes, emptyList()) { null }
            d.save(dst)
        }
        println("V34 N1: ${expected.size} Lösungskästchen → Spoiler, $others andere Anmerkungen unverändert")
        // Prüfen: alles als Spoiler, Texte 1 zu 1, keine Lösungskästchen mehr
        PDDocument.load(dst).use { d ->
            val back = PdfShapes(d, { null }).read(emptyList()).filter { ShapeData.spoiler(it) }
            assertEquals(expected.size, back.size)
            for (sh in back) assertEquals(expected[sh.id], sh.page to sh.text)
            val left = (0 until d.numberOfPages).sumOf { i -> d.getPage(i).annotations.count { it.subtype == "Highlight" } }
            assertEquals(0, left)
        }
        // im Leser: Seite 18 – ein Tipp zeigt die Lösung
        val copy = File(ctx.cacheDir, "N1.pdf").also { dst.copyTo(it, overwrite = true) }
        val a = open(copy)
        val s = a.session!!
        assertEquals(expected.size, s.shapes.count { ShapeData.spoiler(it) })
        val first = s.shapes.filter { ShapeData.spoiler(it) && it.page == 17 }.maxBy { it.bounds()[3] }
        a.pages.goToPage(17); idle(600)
        val b = first.bounds()
        a.onTapContent(17, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, -1, false); idle(200)
        assertTrue(a.spoiler.isShowing)
        assertEquals(expected[first.id]!!.second, a.spoiler.shownText)
        shotWithPopup(a, "v34_05_n1_seite18.png")
    }
}
