package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import open.pdfreader.ultimate.core.Chapters
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.OutlineEditor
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

/** V41: 1 Seitenübersicht öffnet auf der aktuellen Seite; 2 Gliederung › Löschen ordnet Seiten auch bei aufgeschobenem Lesemodus zu. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V41Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putString("default_view", "page").commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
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
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun clickText(root: View, label: String) = views(root).filterIsInstance<TextView>().first { it.text.toString() == label && it.isClickable }.performClick().also { idle(160) }
    private fun clickDescription(root: View, label: String) = views(root).first { it.contentDescription?.toString() == label && it.visibility == View.VISIBLE }.performClick().also { idle(160) }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        a.setPageMode(true); idle(400)
        return a
    }

    /**
     * Wie PDF 2a: schmale Seiten (360 × 720 pt), Gliederungsziele /XYZ 72 684 (Standardwert für 792 pt hohe Seiten),
     * über dem Ziel steht eine kurze Kopfzeile („UNITÉ 1“, „LEÇON 2“). Mehr als 30 Seiten → Lesemodus-Text aufgeschoben.
     */
    private fun bookPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val pages = List(40) { PDPage(PDRectangle(360f, 720f)).also(d::addPage) }
            val heads = mapOf(2 to "UNITÉ 1", 12 to "LEÇON 2", 22 to "UNITÉ 2", 30 to "LEÇON 4")
            for ((i, p) in pages.withIndex()) PDPageContentStream(d, p).use { cs ->
                heads[i]?.let { h -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 14f); cs.newLineAtOffset(16f, 686f); cs.showText(h); cs.endText() }
                for (l in 0 until 14) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(16f, 650f - l * 18f); cs.showText("Texte de la page ${i + 1}, ligne ${l + 1}."); cs.endText() }
            }
            val outline = PDDocumentOutline()
            fun item(t: String, p: Int) = PDOutlineItem().apply { title = t; destination = PDPageXYZDestination().apply { page = pages[p]; left = 72; top = 684 } }
            outline.addLast(item("Avant-propos", 0))
            val k1 = item("1. Kapitel 1", 2); outline.addLast(k1); k1.addLast(item("1.1 Einheit 1", 2)); k1.addLast(item("1.2 Einheit 2", 12))
            val k2 = item("2. Kapitel 2", 22); outline.addLast(k2); k2.addLast(item("2.1 Einheit 3", 22)); k2.addLast(item("2.2 Einheit 4", 30))
            d.documentCatalog.documentOutline = outline
            d.save(f)
        }
        return f
    }

    // ==================================================================== 2: „keine ganzen Seiten zugeordnet“

    @Test fun outlineDeleteAssignsPagesEvenWhenTextIsDeferred() {
        val f = bookPdf("V41_Buch.pdf")
        val a = open(f)
        val s = a.session!!
        assertFalse("Ursache: Lesemodus-Text bei großen PDFs aufgeschoben", s.reflowReady)
        assertTrue("ohne Text keine Textstellen der Gliederung", s.rd.outline.all { it.offset < 0 })
        OutlineEditor.lastDialog = null
        a.v4.outlineEditor()
        assertTrue(waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true && ShadowDialog.getLatestDialog() !is AlertDialog })
        val editor = ShadowDialog.getLatestDialog()
        val root = editor.window!!.decorView
        idle(260)
        clickDescription(root, "1. Kapitel 1 ausklappen")
        clickDescription(root, "1.1 Einheit 1")
        clickText(root, "Löschen")
        // erst wird der Text vorbereitet (Hinweis über dem Editor), dann erscheint der Lösch-Dialog mit den Seiten
        assertTrue(waitUntil(120) { OutlineEditor.lastDialog?.isShowing == true })
        assertNotNull(a.lastTextWait)
        assertTrue(s.reflowReady)
        val d = OutlineEditor.lastDialog!!
        val msg = texts(d.window!!.decorView).joinToString("\n")
        assertFalse(msg, msg.contains("keine ganzen Seiten"))
        assertTrue(msg, msg.contains("Zugeordnete Seiten: 3–12 (10 Seiten)."))
        assertFalse("Kopfzeile über dem Ziel gehört zum Kapitel – keine geteilte Seite", msg.contains("bleibt"))
        for (label in listOf("Auch Seiten löschen", "Kapitel exportieren und löschen", "Kapitel exportieren"))
            assertTrue(label, views(d.window!!.decorView).filterIsInstance<Button>().first { it.text.toString() == label }.isEnabled)
        shot(d.window!!.decorView, "v41_02_loeschen_seiten.png")
        // Kapitel 2 als Ganzes: Seiten 23–40 bis zum Ende
        val k2 = s.rd.outline.indexOfFirst { it.title == "2. Kapitel 2" }
        val plan = Chapters.plan(s.rd, s.rd.outline, s.pageBoxes.size, setOf(k2))
        assertEquals((22 until 40).toList(), plan.pages)
        assertTrue(plan.shared.isEmpty())
        d.dismiss(); editor.dismiss(); idle(100)
    }

    // ==================================================================== 1: Seitenübersicht auf der aktuellen Seite

    private fun visibleRange(rv: RecyclerView): IntRange {
        val lm = rv.layoutManager as LinearLayoutManager
        return lm.findFirstVisibleItemPosition()..lm.findLastVisibleItemPosition()
    }

    @Test fun pageOverviewOpensAtCurrentPage() {
        val f = bookPdf("V41_Uebersicht.pdf")
        val a = open(f)
        a.goToPage(33); idle(300)
        assertEquals(33, a.currentPage())
        a.v4.org.open()
        assertTrue(waitUntil(60) { open.pdfreader.ultimate.ui.Organizer.last?.isShowing == true })
        val dlg = open.pdfreader.ultimate.ui.Organizer.last!!
        idle(500)
        val rv = views(dlg.window!!.decorView).filterIsInstance<RecyclerView>().first()
        assertTrue("Seite 34 sichtbar: ${visibleRange(rv)}", 33 in visibleRange(rv))
        assertEquals(33, a.v4.org.lastOpenedAt)
        shot(dlg.window!!.decorView, "v41_01_seiten_aktuell.png")
        dlg.dismiss(); idle(100)
        // auch die Miniaturen-Übersicht
        a.goToPage(20); idle(300)
        a.dialogs.thumbsDialog()
        assertTrue(waitUntil(60) { ShadowDialog.getLatestDialog()?.isShowing == true })
        idle(500)
        val rv2 = views(ShadowDialog.getLatestDialog().window!!.decorView).filterIsInstance<RecyclerView>().first()
        assertTrue("Seite 21 sichtbar: ${visibleRange(rv2)}", 20 in visibleRange(rv2))
    }
}
