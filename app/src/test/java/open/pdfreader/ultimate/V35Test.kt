package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.Toolbar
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
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V35: Werkzeugleiste im Lesemodus. Bisher wurden dort alle Werkzeuge der Seitenansicht ausgeblendet – „Einfügen“ und
 * „Formular vorbereiten“ waren leer (ohne „Werkzeugleiste bearbeiten“), neu zu den Favoriten hinzugefügte Werkzeuge wie
 * Rechteck oder Spoiler erschienen nicht. Bei PDFs ohne Text (Seitenansicht) war alles da.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V35Test {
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

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun textPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(3) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    for (l in 0 until 20) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, 760f - l * 18f); cs.showText("On reste en dessous du fameux plafond, ligne ${l + 1}, page ${p + 1}."); cs.endText() }
                }
            }
            d.save(f)
        }
        return f
    }

    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        idle(300)
        return a
    }

    /** Knöpfe der Werkzeugzeile (ohne Rückgängig/Einstellungen am Ende). */
    private fun row(a: ReaderActivity): List<ImageButton> {
        val r1 = a.findViewById<LinearLayout>(R.id.toolRow); val r2 = a.findViewById<LinearLayout>(R.id.toolRow2)
        return (views(r1) + views(r2)).filterIsInstance<ImageButton>().toList()
    }
    private fun labels(a: ReaderActivity) = row(a).map { it.contentDescription.toString() }

    @Test fun readingModeShowsAllToolsOfEveryToolbar() {
        val a = open(textPdf("V35_Artikel.pdf"))
        assertFalse("Text-PDF öffnet im Lesemodus", a.pageMode)

        // „Einfügen“ (wie im Bildschirmfoto 1): bisher nur die Hand – jetzt alle Werkzeuge, abgeblendet
        a.showToolbar("Einfügen"); idle(200)
        val ins = Toolbars.byName(ctx, "Einfügen").tools
        val l1 = labels(a)
        assertEquals(listOf("Blättern/Auswählen (kein Werkzeug)") + ins.map { "${it.label} (Seitenansicht)" } + "Werkzeugleiste bearbeiten", l1)
        assertTrue(row(a).filter { it.contentDescription.endsWith("(Seitenansicht)") }.all { it.alpha < 0.5f })
        assertTrue(texts(a.window.decorView).any { it.startsWith("„Einfügen“: Werkzeuge der Seitenansicht") })
        shot(a.window.decorView, "v35_01_einfuegen_lesemodus.png")

        // „Formular vorbereiten“
        a.showToolbar("Formular vorbereiten"); idle(200)
        val form = Toolbars.byName(ctx, "Formular vorbereiten").tools
        assertEquals(form.size + 2, labels(a).size)
        assertTrue("Werkzeugleiste bearbeiten" in labels(a))

        // Favoriten (Bildschirmfoto 5): V, O plus Stift, Mehrfachauswahl, Rechteck, Spoiler, Text einfügen
        val fav = listOf(Tool.VOCAB, Tool.ORIGINAL, Tool.PEN, Tool.MULTI, Tool.RECT, Tool.SPOILER, Tool.TEXT)
        Toolbars.update(ctx, Toolbars.FAVORITES, Toolbar(Toolbars.FAVORITES, fav, true))
        a.showToolbar(Toolbars.FAVORITES); idle(200)
        val l3 = labels(a)
        for (t in fav) assertTrue("${t.label} fehlt in $l3", l3.any { it == t.label || it == "${t.label} (Seitenansicht)" })
        assertTrue("V und O voll sichtbar", row(a).filter { it.contentDescription == Tool.VOCAB.label || it.contentDescription == Tool.ORIGINAL.label }.all { it.alpha == 1f })
        shot(a.window.decorView, "v35_02_favoriten_lesemodus.png")

        // abgeblendetes Werkzeug antippen → Seitenansicht mit diesem Werkzeug
        row(a).first { it.contentDescription == "Spoiler (Seitenansicht)" }.performClick(); idle(300)
        assertTrue(a.pageMode)
        assertEquals(Tool.SPOILER, a.activeTool)
        assertTrue(row(a).first { it.contentDescription == "Spoiler" }.alpha == 1f)
        shot(a.window.decorView, "v35_03_favoriten_seitenansicht.png")

        // eigene leere Leiste: „Werkzeugleiste bearbeiten“ bleibt erreichbar
        Toolbars.update(ctx, null, Toolbar("Leer", emptyList(), false))
        a.setPageMode(false); idle(200)
        a.showToolbar("Leer"); idle(200)
        assertEquals(listOf("Blättern/Auswählen (kein Werkzeug)", "Werkzeugleiste bearbeiten"), labels(a))
    }

    /** Mit einer eigenen PDF (nur wenn V35_PDF gesetzt ist). */
    @Test fun userPdf() {
        val path = System.getenv("V35_PDF") ?: return
        val f = File(ctx.cacheDir, "V35_Eigene.pdf").also { File(path).copyTo(it, overwrite = true) }
        val a = open(f)
        assertTrue(waitUntil(60) { !a.pageMode })
        a.showToolbar("Einfügen"); idle(200)
        assertEquals(Toolbars.byName(ctx, "Einfügen").tools.size + 2, labels(a).size)
        shot(a.window.decorView, "v35_04_artikel_einfuegen.png")
    }
}
