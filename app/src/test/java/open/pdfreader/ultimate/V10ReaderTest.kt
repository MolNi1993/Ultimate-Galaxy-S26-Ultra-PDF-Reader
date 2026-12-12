package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PageMode
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import open.pdfreader.ultimate.core.PageOps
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V10ReaderTest {
    private lateinit var context: Context
    private lateinit var pdf: File

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(context)
        pdf = File(context.cacheDir, "V10-Test.pdf")
        PDDocument().use { doc ->
            repeat(5) { index ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 14f)
                    stream.newLineAtOffset(56f, 730f)
                    stream.showText("Seite ${index + 1}. Text zum Testen von Vollbild und Gliederung.")
                    stream.endText()
                }
            }
            PageOps.writeOutline(doc, listOf(
                PageOps.ONode("Überblick", 0),
                PageOps.ONode("Aufgabe 1", 1, children = mutableListOf(
                    PageOps.ONode("Lösung 1", 2, children = mutableListOf(PageOps.ONode("Hinweis 1", 2))),
                )),
                PageOps.ONode("Aufgabe 2", 3, children = mutableListOf(PageOps.ONode("Lösung 2", 4))),
            ))
            doc.documentCatalog.pageMode = PageMode.USE_THUMBS
            doc.documentCatalog.documentOutline.firstChild.nextSibling.apply {
                isBold = true
                val dest = destination as PDPageXYZDestination
                dest.top = 630
                dest.zoom = 1.25f
            }
            doc.save(pdf)
        }
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    private fun open(): ReaderActivity {
        val intent = Intent(context, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.fromFile(pdf), "application/pdf")
        val reader = Robolectric.buildActivity(ReaderActivity::class.java, intent).setup().get()
        waitUntil { reader.session?.opened == true && reader.reader.childCount > 0 }
        return reader
    }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun waitUntil(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!predicate() && System.nanoTime() < deadline) {
            idle()
            Thread.sleep(8)
        }
        assertTrue(predicate())
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
    }

    private fun clickText(root: View, label: String) = descendants(root).filterIsInstance<TextView>().first {
        it.text.toString() == label && it.isClickable
    }.performClick().also { idle(160) }

    private fun clickDescription(root: View, label: String) = byDescription(root, label).performClick().also { idle(160) }

    private fun byDescription(root: View, label: String) = descendants(root).first {
        it.contentDescription?.toString() == label && it.visibility == View.VISIBLE
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-xxxhdpi")
    fun fullscreenUsesLandscapeWidthIncludingSystemInsetsAndMargins() {
        val act = open()
        val root = act.findViewById<View>(R.id.root)
        val insets = WindowInsets.Builder()
            .setDisplayCutout(android.view.DisplayCutout(Rect(64, 0, 0, 0), listOf(Rect(0, 100, 64, 210))))
            .setInsetsIgnoringVisibility(WindowInsets.Type.navigationBars(), android.graphics.Insets.of(0, 0, 72, 0))
            .setInsetsIgnoringVisibility(WindowInsets.Type.statusBars(), android.graphics.Insets.of(0, 52, 0, 0))
            .build()
        fun apply() {
            root.dispatchApplyWindowInsets(insets)
            val w = act.window.decorView.width
            val h = act.window.decorView.height
            root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, w, h)
        }
        apply()
        assertEquals(64, root.paddingLeft)
        assertEquals(72, root.paddingRight)
        assertEquals(52, root.paddingTop)
        act.setFullscreen(true)
        idle()
        apply()
        assertEquals(root.width, act.reader.width)
        assertEquals(root.height, act.reader.height)
        assertEquals(0, root.paddingLeft + root.paddingRight + root.paddingTop + root.paddingBottom)
        act.setPageMode(true)
        waitUntil { act.pages.queue.rasterizer != null && act.pages.width > 0 }
        apply()
        assertEquals(root.width, act.pages.width)
        assertEquals(0f, act.pages.screenRect(0)!!.left, 1f)
        assertEquals(root.width.toFloat(), act.pages.screenRect(0)!!.right, 1f)
        act.setFullscreen(false)
        idle()
        apply()
        assertEquals(64, root.paddingLeft)
        assertEquals(72, root.paddingRight)
        assertTrue(act.pages.screenRect(0)!!.left > 0f)
        assertTrue(act.pages.height < root.height)
    }

    @Test fun outlineDisclosureAndGlobalToggleLeaveTitlesAsNavigation() {
        val act = open()
        val panel = requireNotNull(act.chrome.panel(1))
        val root = panel.window!!.decorView
        idle(260)
        val list = descendants(root).filterIsInstance<RecyclerView>().first()
        fun count() = list.adapter!!.itemCount
        assertEquals(3, count())
        clickDescription(root, "Aufgabe 1 ausklappen")
        assertEquals(4, count())
        clickDescription(root, "Lösung 1 ausklappen")
        assertEquals(5, count())
        clickDescription(root, "Alle Gliederungspunkte einklappen")
        assertEquals(3, count())
        clickDescription(root, "Alle Gliederungspunkte ausklappen")
        assertEquals(6, count())
        val target = descendants(root).filterIsInstance<TextView>().first { it.text == "Lösung 2" }
        target.parent.let { (it as View).performClick() }
        idle(200)
        assertFalse(panel.isShowing)
    }

    @Test fun outlineEditorDragsBranchAndKeepsItsPdfDestination() {
        val act = open()
        act.v4.outlineEditor()
        waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true }
        val editor = ShadowDialog.getLatestDialog()
        val root = editor.window!!.decorView
        idle(260)
        val list = descendants(root).filterIsInstance<RecyclerView>().first()
        val handle = byDescription(list, "Aufgabe 1 verschieben")
        val target = byDescription(list, "Aufgabe 2 verschieben")
        fun center(view: View): Rect = Rect(0, 0, view.width, view.height).also { list.offsetDescendantRectToMyCoords(view, it) }
        val from = center(handle)
        val to = center(target)
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, from.centerX().toFloat(), y, 0)
            try { list.dispatchTouchEvent(event) } finally { event.recycle() }
            idle(16)
        }
        touch(MotionEvent.ACTION_DOWN, from.centerY().toFloat())
        val distance = to.centerY() - from.centerY()
        for (step in 1..10) touch(MotionEvent.ACTION_MOVE, (from.centerY() + distance * step / 9).toFloat())
        touch(MotionEvent.ACTION_UP, to.centerY().toFloat())
        idle(350)
        clickText(root, "Fertig")
        waitUntil { !editor.isShowing }
        // V33: die Datei wird nach dem Schließen im Hintergrund geschrieben
        waitUntil { act.session?.hasPending == false }
        PDDocument.load(pdf).use { doc ->
            val nodes = PageOps.readOutline(doc)
            assertEquals(listOf("Überblick", "Aufgabe 2", "Aufgabe 1"), nodes.map { it.title })
            assertEquals("Lösung 1", nodes.last().children.single().title)
            val moved = doc.documentCatalog.documentOutline.lastChild
            val dest = moved.destination as PDPageXYZDestination
            assertTrue(moved.isBold)
            assertEquals(630, dest.top)
            assertEquals(1.25f, dest.zoom, 0.001f)
            assertEquals(PageMode.USE_THUMBS, doc.documentCatalog.pageMode)
        }
    }

    @Test fun outlineEditorMovesToAnotherParentEditsPageAndDeletesSubtree() {
        val act = open()
        act.v4.outlineEditor()
        waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true }
        val editor = ShadowDialog.getLatestDialog()
        val root = editor.window!!.decorView
        idle(260)
        clickDescription(root, "Aufgabe 1 ausklappen")
        clickDescription(root, "Lösung 1")
        clickText(root, "Bewegen")
        val picker = ShadowDialog.getLatestDialog() as AlertDialog
        val choices = descendants(picker.window!!.decorView).filterIsInstance<ListView>().first()
        val parent = (0 until choices.adapter.count).first { choices.adapter.getItem(it).toString() == "Aufgabe 2" }
        choices.performItemClick(null, parent, choices.adapter.getItemId(parent))
        picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle(200)

        clickDescription(root, "Lösung 1")
        clickText(root, "Bearbeiten")
        val edit = ShadowDialog.getLatestDialog() as AlertDialog
        val fields = descendants(edit.window!!.decorView).filterIsInstance<EditText>().toList()
        fields[0].setText("Verschobene Lösung")
        fields[1].setText("5")
        edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle(200)
        // V32: „OK“ speichert sofort; V33: im Dokument sofort, in die Datei nach dem Schließen
        waitUntil { act.session!!.rd.outline.any { it.title == "Verschobene Lösung" } }
        waitUntil { descendants(root).filterIsInstance<TextView>().none { it.text == "Wird gespeichert …" } }
        idle(300)

        clickDescription(root, "Verschobene Lösung")
        clickDescription(root, "Aufgabe 1")
        clickText(root, "Löschen")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        idle(200)
        clickText(root, "Fertig")
        waitUntil { !editor.isShowing }
        waitUntil { act.session?.hasPending == false }
        PDDocument.load(pdf).use { doc ->
            val nodes = PageOps.readOutline(doc)
            assertEquals(listOf("Überblick", "Aufgabe 2"), nodes.map { it.title })
            val changed = nodes.last().children.last()
            assertEquals("Verschobene Lösung", changed.title)
            assertEquals(4, changed.page)
            assertEquals("Hinweis 1", changed.children.single().title)
        }
    }
}
