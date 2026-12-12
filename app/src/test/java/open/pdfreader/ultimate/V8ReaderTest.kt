package open.pdfreader.ultimate

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.snackbar.Snackbar
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V8ReaderTest {
    private lateinit var ctx: Context
    private lateinit var first: File

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        first = File(ctx.cacheDir, "V8-Leseprobe.pdf")
        PDDocument().use { doc ->
            repeat(5) { pageIndex ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { stream ->
                    repeat(12) { line ->
                        stream.beginText()
                        stream.setFont(PDType1Font.HELVETICA, 14f)
                        stream.newLineAtOffset(56f, 730f - line * 52f)
                        stream.showText("Seite ${pageIndex + 1}, Zeile ${line + 1}. Lesen und markieren im PDF-Viewer.")
                        stream.endText()
                    }
                }
            }
            doc.save(first)
        }
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true)
            .putBoolean("backups", false).putBoolean("magnifier", false)
            .putBoolean("palm_rejection", false).commit()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    private fun open(): ActivityController<ReaderActivity> {
        val intent = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.fromFile(first), "application/pdf")
        val ctl = Robolectric.buildActivity(ReaderActivity::class.java, intent).setup()
        waitUntil { ctl.get().session?.opened == true && ctl.get().reader.childCount > 0 }
        return ctl
    }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun waitUntil(ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        while (!ready() && System.nanoTime() < deadline) {
            idle()
            Thread.sleep(8)
        }
        assertTrue("Der erwartete Zustand wurde nicht erreicht.", ready())
    }

    private fun point(view: View, x: Float, y: Float, tool: Int, action: Int, down: Long) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f })
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords,
            0, 0, 1f, 1f, 0, 0, source, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun tap(view: View, tool: Int = MotionEvent.TOOL_TYPE_FINGER, x: Float = view.width * 0.85f, y: Float = view.height * 0.8f) {
        val start = SystemClock.uptimeMillis()
        point(view, x, y, tool, MotionEvent.ACTION_DOWN, start)
        point(view, x, y, tool, MotionEvent.ACTION_UP, start)
        idle(410)
    }

    private fun assertChrome(act: ReaderActivity, visible: Boolean) {
        for (id in intArrayOf(R.id.chrome, R.id.bottomBar, R.id.quickBtn, R.id.pageChip)) {
            // V23: Scroll-Griff (quickBtn) im Lesemodus nur noch auf Wunsch
            val shown = visible && (id != R.id.quickBtn || act.pageMode || act.prefs.readScrollThumb)
            assertEquals(act.resources.getResourceEntryName(id), if (shown) View.VISIBLE else View.GONE,
                act.findViewById<View>(id).visibility)
        }
    }

    private fun usePages(act: ReaderActivity) {
        act.setPageMode(true)
        waitUntil { act.pages.queue.rasterizer != null && act.pages.width > 0 }
        idle(200)
    }

    @Test fun reflowTapsToggleWithFingerAndInactiveStylus() {
        val act = open().get()
        val reader = act.reader
        assertChrome(act, true)
        tap(reader)
        assertChrome(act, false)
        tap(reader, x = 3f, y = reader.height * 0.2f)
        assertChrome(act, true)
        act.prefs.sp.edit().putBoolean("pen_auto", false).putString("mark_mode", "stroke").commit()
        tap(reader, MotionEvent.TOOL_TYPE_STYLUS)
        assertChrome(act, false)
        tap(reader, MotionEvent.TOOL_TYPE_STYLUS, x = 3f, y = reader.height * 0.5f)
        assertChrome(act, true)
        assertTrue(act.session!!.marks.isEmpty())
    }

    @Test fun pageTapsKeepReadingPositionAndActivePenStillMarks() {
        val act = open().get()
        usePages(act)
        val pages = act.pages
        pages.zoomBy(1.25f)
        pages.scrollToUser(2, 170f, 510f)
        val before = pages.screenRect(2)!!.top
        val sizeBefore = pages.screenRect(2)!!.width()
        tap(pages)
        assertChrome(act, false)
        // V15: Vollbild ändert die Darstellungsgröße nicht (wie Xodo; intern kann der Zoomfaktor wegen des Randes abweichen)
        assertEquals(sizeBefore, pages.screenRect(2)!!.width(), 1f)
        tap(pages, x = 3f)
        assertChrome(act, true)
        assertEquals(before, pages.screenRect(2)!!.top, 3f)
        act.prefs.sp.edit().putBoolean("pen_auto", false).commit()
        tap(pages, MotionEvent.TOOL_TYPE_STYLUS)
        assertChrome(act, false)
        tap(pages, MotionEvent.TOOL_TYPE_STYLUS)
        assertChrome(act, true)
        act.prefs.sp.edit().putBoolean("pen_auto", true).commit()
        pages.goToPage(0)
        val rd = act.session!!.rd
        val off = rd.text.indexOf("Zeile 3")
        assertTrue(off >= 0)
        val (ux, uy) = Geometry.center(rd, off + 2)
        val screen = floatArrayOf(ux, uy)
        requireNotNull(pages.userToScreen(rd.charPage[off])).mapPoints(screen)
        tap(pages, MotionEvent.TOOL_TYPE_STYLUS, x = screen[0], y = screen[1])
        assertChrome(act, true)
        assertEquals(1, act.session!!.marks.size)
    }

    private fun mark(session: DocSession, text: String): Mark {
        val offset = session.rd.text.indexOf(text)
        check(offset >= 0)
        return requireNotNull(session.createFromDrag(offset, offset + text.length))
    }

    private fun countPdfHighlights(file: File): Int = PDDocument.load(file).use { doc ->
        doc.pages.sumOf { page -> page.annotations.count { it.subtype == "Highlight" } }
    }

    @Test fun closingAnInactiveTabWritesPdfBeforeItDisappears() {
        val act = open().get()
        val original = act.session!!
        val second = first.copyTo(File(ctx.cacheDir, "V8-Zweiter-Tab.pdf"))
        act.lifecycleScope.launch { act.openDoc(DocSource.from(ctx, Uri.fromFile(second))) }
        waitUntil { act.docs.size == 2 && act.session !== original }
        mark(original, "markieren")
        original.requestSave(60_000)
        assertEquals(0, countPdfHighlights(first))
        var closed = false
        act.closeDoc(original) {
            assertEquals(1, countPdfHighlights(first))
            closed = true
        }
        assertTrue(original in act.docs)
        waitUntil { closed }
        assertEquals(1, act.docs.size)
        assertEquals(0, countPdfHighlights(second))
    }

    @Test fun pausingFlushesBothOpenTabsWithoutWaitingForDebounce() {
        val ctl = open()
        val act = ctl.get()
        val original = act.session!!
        val other = first.copyTo(File(ctx.cacheDir, "V8-Hintergrund.pdf"))
        act.lifecycleScope.launch { act.openDoc(DocSource.from(ctx, Uri.fromFile(other))) }
        waitUntil { act.docs.size == 2 && act.session !== original }
        val active = act.session!!
        mark(original, "Viewer")
        mark(active, "markieren")
        original.requestSave(60_000)
        active.requestSave(60_000)
        assertEquals(0, countPdfHighlights(first))
        assertEquals(0, countPdfHighlights(other))
        ctl.pause().stop()
        waitUntil { !original.hasPending && !active.hasPending }
        assertEquals(1, countPdfHighlights(first))
        assertEquals(1, countPdfHighlights(other))
        assertEquals(2, act.docs.size)
    }

    @Test fun failedCloseKeepsTabAndRetryPersistsPendingMark() {
        val act = open().get()
        val session = act.session!!
        mark(session, "markieren")
        session.requestSave(60_000)
        val path = requireNotNull(session.source.path)
        session.source.path = null
        act.closeDoc(session)
        waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true }
        assertEquals(DocSession.SaveState.NO_ACCESS, session.state)
        assertTrue(session in act.docs && session.hasPending)
        assertEquals(0, countPdfHighlights(first))
        ShadowDialog.getLatestDialog()?.dismiss()
        session.source.path = path
        var closed = false
        act.closeDoc(session) { closed = true }
        waitUntil { closed }
        assertEquals(1, countPdfHighlights(first))
    }

    @Test fun turningOffPdfAutosaveKeepsChangesInAppOnPauseAndClose() {
        val ctl = open()
        val act = ctl.get()
        val session = act.session!!
        act.prefs.sp.edit().putBoolean("write_pdf", false).commit()
        mark(session, "markieren")
        ctl.pause().stop()
        idle(500)
        assertEquals(0, countPdfHighlights(first))
        assertTrue(session.hasPending)
        ctl.restart().start().resume()
        var closed = false
        act.closeDoc(session) { closed = true }
        waitUntil { closed }
        assertEquals(0, countPdfHighlights(first))
        val reopened = DocSession(ctx, DocSource.from(ctx, Uri.fromFile(first)))
        var done = false
        DocSession.scope.launch { reopened.open {}; done = true }
        waitUntil { done }
        assertEquals(1, reopened.marks.size)
        reopened.close()
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun screenshot(act: ReaderActivity) {
        val folder = File(System.getProperty("test.out") ?: return)
        val root = act.window.decorView
        val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        try {
            root.draw(canvas)
            val popup = act.barPage.content
            val pos = IntArray(2)
            popup.getLocationOnScreen(pos)
            val origin = IntArray(2)
            root.getLocationOnScreen(origin)
            canvas.translate((pos[0] - origin[0]).toFloat(), (pos[1] - origin[1]).toFloat())
            popup.draw(canvas)
            File(folder, "v8-auswahl-symbole.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { image.recycle() }
    }

    @Test fun pageActionsAreNamedIconsAndDeletionNoticeIsOptIn() {
        val act = open().get()
        val root = act.window.decorView
        usePages(act)
        val session = act.session!!
        val marked = mark(session, "markieren")
        act.selectPageMark(marked)
        idle(100)
        assertTrue(act.barPage.isShowing)
        val buttons = descendants(act.barPage.content).filterIsInstance<ImageView>().toList()
        // V16: Schnellmenü wie Xodo (2 Reihen, weitere Befehle unter „Weitere“)
        val expected = listOf("Kopieren", "Vorlesen", "Suchen", "Übersetzen", "Weitere", "Stil", "Notiz", "Typ: Textmarker", "Löschen")
        assertEquals(expected, buttons.map { it.contentDescription.toString() })
        assertTrue(buttons.all { it.drawable != null && it.tooltipText == it.contentDescription })
        screenshot(act)
        buttons.first { it.contentDescription == "Kopieren" }.performClick()
        val clipboard = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertTrue(clipboard.primaryClip!!.getItemAt(0).text.contains("markieren"))
        buttons.first { it.contentDescription == "Löschen" }.performClick()
        idle(250)
        assertTrue(session.marks.isEmpty())
        assertTrue(session.canUndo)
        assertFalse(descendants(root).filterIsInstance<TextView>().any { it.text == "Markierung gelöscht" })
        act.prefs.sp.edit().putBoolean("reader_notices", true).commit()
        session.undo()
        act.selectPageMark(session.marks.single())
        descendants(act.barPage.content).first { it.contentDescription == "Löschen" }.performClick()
        idle(600)
        assertTrue(descendants(root).any { it is Snackbar.SnackbarLayout })
        assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text == "Markierung gelöscht" })
    }
}
