package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.Vocab
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.VocabOnline
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import org.junit.After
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
import org.robolectric.shadows.ShadowPopupMenu
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V28 (PDF 1): „In Originaltext umwandeln“ als Gegenstück zu „Zu Vokabel umwandeln“; im Markierungsmenü erscheint
 * jeweils nur der Knopf, den die Einstellung „Anmerkung beim Markieren“ nicht ohnehin erledigt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V28Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }
    private val origTransport = VocabOnline.transport

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        VocabOnline.transport = { _ -> """{"error":{"code":"missingtitle"}}""" }
        Vocab.dict(ctx)
    }
    @After fun done() { VocabOnline.transport = origTransport }

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun idle(ms: Long = 25) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun shotWithPopup(a: ReaderActivity, popup: View, name: String) {
        val root = a.window.decorView
        val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        root.draw(c)
        val p = IntArray(2); popup.getLocationOnScreen(p); val o = IntArray(2); root.getLocationOnScreen(o)
        c.translate((p[0] - o[0]).toFloat(), (p[1] - o[1]).toFloat()); popup.draw(c)
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun pdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            PDPageContentStream(d, p).use { cs ->
                val lines = listOf(
                    "La mobilisation des logements en friche et inoccupés.",
                    "L'information a été relayée par la presse régionale.",
                    "Les attributions du ministre ont changé depuis lundi.",
                )
                var y = 780f
                for (l in lines) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, y); cs.showText(l); cs.endText(); y -= 40f }
            }
            d.save(f)
        }
        return f
    }
    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil { a.session?.opened == true })
        a.setPageMode(false); idle(300)
        assertTrue(waitUntil(30) { a.reader.childCount > 0 })
        return a
    }
    private fun mark(a: ReaderActivity, word: String): Mark {
        val s = a.session!!
        val o = s.rd.text.indexOf(word)
        assertTrue("„$word“", o >= 0)
        return s.createFromDrag(o, o + word.length)!!
    }
    private fun cur(a: ReaderActivity, m: Mark) = a.session!!.marks.first { it.id == m.id }
    /** Lesemodus: Markierung auswählen, kleinen Pfeil tippen → Einträge des Menüs. */
    private fun arrowMenu(a: ReaderActivity, m: Mark): ShadowPopupMenu {
        a.selection.select(cur(a, m)); idle(150)
        a.selection.popupView.findViewById<View>(R.id.selMore).performClick(); idle(100)
        return shadowOf(ShadowPopupMenu.getLatestPopupMenu())
    }
    private fun titles(p: ShadowPopupMenu): List<String> {
        val menu = ShadowPopupMenu.getLatestPopupMenu().menu
        return (0 until menu.size()).map { menu.getItem(it).title.toString() }
    }
    private fun click(p: ShadowPopupMenu, title: String) {
        val menu = ShadowPopupMenu.getLatestPopupMenu().menu
        p.onMenuItemClickListener.onMenuItemClick((0 until menu.size()).map { menu.getItem(it) }.first { it.title == title }); idle(100)
    }

    @Test fun textModeShowsOnlyToVocab() {
        val a = open(pdf("V28_Text.pdf"))
        assertFalse(open.pdfreader.ultimate.io.Prefs(ctx).vocabMode)
        val m = mark(a, "relayée")
        assertTrue(cur(a, m).noteAuto)
        val p = arrowMenu(a, m)
        assertEquals(listOf("Websuche", "Zu Vokabel umwandeln", "Markierten Text kopieren", "Abflachen"), titles(p))
        click(p, "Zu Vokabel umwandeln")
        assertTrue(waitUntil { !cur(a, m).noteAuto })
        assertEquals("relayer", cur(a, m).note)
        // Seitenansicht: ⋮ ebenso nur „Zu Vokabel umwandeln“
        a.selection.clear(); a.setPageMode(true); idle(300)
        a.selectPageMark(cur(a, m)); idle(150)
        // V29: maßgeblich ist die Anmerkung der Markierung – sie ist jetzt eine Vokabel → „In Originaltext umwandeln“
        val more = a.barPage.moreItems.map { it.label }
        assertTrue(more.toString(), "In Originaltext umwandeln" in more && "Zu Vokabel umwandeln" !in more)
        // eine noch nicht umgewandelte Markierung zeigt „Zu Vokabel umwandeln“
        val m2 = mark(a, "attributions")
        a.selectPageMark(cur(a, m2)); idle(150)
        val more2 = a.barPage.moreItems.map { it.label }
        assertTrue(more2.toString(), "Zu Vokabel umwandeln" in more2 && "In Originaltext umwandeln" !in more2)
    }

    @Test fun vocabModeShowsOnlyToOriginalAndRestoresMarkedText() {
        sp.edit().putString("note_mode", "vocab").commit()
        val a = open(pdf("V28_Vokabel.pdf"))
        val s = a.session!!
        val m = mark(a, "relayée")
        assertEquals("relayer", cur(a, m).note); assertFalse(cur(a, m).noteAuto)
        // PDF 1: an der Stelle von „Zu Vokabel umwandeln“ steht jetzt „In Originaltext umwandeln“
        val p = arrowMenu(a, m)
        assertEquals(listOf("Websuche", "In Originaltext umwandeln", "Markierten Text kopieren", "Abflachen"), titles(p))
        shotWithPopup(a, a.selection.popupView, "v28_01_markierung_pfeil_vokabelmodus.png")
        click(p, "In Originaltext umwandeln")
        // wie im bisherigen Modus: Anmerkung = markierter Text (folgt der Markierung)
        assertTrue(cur(a, m).noteAuto)
        assertEquals("", cur(a, m).note)
        assertEquals("relayée", MarkText.of(s.rd, cur(a, m)))
        assertEquals("relayée", a.lastVocab)
        // Rückgängig → wieder die Vokabel
        s.undo(); idle(100)
        assertEquals("relayer", cur(a, m).note)
        a.selection.clear(); idle(50)

        // „Annotierten Text in Notiz kopieren“ aus → Originaltext steht ausdrücklich in der Anmerkung
        sp.edit().putBoolean("copy_to_note", false).commit()
        val m2 = mark(a, "attributions")
        assertEquals("attribution", cur(a, m2).note)
        a.originalMark(cur(a, m2)); idle(50)
        assertEquals("attributions", cur(a, m2).note); assertFalse(cur(a, m2).noteAuto)
        sp.edit().putBoolean("copy_to_note", true).commit()

        // Seitenansicht: ⋮ nur „In Originaltext umwandeln“
        a.setPageMode(true); idle(300)
        val probe = Bitmap.createBitmap(a.pages.width, a.pages.height, Bitmap.Config.ARGB_8888)
        assertTrue(waitUntil(30) { a.pages.draw(Canvas(probe)); a.pages.queue.cachedBase(a.pages.currentPage) != null })
        val m3 = mark(a, "logements")
        assertEquals("logement", cur(a, m3).note)
        a.selectPageMark(cur(a, m3)); idle(150)
        val more = a.barPage.moreItems.map { it.label }
        assertTrue(more.toString(), "In Originaltext umwandeln" in more && "Zu Vokabel umwandeln" !in more)
        assertEquals(more.indexOf("Websuche") + 1, more.indexOf("In Originaltext umwandeln"))
        a.barPage.moreItems.first { it.label == "In Originaltext umwandeln" }.action(); idle(50)
        assertTrue(cur(a, m3).noteAuto)

        // Einstellung zurück auf „bisheriger Modus“ → Menü zeigt wieder „Zu Vokabel umwandeln“
        sp.edit().putString("note_mode", "text").commit()
        a.setPageMode(false); idle(300)
        val p2 = arrowMenu(a, m3)
        assertEquals(listOf("Websuche", "Zu Vokabel umwandeln", "Markierten Text kopieren", "Abflachen"), titles(p2))
    }
}
