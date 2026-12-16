package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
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
import com.tom_roush.pdfbox.text.PDFTextStripper
import open.pdfreader.ultimate.core.Chapters
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.MarkTextView
import open.pdfreader.ultimate.ui.Organizer
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SaveTarget
import open.pdfreader.ultimate.ui.SettingsActivity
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

/**
 * V20: Seiten aus Kapitel löschen (PDF 1), Zurück = „Fertig“ im Seitenraster (PDF 2), „⋮“-Menü ausgedünnt und
 * Punkte in die App-Einstellungen verschoben (PDF 3), eigener Standardspeicherort für alle übrigen Dateien (4),
 * Stift-Tipp auf weiße Fläche beendet das Markieren (Video 5a/5b), ausgewählte Markierung leuchtet auf (Video 6).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V20Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putBoolean("pen_auto", true)
            .putString("default_view", "page").commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    private fun idle(ms: Long = 25) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun find(root: View, name: String): View = views(root).first { (it.contentDescription?.toString() == name || (it as? TextView)?.text?.toString() == name) && it.isShown }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun render(a: ReaderActivity) {
        val probe = Bitmap.createBitmap(a.pages.width, a.pages.height, Bitmap.Config.ARGB_8888)
        waitUntil(30) { a.pages.draw(Canvas(probe)); a.pages.queue.cachedBase(a.pages.currentPage) != null }
        idle(100)
    }
    private fun open(f: File, pageMode: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val c = Robolectric.buildActivity(ReaderActivity::class.java, i).setup(); ctl = c
        val a = c.get()
        assertTrue(waitUntil { a.session?.opened == true })
        a.setPageMode(pageMode); idle(300)
        if (pageMode) render(a)
        return a
    }
    private var ctl: org.robolectric.android.controller.ActivityController<ReaderActivity>? = null
    private fun pageText(f: File, page: Int) = PDDocument.load(f).use { d -> PDFTextStripper().apply { startPage = page + 1; endPage = page + 1 }.getText(d).trim() }

    /** Sechs Seiten, Gliederung: A (S. 1) › A.1 (S. 2, endet oben auf S. 3), B (Mitte S. 3), C (S. 5). */
    private fun chapterPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val pages = List(6) { PDPage(PDRectangle.A4).also(d::addPage) }
            fun write(p: Int, lines: List<Triple<String, Float, Boolean>>) = PDPageContentStream(d, pages[p]).use { cs ->
                for ((t, y, b) in lines) { cs.beginText(); cs.setFont(if (b) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, if (b) 18f else 11f); cs.newLineAtOffset(60f, y); cs.showText(t); cs.endText() }
            }
            fun body(tag: String, p: Int, from: Float, n: Int) = (0 until n).map { Triple("$tag Text Zeile ${it + 1} auf Seite ${p + 1} mit etwas Inhalt zum Lesen und Markieren.", from - it * 16f, false) }
            write(0, listOf(Triple("Kapitel A", 780f, true)) + body("A", 0, 745f, 20))
            write(1, listOf(Triple("Abschnitt A.1", 780f, true)) + body("A1", 1, 745f, 20))
            write(2, body("A1", 2, 780f, 8) + listOf(Triple("Kapitel B", 600f, true)) + body("B", 2, 565f, 12))
            write(3, body("B", 3, 780f, 20))
            write(4, listOf(Triple("Kapitel C", 780f, true)) + body("C", 4, 745f, 20))
            write(5, body("C", 5, 780f, 20))
            val outline = PDDocumentOutline()
            fun item(title: String, p: Int, top: Int) = PDOutlineItem().apply { this.title = title; destination = PDPageXYZDestination().apply { page = pages[p]; this.top = top } }
            val a = item("Kapitel A", 0, 805); outline.addLast(a); a.addLast(item("Abschnitt A.1", 1, 805))
            outline.addLast(item("Kapitel B", 2, 625)); outline.addLast(item("Kapitel C", 4, 805))
            d.documentCatalog.documentOutline = outline
            d.save(f)
        }
        return f
    }

    @Test fun deletePagesOfChapter() {
        val f = chapterPdf("V20_Kapitel.pdf")
        val oldC = pageText(f, 4)
        val a = open(f)
        val s = a.session!!
        val outline = s.rd.outline
        assertEquals(listOf("Kapitel A", "Abschnitt A.1", "Kapitel B", "Kapitel C"), outline.map { it.title })
        // Seitenbestimmung: geteilte Seite 3 (A.1 endet, B beginnt) bleibt, solange nicht beide gewählt sind
        fun plan(vararg sel: Int) = Chapters.plan(s.rd, outline, 6, sel.toSet())
        assertEquals(listOf(0, 1), plan(0).pages); assertEquals(setOf(0, 1), plan(0).entries); assertEquals(listOf(2), plan(0).shared)
        assertEquals(listOf(1), plan(1).pages); assertEquals(listOf(2), plan(1).shared)
        assertEquals(listOf(3), plan(2).pages); assertEquals(listOf(2), plan(2).shared)
        assertEquals(listOf(0, 1, 2, 3), plan(0, 2).pages); assertTrue(plan(0, 2).shared.isEmpty())
        assertEquals(listOf(4, 5), plan(3).pages)

        // Dialog: Kapitel A antippen → Unterpunkt A.1 mit ausgewählt
        a.goToPage(4); idle(200)
        a.v4.org.chapterDeleteDialog()
        idle(200)
        var root = Organizer.last!!.window!!.decorView
        val boxes = views(root).filterIsInstance<CheckBox>().toList()
        assertEquals(4, boxes.size)
        boxes[0].performClick(); idle(50)
        assertTrue(boxes[1].isChecked); assertFalse(boxes[1].isEnabled)
        assertTrue(texts(root).any { it.startsWith("2 Seiten löschen (1–2) · 2 Gliederungspunkte entfernen") && it.contains("Seite 3 bleibt") })
        boxes[0].performClick(); idle(50)
        assertFalse(boxes[1].isChecked)
        // Kapitel B löschen
        boxes[2].performClick(); idle(50)
        assertTrue(texts(root).any { it.startsWith("1 Seite löschen (4) · 1 Gliederungspunkt entfernen") })
        shot(root, "v20_01_seiten_aus_kapitel.png")
        (Organizer.last as androidx.appcompat.app.AlertDialog).getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick(); idle(100)
        assertTrue(waitUntil { s.opened && s.pageBoxes.size == 5 && a.pages.queue.rasterizer != null })
        render(a)
        assertEquals("nach dem Löschen zur neuen ersten Seite (V19)", 0, a.pages.currentPage)
        assertEquals(5, PDDocument.load(f).use { it.numberOfPages })
        assertEquals(listOf("Kapitel A", "Abschnitt A.1", "Kapitel C"), s.rd.outline.map { it.title })
        assertEquals(listOf("Kapitel A", "Abschnitt A.1", "Kapitel C"), PDDocument.load(f).use { d ->
            generateSequence(d.documentCatalog.documentOutline.firstChild) { it.nextSibling }.flatMap { sequenceOf(it) + generateSequence(it.firstChild) { c -> c.nextSibling } }.map { it.title }.toList()
        })
        assertEquals(oldC, pageText(f, 3))
        assertTrue("geteilte Seite blieb erhalten", pageText(f, 2).contains("Kapitel B") && pageText(f, 2).contains("A1 Text Zeile 1"))
        // V45 (Punkt 2): Seiten löschen ist endgültig – kein Rückgängig-Schritt
        assertNull(s.structUndoLabel)
        assertEquals(1, s.lastRemovedPages)
        shot(a.window.decorView, "v20_02_nach_kapitel_loeschen.png")
    }

    @Test fun backInPageGridAppliesLikeDone() {
        val f = chapterPdf("V20_Zurueck.pdf")
        val a = open(f)
        val s = a.session!!
        a.goToPage(3); idle(200); render(a)
        fun gridDeleteFirst(): View {
            a.v4.org.open(); idle(200)
            val root = Organizer.last!!.window!!.decorView
            assertTrue(waitUntil(20) { views(root).filterIsInstance<RecyclerView>().firstOrNull()?.findViewHolderForAdapterPosition(0) != null })
            find(root, "Bearbeiten").performClick(); idle(50)
            val rv = views(root).filterIsInstance<RecyclerView>().first()
            rv.findViewHolderForAdapterPosition(0)!!.itemView.performClick(); idle(30)
            // V45 (Punkt 2): Löschen wirkt sofort (nach Rückfrage); Zurück/✕ übernehmen weiter die übrigen Änderungen
            find(root, "Im Uhrzeigersinn drehen").performClick(); idle(50)
            return root
        }
        // Zurücktaste nach dem Drehen: keine Rückfrage, übernehmen wie „Fertig“
        gridDeleteFirst()
        val dlg = Organizer.last!!
        dlg.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)); dlg.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)); idle(100)
        val latest = ShadowDialog.getLatestDialog()
        assertFalse("keine Rückfrage mehr", latest.isShowing && texts(latest.window!!.decorView).contains("Änderungen an den Seiten übernehmen?"))
        assertTrue(waitUntil { s.opened && s.structUndoLabel == "Seiten organisiert" && a.pages.queue.rasterizer != null })
        assertEquals(90, PDDocument.load(f).use { it.getPage(0).rotation })
        // ✕ („Bearbeitung beenden“) ebenso
        gridDeleteFirst()
        find(Organizer.last!!.window!!.decorView, "Bearbeitung beenden").performClick(); idle(100)
        assertTrue(waitUntil { s.opened && PDDocument.load(f).use { it.getPage(0).rotation } == 180 })
        // Löschen: ohne Rückfrage (V46) sofort und endgültig
        a.v4.org.open(); idle(200)
        val root = Organizer.last!!.window!!.decorView
        assertTrue(waitUntil(20) { views(root).filterIsInstance<RecyclerView>().firstOrNull()?.findViewHolderForAdapterPosition(0) != null })
        find(root, "Bearbeiten").performClick(); idle(50)
        views(root).filterIsInstance<RecyclerView>().first().findViewHolderForAdapterPosition(0)!!.itemView.performClick(); idle(30)
        find(root, "Löschen").performClick(); idle(50)
        // V46: keine Rückfrage mehr – Löschen wirkt direkt
        assertTrue(waitUntil { s.opened && s.pageBoxes.size == 5 && a.pages.queue.rasterizer != null })
        assertEquals(5, PDDocument.load(f).use { it.numberOfPages })
        render(a)
        assertEquals(0, a.pages.currentPage)
    }

    @Test fun menuSlimmedAndSettingsMoved() {
        val a = open(chapterPdf("V20_Menue.pdf"))
        a.chrome.overflowSheet(); idle(200)
        val sheet = ShadowDialog.getLatestDialog()
        val t = texts(sheet.window!!.decorView)
        for (gone in listOf("Für Sie\nausgewählt", "Alle Werkzeuge anzeigen", "Seiten bearbeiten", "Ausfüllen, Unterschreiben, Redigieren", "Zum Startbildschirm hinzufügen",
                "Gehe zu Seite …", "Lesezeichen, Gliederung, Anmerkungen", "Lesezeichen für diese Seite setzen …", "Anmerkungsliste mit Filtern", "Seitenübersicht",
                "Suchen", "Vorlesen", "Vollbild", "Alle Anmerkungen entfernen …", "Werkzeugleiste ein-/ausblenden", "Werkzeugleisten anpassen …", "Tastaturkürzel",
                "Thema ändern", "Weitere PDF öffnen (neuer Tab)", "Diesen Tab schließen", "Dateibrowser"))
            assertFalse("„$gone“ ist gestrichen", gone in t)
        // V23: „Exportiere annotierte Seiten“ liegt unter „Exportieren“; „Jetzt in die PDF speichern“ und „Debug-Protokoll“ sind hier gestrichen
        for (kept in listOf("Teilen", "Zu KI mit Übersetzungsbefehl", "Mit KI teilen", "Nur KI-Vorlagetext kopieren", "Exportieren", "Drucken", "Anzeigeeinstellungen",
                "S-Pen markiert automatisch", "App-Einstellungen", "Beenden"))
            assertTrue("„$kept“ bleibt", kept in t)
        shot(sheet.window!!.decorView, "v20_03_menue.png")
        sheet.dismiss(); idle(50)
        // Funktionen selbst bleiben (Tastatur, andere Orte)
        assertTrue(a.menuAction(R.id.action_goto)); idle(100); ShadowDialog.getLatestDialog().dismiss()
        assertTrue(a.menuAction(R.id.action_tool)); idle(50); assertTrue(a.toolBarVisible)

        // App-Einstellungen: Werkzeugleiste, Werkzeugleisten anpassen, Tastaturkürzel, Thema, Standardspeicherort
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_general")!!.performClick(); idle(300)
        val g = frag()
        assertEquals("Werkzeugleiste ein-/ausblenden", g.findPreference<Preference>("toolbar_visible")!!.title)
        // V45 (Punkt 12): „Werkzeugleisten anpassen …“ steht unter „Individuelle Anpassung“
        assertNull(g.findPreference<Preference>("toolbars_edit"))
        assertEquals("Tastaturkürzel", g.findPreference<Preference>("shortcuts")!!.title)
        assertEquals("Speicherort", g.findPreference<Preference>("save_target")!!.title)   // V49 (Punkt 7)
        assertNotNull(g.findPreference<Preference>("save_folder_pick"))
        shot(sa.window.decorView, "v20_04_einstellungen_allgemein.png")
        (g.findPreference<androidx.preference.SwitchPreferenceCompat>("toolbar_visible")!!).performClick(); idle(50)
        assertFalse(PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean("toolbar_visible", true))
        val sc = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        sc.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last().findPreference<Preference>("s_custom")!!.performClick(); idle(300)
        val cg = sc.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        assertEquals("Werkzeugleisten anpassen …", cg.findPreference<Preference>("toolbars_edit")!!.title)
        cg.findPreference<Preference>("toolbars_edit")!!.performClick(); idle(300)
        val tb = ShadowDialog.getLatestDialog()
        assertTrue(texts(tb.window!!.decorView).contains("Werkzeugleisten anpassen"))
        assertTrue(texts(tb.window!!.decorView).any { it.startsWith("Favoriten") })
        shot(tb.window!!.decorView, "v20_05_werkzeugleisten_in_einstellungen.png")
        tb.dismiss(); idle(50)
        g.findPreference<Preference>("shortcuts")!!.performClick(); idle(200)
        assertTrue(texts(ShadowDialog.getLatestDialog().window!!.decorView).contains("Strg + F")); ShadowDialog.getLatestDialog().dismiss()
        // Thema steht unter „Ansicht“ als „Thema ändern“
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        assertEquals("Thema ändern", root.findPreference<Preference>("theme")!!.title)
        // zurück im Leser: Werkzeugleiste ausgeblendet, Werkzeug abgelegt
        a.selectTool(Tool.PEN)
        ctl!!.pause().resume(); idle(100)
        assertFalse(a.toolBarVisible); assertNull(a.activeTool)

        // Standardspeicherort (4): „Jedes Mal fragen“ → abfragen; Markierungsexport behält eigenen Ort
        assertNull(SaveTarget.direct(ctx, "x.pdf", null))
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString("save_target", "folder").putString("save_folder", "content://nicht.vorhanden/tree/x").commit()
        assertNull("nicht erreichbarer Ordner → Ort abfragen", SaveTarget.direct(ctx, "x.pdf", null))
        assertEquals("fester Ordner (noch nicht gewählt)".take(12), SaveTarget.describe(ctx).take(12))
    }

    /** Stift (oder Finger) tippt/zieht auf einer Ansicht (Bildschirmkoordinaten). */
    private fun stylus(v: View, pts: List<Pair<Float, Float>>) {
        val down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        fun ev(action: Int, p: Pair<Float, Float>) {
            val c = arrayOf(MotionEvent.PointerCoords().apply { x = p.first; y = p.second; pressure = 0.5f; size = 0.1f })
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, c, 0, 0, 1f, 1f, 0, 0, 0x4002, 0)
            try { v.dispatchTouchEvent(e) } finally { e.recycle() }
        }
        ev(MotionEvent.ACTION_DOWN, pts.first())
        for (p in pts.drop(1)) { idle(8); ev(MotionEvent.ACTION_MOVE, p) }
        idle(4); ev(MotionEvent.ACTION_UP, pts.last()); idle(60)
    }
    private fun userPt(a: ReaderActivity, page: Int, x: Float, y: Float): Pair<Float, Float> =
        floatArrayOf(x, y).also { a.pages.userToScreen(page)!!.mapPoints(it) }.let { it[0] to it[1] }
    private fun textPt(a: ReaderActivity, needle: String, charIdx: Int = 3): Pair<Float, Float> {
        val rd = a.session!!.rd
        val o = rd.text.indexOf(needle); assertTrue(needle, o >= 0)
        val (page, quads) = Geometry.quads(rd, o + charIdx, o + charIdx + 1).entries.first()
        val q = quads.first().copyOf(); a.pages.userToScreen(page)!!.mapPoints(q)
        return ((q[0] + q[2]) / 2f) to ((q[1] + q[5]) / 2f)
    }

    @Test fun penTapOnWhiteAreaEndsMarking() {
        val a = open(chapterPdf("V20_Stift.pdf"))
        val s = a.session!!
        a.showToolbar("Annotieren"); a.selectTool(Tool.HIGHLIGHT); idle(50)
        // auf Text tippen → Wort markiert und ausgewählt
        stylus(a.pages, listOf(textPt(a, "A Text Zeile 3 auf Seite 1"))); idle(500)
        assertEquals(1, s.marks.size); assertNotNull(a.pages.selMarkId)
        // weiße Fläche weit unter dem Text: Markieren endet, nichts Neues markiert (Video 5b)
        val blank = userPt(a, 0, 300f, 150f)
        stylus(a.pages, listOf(blank)); idle(120)
        assertEquals(1, s.marks.size); assertNull(a.pages.selMarkId)
        stylus(a.pages, listOf(blank)); idle(120); stylus(a.pages, listOf(blank)); idle(500)
        assertEquals("auch mehrfaches Tippen markiert keinen entfernten Text", 1, s.marks.size)
        // Ziehen nur über weiße Fläche
        stylus(a.pages, (0..10).map { userPt(a, 0, 80f + it * 30f, 140f) }); idle(500)
        assertEquals(1, s.marks.size)
        // Ziehen vom linken Rand in die Zeile hinein markiert weiterhin
        val (lx, ly) = textPt(a, "A Text Zeile 6 auf Seite 1", 0)
        val (rx, _) = textPt(a, "A Text Zeile 6 auf Seite 1", 16)
        stylus(a.pages, (0..12).map { (lx - 60f + (rx - lx + 60f) * it / 12f) to ly }); idle(500)
        assertEquals(2, s.marks.size)

        // Lesemodus: Tipp rechts neben der kurzen Überschrift „Kapitel B“ (weiße Fläche) markiert nichts
        a.setPageMode(false); idle(400)
        a.goToPage(2); idle(400)
        val head = views(a.reader).filterIsInstance<MarkTextView>().first { it.text.toString() == "Kapitel B" }
        val before = s.marks.size
        stylus(a.reader, listOf((head.left + head.width * 0.85f) to (head.top + head.height / 2f))); idle(500)
        assertEquals(before, s.marks.size); assertNull(a.selection.selectedId)
        stylus(a.reader, listOf((head.left + head.totalPaddingLeft + 20f) to (head.top + head.height / 2f))); idle(500)
        assertEquals("auf dem Text selbst wird weiterhin markiert", before + 1, s.marks.size)
    }

    private fun avgLum(b: Bitmap, l: Int, t: Int, r: Int, bt: Int): Double {
        var sum = 0.0; var n = 0
        for (y in t until bt) for (x in l until r) { val c = b.getPixel(x, y); sum += 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c); n++ }
        return sum / n.coerceAtLeast(1)
    }

    @Test fun selectedMarkGlows() {
        val a = open(chapterPdf("V20_Leuchten.pdf"))
        val s = a.session!!
        val o = s.rd.text.indexOf("A Text Zeile 4 auf Seite 1")
        val m = s.createFromDrag(o, o + 26)!!
        a.clearPageSelection(); idle(100); render(a)
        val (page, quads) = Geometry.quads(s.rd, m.start, m.end).entries.first()
        val q = quads.first().copyOf(); a.pages.userToScreen(page)!!.mapPoints(q)
        val l = (minOf(q[0], q[4]) + 2).toInt(); val r = (maxOf(q[2], q[6]) - 2).toInt(); val t = (minOf(q[1], q[3]) + 1).toInt(); val b = (maxOf(q[5], q[7]) - 1).toInt()
        fun lum(): Double { val bm = Bitmap.createBitmap(a.pages.width, a.pages.height, Bitmap.Config.ARGB_8888); a.pages.draw(Canvas(bm)); return avgLum(bm, l, t, r, b) }
        val normal = lum()
        // Markierung antippen → ausgewählt, leuchtet auf (dunklerer, kräftigerer Ton wie Xodo)
        stylus(a.pages, listOf(textPt(a, "A Text Zeile 4 auf Seite 1", 5))); idle(500)
        assertEquals(m.id, a.pages.selMarkId)
        val glow = lum()
        assertTrue("ausgewählt dunkler: $normal → $glow", glow < normal - 15)
        shot(a.window.decorView, "v20_06_markierung_leuchtet_seitenansicht.png")
        a.clearPageSelection(); idle(100)
        assertEquals(normal, lum(), 2.0)

        // Lesemodus
        a.setPageMode(false); idle(400)
        val mark = s.marks.first { it.id == m.id }
        a.selection.select(mark); idle(200)
        val tv = views(a.reader).filterIsInstance<MarkTextView>().first { it.decos.any { d -> d.id == mark.id } }
        assertEquals(mark.id, tv.glowId)
        shot(a.window.decorView, "v20_07_markierung_leuchtet_lesemodus.png")
        a.selection.clear(); idle(100)
        assertNull(tv.glowId)
    }
}
