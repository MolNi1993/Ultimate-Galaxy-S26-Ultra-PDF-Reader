package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.AnnotationFilter
import open.pdfreader.ultimate.core.AnnotationSummary
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.Tool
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V11ReaderTest {
    private lateinit var context: Context
    private lateinit var pdf: File

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        pdf = File(context.cacheDir, "V11-Pruefung.pdf")
        PDDocument().use { doc ->
            repeat(4) { i ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    for ((text, height) in listOf("Alpha Original Seite ${i + 1}" to 710f, "Beta verbleibt" to 570f, "Gamma bleibt sichtbar" to 440f)) {
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 14f)
                        cs.newLineAtOffset(68f, height)
                        cs.showText(text)
                        cs.endText()
                    }
                }
            }
            doc.save(pdf)
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true)
            .putBoolean("backups", false).putBoolean("pen_auto", false).commit()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    private fun idle(ms: Long = 24) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(check: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (!check() && System.nanoTime() < end) { idle(); Thread.sleep(9) }
        assertTrue("Zustand nicht erreicht", check())
    }

    private fun open(): ReaderActivity {
        val intent = Intent(context, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(pdf), "application/pdf")
        val activity = Robolectric.buildActivity(ReaderActivity::class.java, intent).setup().get()
        waitUntil { activity.session?.opened == true && activity.reader.childCount > 0 }
        return activity
    }

    private fun descendants(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (index in 0 until v.childCount) yieldAll(descendants(v.getChildAt(index)))
    }

    @Test fun horizontalPageGesturesTurnInRequestedDirectionOnlyOnce() {
        val a = open()
        a.setPageMode(true)
        waitUntil { a.pages.width > 0 && a.pages.queue.rasterizer != null }
        val pages = a.pages
        pages.cfg = pages.cfg.copy(horizontal = true, continuous = false)
        pages.goToPage(1, false)
        assertEquals(1, pages.currentPage)
        fun swipe(from: Float, to: Float) {
            val down = SystemClock.uptimeMillis()
            fun dispatch(x: Float, action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, pages.height / 2f, 0)
                try { pages.dispatchTouchEvent(event) } finally { event.recycle() }
                idle(25)
            }
            dispatch(from, MotionEvent.ACTION_DOWN)
            for (i in 1..12) dispatch(from + (to - from) * i / 12, MotionEvent.ACTION_MOVE)
            dispatch(to, MotionEvent.ACTION_UP)
            idle(330)
        }
        swipe(pages.width * 0.80f, pages.width * 0.18f)
        assertEquals(0, pages.currentPage)
        swipe(pages.width * 0.18f, pages.width * 0.80f)
        assertEquals(1, pages.currentPage)
    }

    @Test fun reflowPenUsesExplicitToolAndEraserWithAutomaticPenDisabled() {
        val a = open()
        val s = a.session!!
        a.selectTool(Tool.HIGHLIGHT)
        assertTrue(a.penHighlights)
        val alpha = s.rd.text.indexOf("Alpha")
        a.commitRange(alpha, alpha + 4, "Stift")
        a.selectTool(Tool.UNDERLINE)
        val beta = s.rd.text.indexOf("Beta")
        a.commitRange(beta, beta + 3, "Stift")
        assertEquals(listOf(MarkType.HIGHLIGHT, MarkType.UNDERLINE), s.marks.map { it.type })
        a.selectTool(Tool.ERASER)
        assertTrue(a.penErases)
        a.eraseAt(beta, true)
        assertEquals(listOf(MarkType.HIGHLIGHT), s.marks.map { it.type })
    }

    @Test fun panelRemembersTabAndQuickBookmarkOverridesIt() {
        val a = open()
        fun title(expected: String) {
            val dialog = a.chrome.panel(-1)!!
            idle(100)
            assertTrue(descendants(dialog.window!!.decorView).filterIsInstance<TextView>().any { it.text.toString() == expected })
            dialog.dismiss()
        }
        title("Gliederung")
        a.chrome.panel(2)!!.dismiss()
        title("Anmerkungen")
        descendants(a.window.decorView).first { it.contentDescription == "Lesezeichen für diese Seite" }.performClick()
        val dialog = a.chrome.panel(-1)!!
        val root = dialog.window!!.decorView
        idle(100)
        assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text.toString() == "Lesezeichen" })
        descendants(root).first { it.contentDescription == "Liste durchsuchen" }.performClick()
        descendants(root).filterIsInstance<EditText>().first().setText("000-kein-Treffer")
        idle()
        assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text.toString() == "Keine Treffer" })
        dialog.dismiss()
    }

    @Test fun exportUsesOriginalPageGroupsAndPreservesTranslationLines() {
        val entries = listOf(
            AnnotationSummary.Entry(0, 10f, 22f, "Highlight", "Texte original\n=\nDeutsche Übersetzung"),
            AnnotationSummary.Entry(3, 12f, 18f, "Underline", "Zweite Stelle"),
        )
        val output = ByteArrayOutputStream()
        assertEquals(1, AnnotationSummary.write(entries, { context.assets.open("fonts/$it") }, output))
        System.getProperty("test.out")?.let { File(it, "v11-summary-sample.pdf").writeBytes(output.toByteArray()) }
        PDDocument.load(output.toByteArray()).use { doc ->
            val text = PDFTextStripper().getText(doc)
            assertEquals(612f, doc.getPage(0).mediaBox.width, 0.1f)
            assertTrue(text.contains("Summary of Annotations"))
            assertTrue(text.contains("Page 1") && text.contains("Page 4"))
            assertTrue(text.contains("#1 Highlight") && text.contains("#1 Underline"))
            assertTrue(text.contains("Texte original\n=\nDeutsche Übersetzung"))
        }
    }

    @Test fun filteredListCanKeepAllDocumentAnnotationsVisible() {
        val color = 0xFF123456.toInt()
        val filter = AnnotationFilter(AnnotationFilter.Mode.LIST, setOf("Textmarker"), setOf(color and 0xFFFFFF))
        assertTrue(filter.inDocument("Haftnotiz", 0))
        assertFalse(filter.inList("Haftnotiz", color))
        assertTrue(filter.inList("Textmarker", color))
        val both = filter.copy(mode = AnnotationFilter.Mode.BOTH)
        assertFalse(both.inDocument("Haftnotiz", color))
        assertTrue(AnnotationFilter.from(both.json()).inDocument("Textmarker", color))
    }

    @Test fun selectedFlattenKeepsOtherAnnotationEditableAndWritesAppearance() {
        val a = open()
        val s = a.session!!
        val alpha = s.rd.text.indexOf("Alpha")
        val beta = s.rd.text.indexOf("Beta")
        val first = s.createFromDrag(alpha, alpha + 4)!!
        val second = s.createFromDrag(beta, beta + 3)!!
        var changed: Int? = null
        a.lifecycleScope.launch { changed = s.flattenSelected(setOf(first.id)) }
        waitUntil { changed != null }
        assertEquals(1, changed)
        PDDocument.load(pdf).use { doc ->
            val annotations = doc.pages.flatMap { it.annotations }
            assertEquals(listOf(second.id), annotations.map { it.annotationName })
            assertTrue(doc.getPage(0).resources.xObjectNames.any())
        }
    }

    @Test fun importedSignatureRemainsASignatureAfterReopeningThePdf() {
        val a = open()
        val session = a.session!!
        val bitmap = android.graphics.Bitmap.createBitmap(180, 60, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFFFFFFFF.toInt())
        android.graphics.Canvas(bitmap).drawLine(10f, 48f, 165f, 10f,
            android.graphics.Paint().apply { color = 0xFF102A70.toInt(); strokeWidth = 5f })
        val png = File(context.cacheDir, "Unterschrift.png")
        png.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val image = open.pdfreader.ultimate.io.Library.importImage(context, Uri.fromFile(png))!!
        val spec = open.pdfreader.ultimate.io.SignatureSpec("sample", emptyList(), 180f, 60f, image = image)
        a.v4.placeSignature(spec, 0, floatArrayOf(120f, 320f, 290f, 390f), floatArrayOf(120f, 320f))
        var saved = false
        a.lifecycleScope.launch {
            val wrote = session.save(force = true)
            session.reopen("Vorschau")
            saved = wrote
        }
        waitUntil { saved && session.opened }
        val shape = session.shapes.single()
        assertEquals(ShapeKind.SIGNATURE, shape.kind)
        PDDocument.load(pdf).use { doc ->
            val item = doc.getPage(0).annotations.single()
            assertEquals("Stamp", item.subtype)
            val embedded = item.normalAppearanceStream.resources
            assertTrue(embedded.xObjectNames.any { embedded.getXObject(it) is com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject })
        }
    }

    @Test fun automaticCropChangesTheCropBoxAndKeepsOriginalMediaBox() {
        val a = open()
        a.v4.org.cropAllDialog()
        val menu = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        menu.listView.performItemClick(null, 0, menu.listView.adapter.getItemId(0))
        waitUntil { a.session?.pageBoxes?.firstOrNull()?.dispW?.let { it < 420f } == true }
        PDDocument.load(pdf).use { doc ->
            assertEquals(612f, doc.getPage(0).mediaBox.width, 0.1f)
            assertTrue(doc.getPage(0).cropBox.width < 420f)
            assertTrue(PDFTextStripper().getText(doc).contains("Gamma bleibt sichtbar"))
        }
    }

    @Test fun redactingSelectedAreaKeepsOtherRedactionDraft() {
        val a = open()
        val s = a.session!!
        val first = Shape("V11-a", ShapeKind.REDACT, 0, listOf(floatArrayOf(64f, 700f, 270f, 731f)), 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), width = 0f)
        val second = first.copy(id = "V11-b", pts = listOf(floatArrayOf(65f, 556f, 200f, 585f)))
        s.addShape(first)
        s.addShape(second)
        var done: Boolean? = null
        a.lifecycleScope.launch { done = s.applyRedactions(setOf(first.id)) != null }
        waitUntil { done != null }
        assertTrue(done == true)
        PDDocument.load(pdf).use { doc ->
            val text = PDFTextStripper().apply { endPage = 1 }.getText(doc)
            assertFalse(text.contains("Alpha"))
            assertTrue(text.contains("Beta verbleibt"))
            assertEquals(listOf(second.id), doc.getPage(0).annotations.filter { it.subtype == "Redact" }.map { it.annotationName })
        }
    }
}
