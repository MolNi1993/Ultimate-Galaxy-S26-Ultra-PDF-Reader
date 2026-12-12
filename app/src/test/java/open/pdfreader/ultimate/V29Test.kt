package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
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
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Vocab
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.VocabOnline
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.Slots
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.Toolbars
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
 * V29: (1) PDF 1 – „les «frugaux»,“ zeigte nur „le“: verbundene/vergrößerte Markierungen behielten die alte Vokabel;
 * geschützte Leerzeichen bei « » galten nicht als Leerzeichen. (2) Vokabel-Textmarker: Kopie des Textmarkers mit eigenem
 * Symbol; Gelb = Vokabel, Orange = Text 1 zu 1 (einstellbar).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V29Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }
    private val origTransport = VocabOnline.transport
    private val YELLOW = Prefs.PALETTE[0]
    private val GREEN = Prefs.PALETTE[1]
    private val ORANGE = Prefs.PALETTE[4]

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
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun pdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            PDPageContentStream(d, p).use { cs ->
                val lines = listOf(
                    "Il reste sur la table pour les « frugaux », le",
                    "L'information a été relayée par la presse régionale.",
                    "Les attributions du ministre ont changé depuis lundi.",
                    "Les habitants dorment.",
                    "Il marche tranquillement.",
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
    private fun at(a: ReaderActivity, word: String): Int = a.session!!.rd.text.indexOf(word).also { assertTrue("„$word“", it >= 0) }
    private fun mark(a: ReaderActivity, word: String): Mark { val o = at(a, word); return a.session!!.createFromDrag(o, o + word.length)!! }
    private fun cur(a: ReaderActivity, m: Mark) = a.session!!.marks.first { it.id == m.id }

    // ==================================================================== Punkt 1 (PDF 1)

    @Test fun mergedOrExtendedMarkGetsNewVocab() {
        // Sonderzeichen: geschützte/schmale Leerzeichen bei « »
        val d = Vocab.loaded!!
        assertEquals("frugal", Vocab.convert(d, "les « frugaux »,")!!.text)
        assertEquals("frugal", Vocab.convert(d, "les « frugaux »,")!!.text)
        assertEquals("frugal", Vocab.convert(d, "«frugaux»,")!!.text)

        sp.edit().putString("note_mode", "vocab").commit()
        val a = open(pdf("V29_Frugaux.pdf"))
        val s = a.session!!
        val t = s.rd.text
        // 1) „les“ markieren → „le“; dann „«frugaux»,“ anfügen → verbunden → neue Vokabel „frugal“ (bisher blieb „le“)
        val les = at(a, "les «")
        val m0 = s.createFromDrag(les, les + 3)!!
        assertEquals("les", MarkText.of(s.rd, m0)); assertEquals("le", m0.note)
        val q = t.indexOf('«', les)
        val comma = t.indexOf(',', q)
        val merged = s.createFromDrag(q, comma + 1)!!
        assertEquals(m0.id, merged.id)
        assertTrue(MarkText.of(s.rd, cur(a, merged)).startsWith("les «"))
        assertEquals("frugal", cur(a, merged).note)
        s.undo(); idle(50)
        assertEquals("le", cur(a, m0).note)
        // 2) über die Anfasser vergrößern → ebenfalls neu
        val r = s.resize(cur(a, m0), les, comma + 1)!!
        assertEquals("frugal", cur(a, r).note)
        // 3) eigene Anmerkung bleibt beim Verbinden erhalten
        s.undo(); idle(50)
        s.update(cur(a, m0), cur(a, m0).copy(note = "mein Text", noteAuto = false))
        val again = s.createFromDrag(q, comma + 1)!!
        assertEquals("mein Text", cur(a, again).note)
    }

    // ==================================================================== Punkt 2: Vokabel-Textmarker

    // V31: Farbregeln des Vokabel-Textmarkers (V29) ersetzt durch zwei Werkzeuge mit festen Farben → V31Test
}
