package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.ChapterColors
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.Organizer
import open.pdfreader.ultimate.ui.OutlineTitles
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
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
import kotlinx.coroutines.launch

/**
 * V32: Gliederung – leerer Titel bzw. Vorlage für neue Punkte (1, 2), „OK“ speichert sofort und „Zurück“ ohne Nachfrage (3),
 * nach Seitenzahl sortieren (5), Farben für alle Ebenen und nach Bearbeiten (6), aufgeklappt bleiben (7).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V32Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
    }

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun clickText(root: View, label: String) { views(root).filterIsInstance<TextView>().first { it.text.toString() == label && it.isClickable && it.isShown }.performClick(); idle(160) }
    private fun byDesc(root: View, d: String) = views(root).first { it.contentDescription?.toString() == d && it.isShown }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 8 Seiten; Gliederung (absichtlich unsortiert): C (S. 5), A (S. 1) › [A.2 (S. 7), A.1 (S. 2)], B (S. 3). */
    private fun pdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val heads = listOf("Kapitel A", "Abschnitt A.1", "Kapitel B", "", "Kapitel C", "", "Abschnitt A.2", "")
            for (p in 0 until 8) {
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs ->
                    if (heads[p].isNotEmpty()) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 22f); cs.newLineAtOffset(60f, 780f); cs.showText(heads[p]); cs.endText() }
                    for (l in 0 until 12) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(60f, 740f - l * 16f); cs.showText("Text Zeile ${l + 1} auf Seite ${p + 1} mit etwas Inhalt."); cs.endText() }
                }
            }
            PageOps.writeOutline(d, listOf(
                PageOps.ONode("Kapitel C", 4),
                PageOps.ONode("Kapitel A", 0, children = mutableListOf(PageOps.ONode("Abschnitt A.2", 6), PageOps.ONode("Abschnitt A.1", 1))),
                PageOps.ONode("Kapitel B", 2),
            ))
            d.save(f)
        }
        return f
    }
    private fun open(f: File, pageMode: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil { a.session?.opened == true })
        if (pageMode) a.setPageMode(true)
        idle(300)
        return a
    }
    private fun outlineOnDisk(f: File) = PDDocument.load(f).use { PageOps.readOutline(it) }
    private fun titles(n: List<PageOps.ONode>): List<String> = n.flatMap { listOf(it.title) + titles(it.children) }
    private fun editor(a: ReaderActivity): View {
        a.v4.outlineEditor()
        assertTrue(waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true && ShadowDialog.getLatestDialog() !is AlertDialog })
        idle(260)
        return ShadowDialog.getLatestDialog().window!!.decorView
    }
    private fun addDialog(root: View): AlertDialog {
        clickText(root, "Hinzufügen")
        return ShadowDialog.getLatestDialog() as AlertDialog
    }
    private fun fields(d: AlertDialog) = views(d.window!!.decorView).filterIsInstance<EditText>().toList()

    // ==================================================================== Punkte 1–3

    @Test fun newEntryTitleOkSavesAndBackSavesWithoutAsking() {
        val f = pdf("V32_Titel.pdf")
        val a = open(f)
        a.goToPage(2); idle(200)
        var root = editor(a)
        val ed = ShadowDialog.getLatestDialog()
        // Punkt 1: Titel leer (statt „Seite 3“), Seitenzahl vorbelegt
        var d = addDialog(root)
        assertEquals("", fields(d)[0].text.toString()); assertEquals("3", fields(d)[1].text.toString())
        shot(d.window!!.decorView, "v32_01_eintrag_leer.png")
        // leerer Titel wird nicht angenommen
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        assertTrue(d.isShowing)
        fields(d)[0].setText("Neuer Punkt")
        // Punkt 3: „OK“ übernimmt sofort ins Dokument, der Editor bleibt offen
        // (V33: die Datei wird beim Schließen des Editors im Hintergrund geschrieben)
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        assertTrue(waitUntil(120) { a.session!!.rd.outline.any { it.title == "Neuer Punkt" } })
        assertTrue(waitUntil(60) { "Wird gespeichert …" !in texts(root) })
        idle(300)
        assertTrue(ed.isShowing)
        assertEquals(2, a.session!!.rd.outline.last().page)
        assertTrue(a.session!!.outlinePending)
        // weitere Änderung (Löschen), dann „Zurück“: speichert ohne „Änderungen verwerfen?“
        views(root).first { it.contentDescription == "Kapitel C" && it.isShown }.performClick(); idle(100)
        clickText(root, "Löschen")
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        val before = ShadowDialog.getShownDialogs().size
        (ed as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed(); idle(100)
        assertTrue(waitUntil(120) { !ed.isShowing })
        assertTrue(ShadowDialog.getShownDialogs().drop(before).none { it is AlertDialog && texts(it.window!!.decorView).contains("Änderungen verwerfen?") })
        assertTrue(waitUntil { "Kapitel C" !in titles(outlineOnDisk(f)) })
        assertEquals(listOf("Kapitel A", "Abschnitt A.2", "Abschnitt A.1", "Kapitel B", "Neuer Punkt"), titles(outlineOnDisk(f)))

        // Punkt 2: Vorlagen
        fun prefill(template: String, page: Int): String {
            sp.edit().putString(OutlineTitles.KEY, template).commit()
            a.goToPage(page); idle(200)
            root = editor(a)
            d = addDialog(root)
            val t = fields(d)[0].text.toString()
            d.dismiss(); idle(50)
            ShadowDialog.getShownDialogs().lastOrNull { it !is AlertDialog && it.isShowing }?.let { it.dismiss() }; idle(100)
            return t
        }
        assertEquals("Seite 3", prefill("page", 2))
        assertEquals("04. ", prefill("number", 2))     // 3 Punkte auf oberster Ebene → Nummer 4
        assertEquals("Kapitel 4", prefill("chapter", 2))
        assertEquals("Kapitel B", prefill("heading", 2))
        OutlineTitles.save(ctx, null, "Lektion {nr} – {ueberschrift} (S. {seite})")
        assertEquals("Lektion 4 – Kapitel C (S. 5)", prefill("u:Lektion {nr} – {ueberschrift} (S. {seite})", 4))
        // ändern: bleibt gewählt; löschen: wieder „Kein Text“
        OutlineTitles.save(ctx, "Lektion {nr} – {ueberschrift} (S. {seite})", "Lektion {nr}")
        assertEquals("u:Lektion {nr}", sp.getString(OutlineTitles.KEY, null))
        assertEquals("Lektion 4", prefill("u:Lektion {nr}", 4))
        OutlineTitles.delete(ctx, "Lektion {nr}")
        assertEquals("none", sp.getString(OutlineTitles.KEY, null))
        assertEquals("", OutlineTitles.selected(ctx).pattern)
    }

    // ==================================================================== Punkt 5

    @Test fun sortByPageNumber() {
        val f = pdf("V32_Sort.pdf")
        val a = open(f)
        val root = editor(a)
        val ed = ShadowDialog.getLatestDialog()
        shot(root, "v32_02_editor_sortieren.png")
        byDesc(root, "Nach Seitenzahl sortieren").performClick(); idle(100)
        assertTrue(waitUntil(120) { a.session!!.rd.outline.firstOrNull()?.title == "Kapitel A" })
        assertTrue(waitUntil(60) { "Wird gespeichert …" !in texts(root) })
        assertEquals(listOf("Kapitel A", "Abschnitt A.1", "Abschnitt A.2", "Kapitel B", "Kapitel C"), a.session!!.rd.outline.map { it.title })
        idle(300)
        assertTrue("Editor bleibt offen", ed.isShowing)
        // zweites Mal: nichts zu tun
        byDesc(root, "Nach Seitenzahl sortieren").performClick(); idle(100)
        clickText(root, "Fertig")
        assertTrue(waitUntil { !ed.isShowing })
        // V33: nach dem Schließen im Hintergrund in die Datei
        assertTrue(waitUntil(60) { titles(outlineOnDisk(f)).first() == "Kapitel A" })
        assertEquals(listOf("Kapitel A", "Abschnitt A.1", "Abschnitt A.2", "Kapitel B", "Kapitel C"), titles(outlineOnDisk(f)))
        assertEquals(listOf(0, 2, 4), outlineOnDisk(f).map { it.page })
    }

    // ==================================================================== Punkt 6

    @Test fun colorsForAllLevelsAndAfterEditing() {
        val f = pdf("V32_Farben.pdf")
        val a = open(f)
        val s = a.session!!
        val pal = ChapterColors.PALETTE
        val c = ChapterColors.dark(pal[0]); val a2 = ChapterColors.light(pal[1], ChapterColors.FIRST_LIGHT)
        val a1 = ChapterColors.light(pal[1], 0.62f)
        // Reihenfolge in der Gliederung: C (Farbe 0), A (Farbe 1) mit A.2, A.1 (immer heller), B (Farbe 2)
        val e = ChapterColors.entryColors(s.rd.outline).toList()
        assertEquals(listOf("Kapitel C", "Kapitel A", "Abschnitt A.2", "Abschnitt A.1", "Kapitel B"), s.rd.outline.map { it.title })
        assertEquals(listOf(c, ChapterColors.dark(pal[1]), a2, a1, ChapterColors.dark(pal[2])), e)
        assertTrue(ChapterColors.isLight(a1)); assertFalse(ChapterColors.isLight(ChapterColors.dark(pal[1])))
        // Seiten: 1 A, 2 A.1, 3–4 B, 5–6 C, 7–8 A.2
        assertEquals(listOf(e[1], a1, e[4], e[4], c, c, a2, a2), ChapterColors.pageColors(s.rd.outline, 8).toList())

        a.v4.org.open(); idle(200)
        var root = Organizer.last!!.window!!.decorView
        var rv = views(root).filterIsInstance<RecyclerView>().first()
        assertTrue(waitUntil(20) { rv.findViewHolderForAdapterPosition(7) != null })
        fun label(pos: Int) = rv.findViewHolderForAdapterPosition(pos)!!.itemView.findViewById<TextView>(android.R.id.text1)
        fun bg(pos: Int) = (label(pos).background as GradientDrawable).color!!.defaultColor
        assertEquals(listOf(a1, e[4], e[4], c, c, a2, a2), (1..7).map(::bg))
        assertEquals("helle Farbe → dunkle Seitenzahl", 0xFF1B1B1B.toInt(), label(1).currentTextColor)
        assertEquals(android.graphics.Color.WHITE, label(3).currentTextColor)
        shot(root, "v32_03_seitenraster_farben.png")
        Organizer.last!!.dismiss(); idle(100)

        // Gliederung: Quadrate auch vor Unterpunkten
        var panel = requireNotNull(a.chrome.panel(1)); idle(260)
        var proot = panel.window!!.decorView
        byDesc(proot, "Kapitel A ausklappen").performClick(); idle(200)
        assertEquals(listOf(c, e[1], a2, a1, e[4]), views(proot).filter { it.contentDescription == "Kapitelfarbe" && it.isShown }.map { it.tag as Int }.toList())
        shot(proot, "v32_04_gliederung_farben.png")
        panel.dismiss(); idle(100)

        // nach dem Bearbeiten in der App (neuer Unterpunkt von B auf S. 4) sofort neue Farben
        val root2 = editor(a)
        val ed = ShadowDialog.getLatestDialog()
        clickText(root2, "Fertig"); assertTrue(waitUntil { !ed.isShowing })
        val changed = PageOps.readOutline(PDDocument.load(f)).also { n -> n.last().children.add(PageOps.ONode("Abschnitt B.1", 3)) }
        var done = false
        open.pdfreader.ultimate.io.DocSession.scope.launch { s.restructure("Test") { PageOps.writeOutline(it, changed) }; done = true }
        assertTrue(waitUntil { done }); idle(300)
        assertEquals(ChapterColors.light(pal[2], ChapterColors.FIRST_LIGHT), ChapterColors.pageColors(a.session!!.rd.outline, 8)[3])
        a.v4.org.open(); idle(200)
        root = Organizer.last!!.window!!.decorView
        rv = views(root).filterIsInstance<RecyclerView>().first()
        assertTrue(waitUntil(20) { rv.findViewHolderForAdapterPosition(3) != null })
        assertEquals(ChapterColors.light(pal[2], ChapterColors.FIRST_LIGHT), bg(3))
        Organizer.last!!.dismiss(); idle(100)
    }

    // ==================================================================== Punkt 7

    @Test fun expandedBranchStaysOpenAfterTapping() {
        val f = pdf("V32_Auf.pdf")
        val a = open(f)
        fun openPanel(): Pair<androidx.appcompat.app.AppCompatDialog, View> { val p = requireNotNull(a.chrome.panel(1)); idle(260); return p to p.window!!.decorView }
        var (panel, root) = openPanel()
        byDesc(root, "Kapitel A ausklappen").performClick(); idle(200)
        views(root).filterIsInstance<TextView>().first { it.text == "Abschnitt A.1" && it.isShown }.let { (it.parent as View).performClick() }
        idle(200)
        assertFalse(panel.isShowing)
        assertEquals(1, a.currentPage())
        // Standard: bleibt aufgeklappt
        openPanel().let { (p, r) -> panel = p; root = r }
        assertTrue(texts(root).contains("Abschnitt A.1"))
        assertNotNull(views(root).firstOrNull { it.contentDescription == "Kapitel A einklappen" && it.isShown })
        shot(root, "v32_07_gliederung_aufgeklappt.png")
        panel.dismiss(); idle(100)
        // Einstellung aus: wieder eingeklappt (wie bisher)
        sp.edit().putBoolean("outline_keep_expanded", false).commit()
        openPanel().let { (p, r) -> panel = p; root = r }
        assertFalse(texts(root).contains("Abschnitt A.1"))
        panel.dismiss(); idle(100)
    }

    // ==================================================================== Einstellungen

    @Test fun outlineSettingsCategory() {
        val rootPrefs = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val g = rootPrefs.findPreference<PreferenceGroup>("s_outline")!!
        assertEquals("Gliederung", g.title)
        val lp = g.findPreference<ListPreference>(OutlineTitles.KEY)!!
        assertEquals("Standardtext bei Gliederungserstellung", lp.title)
        assertEquals(listOf("none", "page", "number", "chapter", "heading"), lp.entryValues.map { it.toString() })
        assertEquals("Kein Text", lp.entries[0].toString())
        assertNotNull(g.findPreference<Preference>("outline_templates_edit"))
        assertNotNull(g.findPreference<Preference>("outline_keep_expanded"))

        OutlineTitles.save(ctx, null, "Lektion {nr}")
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_outline")!!.performClick(); idle(300)
        val list = frag().findPreference<ListPreference>(OutlineTitles.KEY)!!
        assertEquals("Kein Text", list.summary.toString())
        assertEquals("Eigene: Lektion {nr}", list.entries.last().toString())
        assertEquals("1 eigene Vorlage", frag().findPreference<Preference>("outline_templates_edit")!!.summary.toString())
        shot(sa.window.decorView, "v32_08_einstellungen_gliederung.png")
        // Verwaltung: Liste, Ändern/Löschen, Neue Vorlage
        frag().findPreference<Preference>("outline_templates_edit")!!.performClick(); idle(200)
        val m = OutlineTitles.last!!
        assertTrue(texts(m.window!!.decorView).contains("Lektion {nr}"))
        shot(m.window!!.decorView, "v32_09_eigene_vorlagen.png")
        m.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        val n = OutlineTitles.last!!
        views(n.window!!.decorView).filterIsInstance<EditText>().first().setText("Teil {nr}")
        n.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        assertEquals(listOf("Lektion {nr}", "Teil {nr}"), OutlineTitles.custom(ctx).map { it.pattern })
    }
}
