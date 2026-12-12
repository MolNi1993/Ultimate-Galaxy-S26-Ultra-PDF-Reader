package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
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
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.ToolHelp
import open.pdfreader.ultimate.ui.ToolbarEditor
import open.pdfreader.ultimate.ui.Toolbars
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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
 * V37: 1. Lesemodus springt nicht mehr (Video 1a, PDF 1b) – Ursache: Messdurchgang ohne feste Größe.
 * 2. Bezeichnungen im Leisten-Editor vollständig und mehrzeilig. 3. Reiter „Erklärung“ unter „Alle“.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V37Test {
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
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Artikel mit vielen mehrzeiligen Absätzen (wie in Zeitungsartikeln). */
    private fun articlePdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        val words = "Le gouvernement a annoncé une hausse des cotisations patronales destinées à couvrir le coût de l'absentéisme".split(" ")
        PDDocument().use { d ->
            var para = 0
            repeat(4) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    var y = 780f
                    while (y > 120f) {
                        para++
                        val lines = 3 + para % 3
                        for (l in 0 until lines) {
                            val txt = (0 until 12).joinToString(" ") { words[(para * 7 + l * 12 + it) % words.size] }
                            cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(60f, y); cs.showText(if (l == 0) "$para. $txt" else txt); cs.endText()
                            y -= 14f
                        }
                        y -= 16f
                    }
                }
            }
            d.save(f)
        }
        return f
    }

    private fun open(f: File, page: Boolean): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        a.setPageMode(page)
        idle(800)
        return a
    }

    // ==================================================================== Punkt 1

    /** Bildschirmlage (y) der sichtbaren Absätze: Absatznummer → y. */
    private fun visible(a: ReaderActivity): Map<Int, Int> {
        val rv = a.findViewById<RecyclerView>(R.id.reader)
        return (0 until rv.childCount).associate { i ->
            val v = rv.getChildAt(i); val l = IntArray(2); v.getLocationOnScreen(l)
            rv.getChildAdapterPosition(v) to l[1]
        }
    }

    /** Vollbild ein/aus – der Text muss auf dem Bildschirm stehen bleiben (vorher sprang er mehrere Absätze zurück). */
    private fun assertStaysOnScreen(a: ReaderActivity, pi: Int, tag: String, slack: Int = 0) {
        val rv = a.findViewById<RecyclerView>(R.id.reader)
        val lm = rv.layoutManager as LinearLayoutManager
        lm.scrollToPositionWithOffset(pi, 260); idle(500)
        val before = visible(a)
        assertTrue("$tag: Absatz $pi sichtbar ($before)", pi in before)
        for ((step, on) in listOf(true, false, true, false).withIndex()) {
            a.setFullscreen(on); idle(120)
            val now = visible(a)
            assertTrue("$tag Schritt $step (Vollbild $on): Absatz $pi bleibt stehen – vorher $before, jetzt $now", now[pi] != null && kotlin.math.abs(now[pi]!! - before[pi]!!) <= slack)
            idle(1800)
            assertEquals("$tag Schritt $step: nach dem Umschalten unverändert", now[pi], visible(a)[pi])
        }
        // Jede neue Messung (z. B. Seitenzahl, Leisten) darf die Liste nicht verschieben
        a.findViewById<View>(R.id.chrome).requestLayout(); idle(200)
        assertTrue("$tag: nach erneutem Layout", kotlin.math.abs(visible(a)[pi]!! - before[pi]!!) <= slack)
    }

    @Test fun readingModeDoesNotJumpNearTheEnd() {
        val a = open(articlePdf("V37_Artikel.pdf"), page = false)
        val s = a.session!!
        assertFalse("Lesemodus", a.pageMode)
        val n = s.rd.paras.size
        assertTrue("genug Absätze ($n)", n >= 20)
        shot(a.window.decorView, "v37_01_lesemodus.png")
        // Am Dokumentende (dort sprang es) und in der Mitte
        assertStaysOnScreen(a, n - 5, "Ende")
        shot(a.window.decorView, "v37_02_lesemodus_ende.png")
        assertStaysOnScreen(a, n / 2, "Mitte")
        // ganz am Ende kann die Liste nicht über ihr Ende hinaus: sie rückt höchstens um die Höhe der Leisten nach
        val bars = a.findViewById<View>(R.id.chrome).height + a.findViewById<View>(R.id.bottomBar).height
        assertStaysOnScreen(a, n - 2, "Letzte", slack = bars)
    }

    @Test fun userPdf1b() {
        val path = System.getenv("V37_PDF"); assumeTrue(path != null && File(path).exists())
        val f = File(ctx.cacheDir, "1b.pdf"); File(path!!).copyTo(f, true)
        val a = open(f, page = false)
        val s = a.session!!
        val pi = s.rd.paraIndexAt(s.rd.text.indexOf("La Mutualité des employeurs rembourse"))
        assertTrue(pi > 0)
        assertStaysOnScreen(a, pi, "1b S. 24")
        assertStaysOnScreen(a, s.rd.paraIndexAt(s.rd.text.indexOf("Ce groupe réunit")), "1b Ce groupe")
        shot(a.window.decorView, "v37_03_pdf1b.png")
    }

    // ==================================================================== Punkt 2

    @Test fun editorShowsFullLabels() {
        val a = open(articlePdf("V37_Editor.pdf"), page = true)
        for (bar in listOf(Toolbars.FAVORITES, "Annotieren")) {
            a.v4.editToolbar(Toolbars.byName(ctx, bar)); idle(400)
            val ed = ToolbarEditor.last!!
            val root = ed.root
            val labels = views(root).filterIsInstance<TextView>().filter { it.tag == "label" && it.isShown }.toList()
            assertTrue("$bar: Bezeichnungen vorhanden", labels.size >= 10)
            for (tv in labels) {
                val tile = tv.parent as LinearLayout
                val l = tv.layout!!
                val plain = tv.text.toString().replace("­", "")
                assertEquals("vollständiger Name", tile.contentDescription, plain)
                for (i in 0 until l.lineCount) {
                    assertEquals("$plain: nicht abgeschnitten (Zeile $i)", 0, l.getEllipsisCount(i))
                    assertTrue("$plain: Zeile $i passt in die Kachel", l.getLineWidth(i) <= tv.width - tv.totalPaddingLeft - tv.totalPaddingRight + 1f)
                }
                assertTrue("$plain: alle Zeilen im Textfeld (${tv.height} für ${l.height})", tv.height - tv.totalPaddingTop - tv.totalPaddingBottom >= l.height)
                assertTrue("$plain: ganz sichtbar (Unterkante ${tv.bottom} in Kachel ${tile.height})", tv.bottom <= tile.height)
                val row0 = tile.parent as View
                assertTrue("$plain: Kachel nicht beschnitten (Zeile ${row0.height}, Kachel ${tile.height})", tile.height <= row0.height && tile.bottom <= row0.height)
                val want = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                val probe = TextView(ctx).apply { text = tv.text; textSize = 12.5f; paint.isFakeBoldText = true; setLineSpacing(0f, 0.95f)
                    setPadding(tv.paddingLeft, tv.paddingTop, tv.paddingRight, tv.paddingBottom); breakStrategy = tv.breakStrategy; hyphenationFrequency = tv.hyphenationFrequency }
                probe.measure(View.MeasureSpec.makeMeasureSpec(tv.width, View.MeasureSpec.EXACTLY), want)
                assertTrue("$plain: Platz für ${probe.measuredHeight}, hat ${tv.height}", tv.height >= probe.measuredHeight - 1)
                // eine Zeile der Kachelreihe: alle Kacheln gleich hoch
                val row = tile.parent as LinearLayout
                for (k in 0 until row.childCount) if (row.getChildAt(k) is LinearLayout) assertEquals(tile.height, row.getChildAt(k).height)
            }
            val smart = labels.firstOrNull { it.text.toString().replace("­", "") == "Intelligenter Textmarker" }
            if (smart != null) assertTrue("mehrzeilig", smart.lineCount >= 2)
            shot(root, "v37_04_editor_${if (bar == Toolbars.FAVORITES) "favoriten" else "annotieren"}.png")
            ed.dialog?.dismiss(); idle(200)
        }
        assertEquals("Freihand-Text­mar­ker", ToolbarEditor.wrapLabel("Freihand-Textmarker").replace("Frei­hand", "Freihand"))
        assertEquals("Stift", ToolbarEditor.wrapLabel("Stift"))
    }

    // ==================================================================== Punkt 3

    @Test fun explainTabIsInfoOnly() {
        val a = open(articlePdf("V37_Erklaerung.pdf"), page = true)
        // nicht in den Leisten zum Bearbeiten
        assertTrue(Toolbars.all(ctx).none { it.name == Toolbars.EXPLAIN })
        a.selectTool(Tool.PEN); idle(200)
        assertEquals(Tool.PEN, a.activeTool)

        // im Auswahlmenü direkt unter „Alle“
        a.chrome.toolbarDropdown(); idle(200)
        val pop = a.chrome.lastPopup!!
        val items = views(pop.contentView).filter { it.isClickable && it.contentDescription != null }.map { it.contentDescription.toString() }.toList()
        assertEquals("unter „Alle“: $items", items.indexOf("Alle") + 1, items.indexOf(Toolbars.EXPLAIN))
        shot(pop.contentView.rootView, "v37_05_auswahl_erklaerung.png")
        views(pop.contentView).first { it.contentDescription == Toolbars.EXPLAIN && it.isClickable }.performClick(); idle(300)
        assertEquals(Toolbars.EXPLAIN, a.prefs.toolbarName)
        assertNull("kein Werkzeug aktiv", a.activeTool)

        val row = a.findViewById<LinearLayout>(R.id.toolRow)
        fun descs() = views(row).mapNotNull { it.contentDescription?.toString() }.toList()
        val d0 = descs()
        for (t in ToolHelp.tools()) assertTrue("${t.label} in der Leiste", "${t.label} – Erklärung" in d0)
        assertFalse("nicht bearbeitbar", "Werkzeugleiste bearbeiten" in d0)
        assertTrue("Überblick", "Alle Werkzeuge im Überblick" in d0)
        assertEquals(Toolbars.EXPLAIN, a.findViewById<TextView>(R.id.toolbarTitle).text.toString())
        shot(a.window.decorView, "v37_06_leiste_erklaerung.png")

        // Symbol antippen → Erklärung, kein Werkzeug
        views(row).first { it.contentDescription == "Stift – Erklärung" }.performClick(); idle(400)
        val sh = ToolHelp.last!!
        assertTrue(sh.isShowing)
        assertEquals(Tool.PEN, ToolHelp.lastTool)
        assertNull(a.activeTool)
        val texts = views(sh.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()
        assertTrue("Titel", "Stift" in texts)
        assertTrue("Abschnitte $texts", listOf("SO GEHT'S", "EINSTELLUNGEN", "WO").all { it in texts })
        assertTrue("Einstellung Druck", texts.any { it.startsWith("•") && it.contains("Druck") })
        shot(sh.window!!.decorView, "v37_07_info_stift.png")
        sh.dismiss(); idle(200)

        // lange drücken ebenso; Bearbeiten der Leiste bleibt aus
        views(row).first { it.contentDescription == "Spoiler – Erklärung" }.performLongClick(); idle(400)
        assertEquals(Tool.SPOILER, ToolHelp.lastTool); ToolHelp.last!!.dismiss(); idle(200)
        val ed = ToolbarEditor.last
        a.v4.editToolbar(Toolbars.byName(ctx, Toolbars.EXPLAIN)); idle(200)
        assertSame("kein Editor für „Erklärung“", ed, ToolbarEditor.last)

        // jedes Werkzeug hat eine vollständige Erklärung
        for (t in ToolHelp.tools()) {
            val inf = ToolHelp.info(t)
            assertTrue(t.label, inf.what.length > 10 && inf.how.length > 10)
            ToolHelp.show(a, t); idle(60)
            assertEquals(t, ToolHelp.lastTool)
        }
        ToolHelp.last?.dismiss(); idle(100)

        // Überblick
        views(row).first { it.contentDescription == "Alle Werkzeuge im Überblick" }.performClick(); idle(400)
        val ov = ToolHelp.last!!
        val rows = views(ov.window!!.decorView).filter { it.isClickable && it.contentDescription in ToolHelp.tools().map { t -> t.label } }.toList()
        // V38: nach Leisten gruppiert, Werkzeuge mehrerer Leisten erscheinen in jeder Gruppe
        assertEquals(ToolHelp.groups(ctx).sumOf { it.second.size }, rows.size)
        assertEquals(ToolHelp.tools().toSet(), rows.map { r -> ToolHelp.tools().first { it.label == r.contentDescription } }.toSet())
        shot(ov.window!!.decorView, "v37_08_ueberblick.png")
        rows.first { it.contentDescription == "Wolke" }.performClick(); idle(300)
        assertEquals(Tool.CLOUD, ToolHelp.lastTool)
        ToolHelp.last!!.dismiss(); idle(200)

        // Lesemodus: Werkzeuge der Seitenansicht nicht abgeblendet, Antippen wechselt NICHT in die Seitenansicht
        a.setPageMode(false); idle(500)
        a.buildToolRow(); idle(100)
        val rect = views(row).first { it.contentDescription == "Rechteck – Erklärung" }
        assertEquals(1f, rect.alpha)
        rect.performClick(); idle(300)
        assertFalse("bleibt im Lesemodus", a.pageMode)
        assertEquals(Tool.RECT, ToolHelp.lastTool)
        ToolHelp.last!!.dismiss(); idle(200)

        // zurück zu einer normalen Leiste: Werkzeuge wieder wählbar
        a.showToolbar("Annotieren"); idle(200)
        assertTrue("Werkzeugleiste bearbeiten" in descs())
    }
}
