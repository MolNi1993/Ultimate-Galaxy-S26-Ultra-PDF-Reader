package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.ui.MarkTextView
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V12ReaderTest {
    private lateinit var context: Context
    private lateinit var pdf: File
    private val answer = "Die Akte von Frau Jacobs wird nach zwei Wochen vernichtet."
    private val before = "Vorgabe bleibt erhalten"
    private val after = "Andere Antwort bleibt sichtbar"

    @Before fun prepare() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        pdf = File(context.cacheDir, "V12-Pruefung.pdf")
        PDDocument().use { doc ->
            repeat(8) { i ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { stream ->
                    val lines = listOf("Aufgabe ${i + 1}", before, answer, after)
                    for ((index, line) in lines.withIndex()) {
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 15f)
                        stream.newLineAtOffset(65f, 710f - index * 76f)
                        stream.showText(line)
                        stream.endText()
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

    private fun idle(ms: Long = 25) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (!condition() && System.nanoTime() < end) {
            idle()
            Thread.sleep(8)
        }
        assertTrue("Zustand nicht erreicht", condition())
    }

    private fun open(file: File = pdf): ReaderActivity {
        val intent = Intent(context, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.fromFile(file), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, intent).setup().get()
        waitUntil { a.session?.opened == true && a.reader.childCount > 0 }
        return a
    }

    private fun showPages(a: ReaderActivity) {
        a.setPageMode(true)
        waitUntil { a.pages.width > 0 && a.pages.queue.rasterizer != null }
        idle(80)
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun button(parent: View, name: String): View =
        views(parent).first { (it.contentDescription?.toString() == name || (it as? TextView)?.text?.toString() == name) && it.isShown }

    private fun gesture(view: View, from: Pair<Float, Float>, to: Pair<Float, Float>) {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, x: Float, y: Float) {
            val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try { view.dispatchTouchEvent(ev) } finally { ev.recycle() }
        }
        event(MotionEvent.ACTION_DOWN, from.first, from.second)
        for (step in 1..5) {
            idle(16)
            event(MotionEvent.ACTION_MOVE, from.first + (to.first - from.first) * step / 5,
                from.second + (to.second - from.second) * step / 5)
        }
        idle(4)
        event(MotionEvent.ACTION_UP, to.first, to.second)
    }

    @Test fun flingCoastsOnFittedVerticalAxisAndSlowsDown() {
        val a = open()
        showPages(a)
        val v = a.pages
        v.cfg = v.cfg.copy(horizontal = false, continuous = true, fit = 0)
        v.goToPage(0)
        gesture(v, v.width * 0.55f to v.height * 0.72f, v.width * 0.48f to v.height * 0.43f)
        val released = v.state()
        idle(100); v.computeScroll()
        val early = v.state()
        idle(100); v.computeScroll()
        val later = v.state()
        idle(1800); v.computeScroll()
        val settled = v.state()
        idle(250); v.computeScroll()
        assertEquals(released[2], later[2])
        assertTrue("Nachlauf nach Loslassen", early[3] > released[3] + 30)
        assertTrue("Geschwindigkeit fällt ab", later[3] > early[3] && later[3] - early[3] < early[3] - released[3])
        assertEquals(settled[3], v.state()[3])
    }

    @Test fun toolPressTogglesHandAndLowerPresets() {
        val a = open()
        a.prefs.sp.edit().putBoolean("pen_auto", true).commit()
        a.showToolbar("Favoriten")
        idle()
        val root = a.window.decorView
        val navigation = root.findViewById<View>(R.id.readerNavigation)
        val options = root.findViewById<View>(R.id.toolOptions)
        button(root, "Textmarker").performClick()
        assertEquals(Tool.HIGHLIGHT, a.activeTool)
        assertEquals(View.VISIBLE, options.visibility)
        assertEquals(View.GONE, navigation.visibility)
        // V16: vier Voreinstellungen wie Xodo (Gelb, Türkis, Grün, Rot)
        button(options, "Textmarker: Voreinstellung 3").performClick()
        assertEquals(0xFF00CC63.toInt(), a.styles.get(Tool.HIGHLIGHT).color)
        assertEquals(Tool.HIGHLIGHT, a.activeTool)
        button(root, "Textmarker").performClick()
        assertNull(a.activeTool)
        assertFalse(a.penHighlights)
        assertNull(a.toolFor(true, false))
        assertEquals(View.GONE, options.visibility)
        assertEquals(View.VISIBLE, navigation.visibility)

        // V49: drei schnelle Tipps lösen ein Werkzeug heraus – hier vergeht Zeit dazwischen
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        button(root, "Textmarker").performClick()
        button(options, "Werkzeug abwählen").performClick()
        assertNull(a.activeTool)
        assertEquals(View.VISIBLE, navigation.visibility)
    }

    @Test fun nativeHighlightKeepsRightmostWordUnderJustification() {
        val a = open()
        val sample = "Die Akte von Frau Jacobs wird nach zwei Wochen angemahnt"
        val view = MarkTextView(a)
        view.justificationMode = Layout.JUSTIFICATION_MODE_INTER_WORD
        view.setTextColor(Color.BLACK)
        view.setBackgroundColor(Color.WHITE)
        view.setTextSize(28f)
        view.setText(sample, android.widget.TextView.BufferType.SPANNABLE)
        val width = (view.paint.measureText("Die Akte von Frau") * 1.19f).roundToInt()
        view.layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, width, view.measuredHeight)
        val line = view.layout.getLineForOffset(sample.indexOf("Frau"))
        assertEquals("Die Akte von Frau", sample.substring(view.layout.getLineStart(line), view.layout.getLineVisibleEnd(line)).trim())
        val index = sample.indexOf("Frau")
        view.decos = listOf(MarkTextView.Deco(index, index + 4, MarkType.HIGHLIGHT, Color.YELLOW, 1f, "mark"))
        view.updateHighlightSpans()
        val bounds = RectF()
        view.rangeBounds(index, index + 4, bounds)
        assertTrue("Rechte Wortgrenze: ${bounds.right} bei Breite $width", bounds.right > width * 0.97f)
        val image = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        val y = (bounds.top + 3).roundToInt()
        assertEquals(Color.YELLOW, image.getPixel((bounds.right - 3).toInt(), y))
        assertEquals(Color.WHITE, image.getPixel((bounds.left - 4).toInt(), y))
        assertEquals(index + 4, view.offsetForTouch(bounds.right - 1, bounds.centerY()))
    }

    @Test fun keepsSameTextOnViewChangeAndDoesNotDrawHighlightsOverPlaceholder() {
        val samplePath = System.getenv("PDF_READER_V12_SAMPLE")?.let(::File)?.takeIf { it.isFile }
        val file = samplePath?.let { input -> File(context.cacheDir, "V12-Beispiel.pdf").also { input.copyTo(it, overwrite = true) } } ?: pdf
        val a = open(file)
        showPages(a)
        val s = a.session!!
        val normalized = Regex("Die\\s+Akte\\s+von\\s+Frau\\s+Jacobs\\s+wird\\s+nach\\s+zwei\\s+Wochen\\s+vernichtet\\.")
        val text = normalized.find(s.rd.text)!!
        val page = s.rd.pageAt(text.range.first)
        if (samplePath != null) assertEquals(42, page)
        a.pages.goToPage(page)
        val mark = s.createFromDrag(text.range.first, text.range.last + 1)!!
        assertEquals(answer, MarkText.of(s.rd, mark).replace(Regex("\\s+"), " "))
        a.selectPageMark(mark)
        val v = a.pages
        v.setRasterizer(null)
        val quad = Geometry.quads(s.rd, mark.start, mark.end).getValue(page).first().copyOf()
        v.userToScreen(page)!!.mapPoints(quad)
        val x = ((quad[0] + quad[6]) / 2).toInt()
        val y = ((quad[1] + quad[7]) / 2).toInt()
        assertTrue(x in 0 until v.width && y in 0 until v.height)
        val placeholder = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(placeholder))
        assertEquals("Leere Seite enthält keine Markierungsfläche", Color.WHITE, placeholder.getPixel(x, y))
        a.setPageMode(false)
        val pi = s.rd.paraIndexAt(mark.start)
        // V13: erst prüfen, wenn die Liste ihre ausstehenden Aktualisierungen (nächster Frame) übernommen hat
        waitUntil { a.lm.findViewByPosition(pi) != null && !a.reader.hasPendingAdapterUpdates() && !a.reader.isLayoutRequested }
        val row = a.lm.findViewByPosition(pi) as MarkTextView
        val deco = row.decos.first { it.id == mark.id }
        assertTrue(row.text.subSequence(deco.start, deco.end).contains("Frau Jacobs"))
        assertEquals(mark.start, row.paraStart + deco.start)
    }

    @Test fun redactionGestureTargetsTextAndRemovesItOnlyAfterConfirmation() {
        val a = open()
        showPages(a)
        val s = a.session!!
        val off = s.rd.text.indexOf(answer)
        val v = a.pages
        val page = s.rd.pageAt(off)
        val matrix = v.userToScreen(page) ?: Matrix()
        val start = Geometry.center(s.rd, off + 1)
        val end = Geometry.center(s.rd, off + answer.length - 1)
        val xy = floatArrayOf(start.first, start.second, end.first, end.second)
        matrix.mapPoints(xy)
        a.selectTool(Tool.REDACT)
        gesture(v, xy[0] to (xy[1] + 42f), xy[2] to (xy[3] + 42f))
        assertTrue(s.shapes.none { it.kind == ShapeKind.REDACT })
        gesture(v, xy[0] to xy[1], xy[2] to xy[3])
        waitUntil { a.barPage.isShowing }
        val selected = s.shapes.single { it.kind == ShapeKind.REDACT }
        assertEquals(page, selected.page)
        assertTrue(s.rd.text.contains(answer))
        button(a.barPage.content, "Redigieren").performClick()
        val confirmation = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        confirmation.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        waitUntil { s.shapes.none { it.kind == ShapeKind.REDACT } }
        val pageText = PDDocument.load(pdf).use { doc ->
            PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc)
        }
        assertEquals(listOf("Aufgabe 1", before, after), pageText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList())
    }
}
