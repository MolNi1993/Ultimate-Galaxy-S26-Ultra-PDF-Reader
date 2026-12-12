package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.ui.MarkTextView
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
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
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V7PenScrollTest {
    private lateinit var ctx: Context
    private lateinit var fixture: File

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        fixture = File(ctx.cacheDir, "pen-scroll.pdf")
        PDDocument().use { doc ->
            repeat(7) { pageIndex ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { stream ->
                    repeat(12) { line ->
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 14f)
                        stream.newLineAtOffset(56f, 728f - line * 53f)
                        stream.showText("Seite ${pageIndex + 1} Zeile ${line + 1}: Markierung und Scrollen mit dem Stift.")
                        stream.endText()
                    }
                }
            }
            doc.save(fixture)
        }
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true)
            .putBoolean("backups", false).putBoolean("magnifier", false)
            .putBoolean("auto_save", false).putBoolean("palm_rejection", false).commit()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    private fun open(pageMode: Boolean = false): ReaderActivity {
        val intent = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.fromFile(fixture), "application/pdf")
        val activity = Robolectric.buildActivity(ReaderActivity::class.java, intent).setup().get()
        waitUntil { activity.session?.opened == true && activity.reader.childCount > 0 }
        if (pageMode) {
            activity.setPageMode(true)
            waitUntil { activity.pages.queue.rasterizer != null && activity.pages.width > 0 }
        }
        return activity
    }

    private fun waitUntil(ready: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!ready() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
            Thread.sleep(8)
        }
        assertTrue("Reader became ready", ready())
        shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS)
    }

    private fun drag(view: View, x: Float, y: Float, dx: Float, dy: Float,
                     tool: Int = MotionEvent.TOOL_TYPE_STYLUS, button: Int = 0) {
        val down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        fun event(action: Int, fraction: Float) {
            val coords = arrayOf(MotionEvent.PointerCoords().apply {
                this.x = x + dx * fraction
                this.y = y + dy * fraction
                pressure = 0.7f
            })
            val source = if (tool == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords,
                0, button, 1f, 1f, 0, 0, source, 0).also { ev ->
                view.dispatchTouchEvent(ev)
                ev.recycle()
            }
        }
        event(MotionEvent.ACTION_DOWN, 0f)
        for (step in 1..8) {
            shadowOf(Looper.getMainLooper()).idleFor(72, TimeUnit.MILLISECONDS)
            event(MotionEvent.ACTION_MOVE, step / 8f)
        }
        shadowOf(Looper.getMainLooper()).idleFor(80, TimeUnit.MILLISECONDS)
        event(MotionEvent.ACTION_UP, 1f)
        shadowOf(Looper.getMainLooper()).idleFor(32, TimeUnit.MILLISECONDS)
    }

    private fun penMarkReflow(act: ReaderActivity): Float {
        val reader = act.reader
        val text = (0 until reader.childCount).map { reader.getChildAt(it) }
            .filterIsInstance<MarkTextView>().first { it.top > reader.height * 0.23f && it.bottom < reader.height * 0.65f }
        val layout = text.layout
        val x = text.left + text.totalPaddingLeft + layout.getPrimaryHorizontal(1)
        val end = text.left + text.totalPaddingLeft + layout.getPrimaryHorizontal(14)
        val y = text.top + text.totalPaddingTop + layout.getLineBaseline(0) - text.textSize * 0.25f
        drag(reader, x, y, end - x, 0f)
        assertNotNull(act.selection.selectedId)
        return y
    }

    private fun penMarkPage(act: ReaderActivity): Float {
        val pages = act.pages
        val rd = act.session!!.rd
        val offset = rd.text.indexOf("Zeile 6")
        assertTrue(offset >= 0)
        val (page, quads) = Geometry.quads(rd, offset, offset + 18).entries.first()
        val points = quads.first().copyOf()
        pages.userToScreen(page)!!.mapPoints(points)
        val y = (points[1] + points[5]) * 0.5f
        assertTrue(y in 0f..pages.height.toFloat())
        drag(pages, points[0] + 2, y, points[2] - points[0] - 4, 0f)
        assertNotNull(pages.selMarkId)
        return y
    }

    @Test fun reflowPenScrollsBothWaysAndOnlyClearsAfterExiting() {
        val act = open()
        val reader = act.reader
        val y = penMarkReflow(act)
        val mark = requireNotNull(act.selection.mark())
        val before = reader.computeVerticalScrollOffset()
        val off = reader.width * 0.84f
        val distance = reader.height * 0.10f
        drag(reader, off, reader.height * 0.68f, 0f, -distance)
        assertTrue(reader.computeVerticalScrollOffset() > before)
        assertEquals(mark, act.selection.mark())
        val up = reader.computeVerticalScrollOffset()
        drag(reader, off, reader.height * 0.60f, 0f, distance)
        assertTrue(reader.computeVerticalScrollOffset() < up)
        assertEquals(mark, act.selection.mark())
        drag(reader, off, reader.height * 0.9f, 0f, -((y + reader.height * 0.16f).coerceAtMost(reader.height * 0.82f)))
        assertNull(act.selection.selectedId)
        assertEquals(listOf(mark), act.session!!.marks)
        val afterExit = reader.computeVerticalScrollOffset()
        drag(reader, off, reader.height * 0.28f, 0f, distance, MotionEvent.TOOL_TYPE_FINGER)
        assertTrue(reader.computeVerticalScrollOffset() < afterExit)
        assertNull(act.selection.selectedId)
    }

    @Test fun pagePenScrollKeepsToolbarAndMarkUntilLastLineLeaves() {
        val act = open(pageMode = true)
        val pages = act.pages
        val y = penMarkPage(act)
        val mark = act.session!!.marks.single()
        val before = pages.screenRect(0)!!.top
        val x = pages.width * 0.85f
        val step = pages.height * 0.13f
        assertTrue(act.barPage.isShowing)
        drag(pages, x, pages.height * 0.78f, 0f, -step)
        assertEquals(before - step, pages.screenRect(0)!!.top, 2f)
        assertEquals(mark.id, pages.selMarkId)
        assertTrue(act.barPage.isShowing)
        drag(pages, x, pages.height * 0.68f, 0f, step)
        assertEquals(before, pages.screenRect(0)!!.top, 2f)
        assertEquals(mark.id, pages.selMarkId)
        drag(pages, x, pages.height * 0.91f, 0f, -((y + step).coerceAtMost(pages.height * 0.85f)))
        assertNull(pages.selMarkId)
        assertFalse(act.barPage.isShowing)
        assertEquals(listOf(mark), act.session!!.marks)
        pages.goToPage(0)
        assertNull(pages.selMarkId)
    }

    @Test fun multilineMarkSurvivesWithOnlyMiddleVisible() {
        val act = open(pageMode = true)
        val pages = act.pages
        val session = act.session!!
        val start = session.rd.text.indexOf("Zeile 2")
        val end = session.rd.text.indexOf("Seite 4")
        val mark = requireNotNull(session.createFromDrag(start, end - 1))
        act.selectPageMark(mark)
        pages.goToPage(1)
        assertEquals(1, pages.currentPage)
        assertEquals(mark.id, pages.selMarkId)
        assertTrue(act.barPage.isShowing)
        assertNotNull(pages.visibleMarkRect())
        pages.goToPage(5)
        assertNull(pages.selMarkId)
        assertFalse(act.barPage.isShowing)
    }

    @Test fun textHandleStillResizesAndFingerScrollRetainsMark() {
        val act = open()
        val reader = act.reader
        penMarkReflow(act)
        val mark = requireNotNull(act.selection.mark())
        val handle = act.selection.handles().first { it.which == 1 }
        drag(reader, handle.cx, handle.cy, reader.width * 0.12f, 0f)
        val resized = requireNotNull(act.selection.mark())
        assertEquals(mark.id, resized.id)
        assertNotEquals(Span(mark.start, mark.end), Span(resized.start, resized.end))
        val before = reader.computeVerticalScrollOffset()
        drag(reader, reader.width * 0.89f, reader.height * 0.7f, 0f, -reader.height * 0.12f, MotionEvent.TOOL_TYPE_FINGER)
        assertTrue(reader.computeVerticalScrollOffset() > before)
        assertEquals(resized, act.selection.mark())
    }

    @Test fun pagePenButtonStillErasesOrScrollsAsConfigured() {
        val act = open(pageMode = true)
        val pages = act.pages
        penMarkPage(act)
        val mark = act.session!!.marks.single()
        act.prefs.sp.edit().putString("pen_button", "scroll").commit()
        val before = pages.screenRect(0)!!.top
        drag(pages, pages.width * 0.88f, pages.height * 0.77f, 0f, -pages.height * 0.12f,
            button = MotionEvent.BUTTON_STYLUS_PRIMARY)
        assertTrue(pages.screenRect(0)!!.top < before)
        assertEquals(listOf(mark), act.session!!.marks)
        pages.goToPage(0)
        val rd = act.session!!.rd
        val at = mark.start + 2
        val (ux, uy) = Geometry.center(rd, at)
        val target = floatArrayOf(ux, uy)
        pages.userToScreen(rd.charPage[at])!!.mapPoints(target)
        assertEquals(mark.id, act.session!!.markAt(pages.charOffsetAt(rd.charPage[at], ux, uy, strict = true))?.id)
        act.prefs.sp.edit().putString("pen_button", "erase").commit()
        drag(pages, target[0], target[1], 0f, 0f, button = MotionEvent.BUTTON_STYLUS_PRIMARY)
        assertTrue(ShadowLog.getLogsForTag(open.pdfreader.ultimate.io.DebugLog.LOG_TAG).takeLast(10).joinToString("\n") { it.msg }, act.session!!.marks.isEmpty())
    }
}
