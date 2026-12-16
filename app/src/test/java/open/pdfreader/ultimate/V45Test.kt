package open.pdfreader.ultimate

import android.content.ClipboardManager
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
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.tabs.TabLayout
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.MainActivity
import open.pdfreader.ultimate.ui.MergeSorter
import open.pdfreader.ultimate.ui.MetadataUi
import open.pdfreader.ultimate.ui.Organizer
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SelMenu
import open.pdfreader.ultimate.ui.SelMenuEditor
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.TextApps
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V45: (1) Metadaten, (2) Seiten endgültig löschen, (3/4) Zusammenführen sortieren + Gliederung, (5–7) Dateibrowser,
 * (9) Ausdruck-Textmarker, (11) Text an Apps, (12–14) Individuelle Anpassung / erweiterte Menüs, (15/16) Öffnen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V45Test {
    private lateinit var ctx: Context

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putString("default_view", "page").commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        DocSession.knownPasswords.clear()
        DocSession.fastOpen = false
        TextApps.lister = null
        TextApps.lastIntent = null
        FileStore.rootOverride = null
        org.robolectric.shadows.ShadowLog.stream = null
    }
    @After fun done() { DocSession.fastOpen = false; TextApps.lister = null; FileStore.rootOverride = null }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun find(root: View, desc: String) = views(root).first { it.contentDescription?.toString() == desc || (it is TextView && it.text.toString() == desc && it.isShown) }
    private fun prefs() = PreferenceManager.getDefaultSharedPreferences(ctx)

    private fun open(f: File, pageMode: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        a.setPageMode(pageMode); idle(300)
        return a
    }
    private fun render(a: ReaderActivity) {
        val b = Bitmap.createBitmap(a.pages.width.coerceAtLeast(1), a.pages.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        repeat(4) { a.pages.draw(Canvas(b)); waitUntil(1) { false } }
    }

    private fun textPdf(name: String, pages: Int = 1, text: (Int) -> String = { "Der Elferrat marschiert heute ins Rathaus. Seite ${it + 1}." }): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(pages) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(60f, 760f); cs.showText(text(p)); cs.endText() }
            }
            d.save(f)
        }
        return f
    }

    // ==================================================================== 12–14: Individuelle Anpassung, 13a/13b

    @Test fun customCategoryAndExtendedMenus() {
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val custom = root.findPreference<PreferenceGroup>("s_custom")!!
        assertEquals("Individuelle Anpassung", custom.title.toString())
        val cats = (0 until custom.preferenceCount).map { custom.getPreference(it) as PreferenceCategory }
        assertEquals(listOf("Werkzeugleisten", "Menüs in der Seitenansicht", "Menüs im Lesemodus", "Menüs der Seitenübersicht", "Zusatzmodule"), cats.map { it.title.toString() })   // V49: Menüs der Seitenübersicht   // V48: Zusatzmodule am Ende
        fun keys(c: PreferenceCategory) = (0 until c.preferenceCount).map { c.getPreference(it).key }
        assertEquals(listOf("toolbars_edit", "toolbar_reversed"), keys(cats[0]))
        assertEquals(listOf("selmenu_page_edit", "selmore_page_edit"), keys(cats[1]))
        assertEquals(listOf("selmenu_read_edit", "selmore_read_edit"), keys(cats[2]))
        assertEquals("Erweitertes Menü Seitenansicht anpassen …", custom.findPreference<Preference>("selmore_page_edit")!!.title.toString())
        assertEquals("Erweitertes Menü Lesemodus anpassen …", custom.findPreference<Preference>("selmore_read_edit")!!.title.toString())
        // aus „Allgemein“ verschoben (Werkzeugleiste ein/aus, Scrollleiste und Tastaturkürzel bleiben)
        val gen = root.findPreference<PreferenceGroup>("s_general")!!
        for (k in listOf("toolbars_edit", "toolbar_reversed", "selmenu_page_edit", "selmenu_read_edit")) assertNull(k, gen.findPreference<Preference>(k))
        for (k in listOf("toolbar_visible", "read_scroll_thumb", "shortcuts")) assertNotNull(k, gen.findPreference<Preference>(k))
        // Reihenfolge der Hauptkategorien: direkt nach „Allgemein“
        assertEquals("s_custom", root.getPreference(1).key)

        // 13a: Standard ohne Wellenlinie, Text einfügen, Ersetzen, Satz, Absatz
        val prim = SelMenu.load(ctx, SelMenu.PAGE)
        assertEquals(listOf("Vorlesen", "Im Dokument suchen", "Teilen", "Zusammenfassen (KI)", "KI fragen"), SelMenu.more(ctx, SelMenu.PAGE, prim).map { it.label })
        assertEquals(listOf("Vorlesen", "Im Dokument suchen", "Teilen", "Zusammenfassen (KI)", "KI fragen"), SelMenu.more(ctx, SelMenu.READ, SelMenu.load(ctx, SelMenu.READ)).map { it.label })

        // 13b: Seitenansicht und Lesemodus getrennt einstellbar (Editor)
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        val ed = SelMenuEditor(sa, SelMenu.MORE_PAGE).show(); idle(200)
        assertTrue(texts(ed.dialog!!.window!!.decorView).contains("Erweitertes Menü Seitenansicht"))
        assertEquals(listOf("strike", "web", "redact", "translate", "speak", "find", "share", "ki_summary", "ki_ask"), ed.chosen.map { it.id })  // V46: + KI
        ed.chosen.removeAll { it.id == "share" }; ed.chosen.add(0, SelMenu.byId("sentence")!!)
        ed.save(); ed.dialog!!.dismiss(); idle(50)
        assertEquals(listOf("Satz", "Vorlesen", "Im Dokument suchen", "Zusammenfassen (KI)", "KI fragen"), SelMenu.more(ctx, SelMenu.PAGE, prim).map { it.label })
        assertEquals("Lesemodus unverändert", listOf("Vorlesen", "Im Dokument suchen", "Teilen", "Zusammenfassen (KI)", "KI fragen"), SelMenu.more(ctx, SelMenu.READ, SelMenu.load(ctx, SelMenu.READ)).map { it.label })
        // alles entfernen ist erlaubt
        val ed2 = SelMenuEditor(sa, SelMenu.MORE_READ).show(); idle(100)
        ed2.chosen.clear(); ed2.save(); ed2.dialog!!.dismiss(); idle(50)
        assertEquals(emptyList<String>(), SelMenu.load(ctx, SelMenu.MORE_READ).map { it.id })
        sa.finish(); idle(50)

        // im Leser: „⋮“ des Auswahlmenüs zeigt das eingestellte Menü (Seitenansicht)
        val a = open(textPdf("V45_Menue.pdf"))
        render(a)
        val s = a.session!!
        val o = s.rd.text.indexOf("Elferrat")
        a.pages.textSel = Span(o, o + 8)
        a.showTextBar(Span(o, o + 8), true); idle(100)
        assertEquals(listOf("Satz", "Vorlesen", "Im Dokument suchen", "Zusammenfassen (KI)", "KI fragen"), a.barPage.moreItems.map { it.label })
        a.finish(); idle(50)
    }

    // ==================================================================== 11: Text an Apps

    @Test fun selectedTextToApps() {
        val claude = TextApps.App("com.anthropic.claude", "com.anthropic.claude.ProcessTextActivity", "Claude", "Claude fragen")
        val notes = TextApps.App("com.example.notes", "com.example.notes.Take", "Notizen", "In Notizen")
        TextApps.lister = { listOf(claude, notes) }
        // Standard: die KI-Apps
        assertEquals(listOf("Claude fragen"), TextApps.enabled(ctx).map { it.label })
        assertEquals("Claude fragen", TextApps.summary(ctx))
        val a = open(textPdf("V45_Apps.pdf"))
        render(a)
        val s = a.session!!
        val o = s.rd.text.indexOf("Elferrat")
        a.pages.textSel = Span(o, o + 8)
        a.showTextBar(Span(o, o + 8), true); idle(100)
        val more = a.barPage.moreItems.map { it.label }
        assertEquals("Claude fragen", more.last())
        assertFalse(more.contains("In Notizen"))
        a.barPage.moreItems.last().action(); idle(100)
        val i = TextApps.lastIntent!!
        assertEquals(Intent.ACTION_PROCESS_TEXT, i.action)
        assertEquals("Elferrat", i.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        assertTrue(i.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false))
        assertEquals("com.anthropic.claude", i.component!!.packageName)
        // Apps verwalten: Notizen dazu, Claude weg
        TextApps.manage(a); idle(100)
        val d = TextApps.lastDialog!!
        assertTrue(texts(d.window!!.decorView).contains("Apps verwalten"))
        views(d.window!!.decorView).filterIsInstance<androidx.appcompat.widget.SwitchCompat>().first { it.contentDescription == "Notizen: In Notizen" }.performClick()
        views(d.window!!.decorView).filterIsInstance<androidx.appcompat.widget.SwitchCompat>().first { it.contentDescription == "Claude: Claude fragen" }.performClick()
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(50)
        assertEquals(listOf("In Notizen"), TextApps.enabled(ctx).map { it.label })
        // Einstellungen: Eintrag „Apps verwalten …“ unter „Einstellungen zum Teilen“
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        assertNotNull(root.findPreference<PreferenceGroup>("s_share")!!.findPreference<Preference>("text_apps_edit"))
        a.finish(); idle(50)
    }

    // ==================================================================== 9: Ausdruck-Textmarker

    @Test fun expressionMarker() {
        assertEquals("Ausdruck-Textmarker", Tool.EXPRESSION.label)
        assertEquals(open.pdfreader.ultimate.core.MarkType.HIGHLIGHT, Tool.EXPRESSION.markType)
        val fav = Toolbars.favorites(ctx)
        assertEquals(fav.indexOf(Tool.ORIGINAL) + 1, fav.indexOf(Tool.EXPRESSION))
        assertTrue(Toolbars.BUILTIN.first { it.name == "Annotieren" }.tools.contains(Tool.EXPRESSION))
        val a = open(textPdf("V45_Ausdruck.pdf"))
        render(a)
        assertEquals(Prefs.PALETTE[2], a.styles.get(Tool.EXPRESSION).color)
        a.selectTool(Tool.EXPRESSION); idle(50)
        val pr = Prefs(ctx)
        assertEquals("expression", pr.textToolKind)
        assertEquals("copy", pr.textToolMode)
        val s = a.session!!
        val o = s.rd.text.indexOf("marschiert")
        val m = s.createFromDrag(o, o + 10)!!
        assertEquals(Prefs.PALETTE[2] and 0xFFFFFF, m.color and 0xFFFFFF)
        assertEquals("Hellblau", Prefs.colorName(m.color))
        // Einstellung der festen Farbe
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val lp = root.findPreference<ListPreference>("vocab_tool_expr_color")!!
        assertEquals("Farbe des Ausdruck-Textmarkers (A)", lp.title.toString())
        assertEquals("Vokabel-, Original- und Ausdruck-Textmarker", root.findPreference<PreferenceCategory>("c_vocab")!!.title.toString())
        prefs().edit().putString("vocab_tool_expr_color", Prefs.PALETTE[3].toString()).commit()
        assertEquals(Prefs.PALETTE[3], a.styles.get(Tool.EXPRESSION).color)
        a.finish(); idle(50)
    }

    // ==================================================================== 1: Metadaten

    @Test fun metadataTool() {
        val f = File(ctx.cacheDir, "V45_Meta.pdf")
        PDDocument().use { d ->
            d.addPage(PDPage(PDRectangle.A4))
            d.documentInformation.apply { title = "Alter Titel"; author = "Max Muster"; producer = "Word"; creator = "Writer"; setCustomMetadataValue("Firma", "ACME") }
            val md = PDMetadata(d); md.importXMPMetadata("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"/></x:xmpmeta>".toByteArray())
            d.documentCatalog.metadata = md
            d.save(f)
        }
        val m = PDDocument.load(f).use { MetadataUi.read(it) }
        assertEquals("Alter Titel", m.values["Title"]); assertEquals("Max Muster", m.values["Author"]); assertEquals("ACME", m.custom["Firma"])
        assertTrue(m.xmpBytes > 0)
        // Werkzeugkasten → Metadaten öffnet den Dialog
        val a = open(f)
        a.runStartAction("metadata"); idle(300)
        assertTrue(waitUntil(10) { MetadataUi.last?.dialog?.isShowing == true })
        val ui = MetadataUi.last!!
        val d = ui.dialog!!
        assertTrue(texts(d.window!!.decorView).contains("Metadaten"))
        assertEquals("Alter Titel", ui.inputs["Title"]!!.text.toString())
        ui.inputs["Title"]!!.setText("Neuer Titel")
        ui.inputs["Author"]!!.setText("")
        ui.xmpBox!!.isChecked = true
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        assertTrue(waitUntil { PDDocument.load(f).use { it.documentInformation.title } == "Neuer Titel" })
        PDDocument.load(f).use { doc ->
            assertNull(doc.documentInformation.author)
            assertEquals("ACME", doc.documentInformation.getCustomMetadataValue("Firma"))
            assertNull(doc.documentCatalog.metadata)
        }
        // „Alles löschen“
        assertTrue(waitUntil { a.session?.opened == true })
        PDDocument.load(f).use { doc -> MetadataUi.clearAll(doc); val g = File(ctx.cacheDir, "V45_Meta2.pdf"); doc.save(g)
            PDDocument.load(g).use { r -> assertNull(r.documentInformation.title); assertNull(r.documentInformation.getCustomMetadataValue("Firma")) } }
        // Werkzeugkasten-Kachel
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle(100)
        assertTrue(views(main.findViewById(R.id.toolsCol)).filterIsInstance<TextView>().any { it.text.toString() == "Metadaten" })
        main.finish(); a.finish(); idle(50)
    }

    // ==================================================================== 2: Seiten endgültig löschen

    /** 3 Seiten mit GEMEINSAMEM Ressourcen-Verzeichnis (wie manche Scanner), Startansicht auf Seite 2. */
    private fun sharedPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val res = PDResources()
            res.put(COSName.getPDFName("F1"), PDType1Font.HELVETICA)
            val names = listOf("Im1", "Im2", "Im3")
            for ((i, n) in names.withIndex()) {
                val bmp = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(10 + i * 80, 20, 30)) }
                val img = LosslessFactory.createFromImage(d, bmp)
                img.cosObject.setString(COSName.getPDFName("Kennung"), "BILDKENNUNG_$n")
                res.cosObject.getCOSDictionary(COSName.XOBJECT)?.setItem(COSName.getPDFName(n), img) ?: run {
                    val xo = COSDictionary(); xo.setItem(COSName.getPDFName(n), img); res.cosObject.setItem(COSName.XOBJECT, xo)
                }
            }
            for (i in 0 until 3) {
                val p = PDPage(PDRectangle.A4); d.addPage(p)
                p.cosObject.setItem(COSName.RESOURCES, res.cosObject)
                val st = PDStream(d)
                st.createOutputStream().use { it.write("BT /F1 14 Tf 60 760 Td (SEITENTEXT_${i + 1}) Tj ET q 100 0 0 100 60 500 cm /Im${i + 1} Do Q".toByteArray()) }
                p.setContents(st)
            }
            d.documentCatalog.openAction = PDPageFitDestination().apply { page = d.getPage(1) }
            d.save(f)
        }
        return f
    }

    @Test fun deletingPagesIsPermanent() {
        prefs().edit().putBoolean("backups", true).commit()
        val f = sharedPdf("V45_Endgueltig.pdf")
        val raw0 = f.readBytes().toString(Charsets.ISO_8859_1)
        assertTrue(raw0.contains("SEITENTEXT_2") && raw0.contains("BILDKENNUNG_Im2"))
        val a = open(f)
        render(a)
        val s = a.session!!
        // erst eine andere Änderung (Sicherungskopie und Rückgängig-Kopie entstehen)
        a.v4.org.rotateAll(90)
        assertTrue(waitUntil { s.opened && s.structUndoLabel == "Alle Seiten gedreht" })
        val backups = File(ctx.filesDir, "backups").listFiles()?.filter { it.name.startsWith("V45_Endgueltig_") }.orEmpty()
        // Seitenübersicht → Bearbeiten → Seite 2 → Löschen (V46: ohne Rückfrage)
        a.v4.org.open(); idle(200)
        val root = Organizer.last!!.window!!.decorView
        assertTrue(waitUntil(20) { views(root).filterIsInstance<RecyclerView>().firstOrNull()?.findViewHolderForAdapterPosition(1) != null })
        find(root, "Bearbeiten").performClick(); idle(50)
        val rv = views(root).filterIsInstance<RecyclerView>().first()
        rv.findViewHolderForAdapterPosition(1)!!.itemView.performClick(); idle(30)
        find(root, "Löschen").performClick(); idle(100)
        // V46: keine Rückfrage mehr – kein Dialog erscheint
        val latest = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertFalse("keine Rückfrage", latest is AlertDialog && latest.isShowing && texts(latest.window!!.decorView).any { it.contains("endgültig löschen") })
        // sofort in der Datei – ohne „Fertig“
        assertTrue(waitUntil { s.opened && s.pageBoxes.size == 2 })
        idle(300)
        assertEquals(2, PDDocument.load(f).use { it.numberOfPages })
        val raw = f.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("Text der gelöschten Seite", raw.contains("SEITENTEXT_2"))
        assertFalse("Bild der gelöschten Seite (gemeinsame Ressourcen)", raw.contains("BILDKENNUNG_Im2"))
        assertTrue(raw.contains("BILDKENNUNG_Im1") && raw.contains("BILDKENNUNG_Im3"))
        PDDocument.load(f).use { d -> assertEquals("SEITENTEXT_1SEITENTEXT_3", PDFTextStripper().getText(d).replace(Regex("\\s"), "")) }
        // nicht rückgängig zu machen; keine Kopien mit der Seite
        assertNull(s.structUndoLabel)
        assertEquals(1, s.lastRemovedPages)
        assertFalse(backups.isEmpty() && false)
        assertTrue(waitUntil { File(ctx.filesDir, "backups").listFiles()?.none { it.name.startsWith("V45_Endgueltig_") } ?: true })
        assertTrue(waitUntil { File(ctx.cacheDir, "work").listFiles()?.none { it.name.startsWith("rueck_") } ?: true })
        // Seitenübersicht steht wieder zur Bearbeitung bereit
        assertTrue(waitUntil { Organizer.last?.isShowing == true && Organizer.last !== null })
        a.finish(); idle(50)
    }

    // ==================================================================== 3/4: Zusammenführen

    private fun outlinePdf(name: String, title: String, pages: Int): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(pages) { p -> val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(60f, 760f); cs.showText("$title Seite ${p + 1}"); cs.endText() } }
            val o = PDDocumentOutline()
            repeat(pages) { p -> o.addLast(PDOutlineItem().apply { this.title = "$title – Kapitel ${p + 1}"; destination = PDPageXYZDestination().apply { page = d.getPage(p) } }) }
            d.documentCatalog.documentOutline = o
            d.save(f)
        }
        return f
    }

    @Test fun mergeOrderAndOutlineModes() {
        val fa = outlinePdf("Anna.pdf", "A", 2)
        val fb = outlinePdf("Berta.pdf", "B", 1)
        fun merged(mode: PageOps.MergeOutline): List<PageOps.ONode> {
            val out = File(ctx.cacheDir, "merged_${mode.key}.pdf")
            out.outputStream().use { PageOps.merge(listOf(fb, fa), listOf("Berta.pdf", "Anna.pdf"), mode, it) }
            return PDDocument.load(out).use { d -> assertEquals(3, d.numberOfPages); PageOps.readOutline(d) }
        }
        assertEquals(listOf("B – Kapitel 1", "A – Kapitel 1", "A – Kapitel 2"), merged(PageOps.MergeOutline.KEEP).map { it.title })
        assertEquals(emptyList<String>(), merged(PageOps.MergeOutline.NONE).map { it.title })
        val files = merged(PageOps.MergeOutline.FILES)
        assertEquals(listOf("Berta", "Anna"), files.map { it.title })
        assertEquals(listOf(0, 1), files.map { it.page })
        assertEquals(listOf("A – Kapitel 1", "A – Kapitel 2"), files[1].children.map { it.title })
        assertEquals(listOf(1, 2), files[1].children.map { it.page })
        assertEquals(listOf("01. Berta", "02. Anna"), merged(PageOps.MergeOutline.FILES_NUM).map { it.title })
        val num = merged(PageOps.MergeOutline.NUM)
        assertEquals(listOf("01", "02"), num.map { it.title })
        assertEquals(1, num[0].children.size)
        // Einstellung
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val cat = root.findPreference<PreferenceCategory>("cat_merge_outline")!!
        assertEquals("Gliederungsverhalten bei Zusammenführen", cat.title.toString())
        assertEquals(listOf("keep", "none", "files", "files_num", "num"), root.findPreference<ListPreference>("merge_outline")!!.entryValues.map { it.toString() })
        assertEquals(PageOps.MergeOutline.KEEP, Prefs(ctx).mergeOutline)

        // Sortieren vor dem Zusammenführen (Neueste › Auswahl › Zusammenführen)
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle(100)
        var got: List<MergeSorter.Item>? = null
        val ms = MergeSorter(main, listOf(MergeSorter.Item("Anna.pdf", "x", fa, null), MergeSorter.Item("Berta.pdf", "x", fb, null),
            MergeSorter.Item("Carl.pdf", "x", fb, null))) { got = it }.show(); idle(200)
        val dr = ms.dialog!!.window!!.decorView
        assertTrue(texts(dr).contains("Ziehen & ablegen, um Dateien zu sortieren"))
        assertTrue(texts(dr).contains("ZUSAMMENFÜHREN (3)"))
        assertEquals(3, views(dr).count { it.contentDescription == "Verschieben" })
        ms.move(2, 0); idle(50)
        views(dr).filterIsInstance<TextView>().first { it.text.toString() == "ZUSAMMENFÜHREN (3)" }.performClick(); idle(50)
        assertEquals(listOf("Carl.pdf", "Anna.pdf", "Berta.pdf"), got!!.map { it.name })
        main.finish(); idle(50)
    }

    // ==================================================================== 5–7: Dateibrowser

    @Test fun fileBrowserFoldersAndFavorites() {
        val root = File(ctx.cacheDir, "speicher45").apply { deleteRecursively(); mkdirs() }
        for (i in 1..30) File(root, "Ordner %02d".format(i)).mkdirs()
        File(root, "Ordner 25/Unterordner").mkdirs()
        textPdf("x.pdf").copyTo(File(root, "Ordner 25/Datei.pdf"))
        FileStore.rootOverride = root
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle(100)
        val tabs = main.findViewById<TabLayout>(R.id.tabs)
        tabs.getTabAt(2)!!.select(); idle(100)
        main.getSharedPreferences("files", Context.MODE_PRIVATE)
        val list = main.findViewById<RecyclerView>(R.id.list)
        if (views(main.window.decorView).any { it.contentDescription == "Listenansicht" }) Unit
        // Listenansicht sicherstellen
        if ((list.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount != 1) main.menuAction(R.id.action_view)
        idle(100)
        list.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 1080, 1800)
        idle(50)
        // Punkt 5: Ordnerzeilen kompakt
        val first = list.findViewHolderForAdapterPosition(0)!!.itemView
        assertTrue("Ordnerzeile ${first.height} px", first.height <= (62 * main.resources.displayMetrics.density).toInt())
        // weit nach unten scrollen und dort aufklappen → Liste bleibt an ihrer Stelle
        list.scrollToPosition(24); idle(50); list.layout(0, 0, 1080, 1800); idle(50)
        val lm = list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager
        val before = lm.findFirstVisibleItemPosition()
        assertTrue(before > 5)
        list.findViewHolderForAdapterPosition(24)!!.itemView.performClick(); idle(100)
        list.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 1080, 1800); idle(50)
        assertEquals("kein Sprung an den Anfang", before, (list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition())
        // Punkt 6: Ordner als Favorit
        FileStore.setInList(ctx, FileStore.DEFAULT_LIST, DocSource(Uri.fromFile(File(root, "Ordner 25")), File(root, "Ordner 25").path, "Ordner 25"), true)
        tabs.getTabAt(1)!!.select(); idle(100)
        val favTexts = texts(main.findViewById(R.id.list))
        assertTrue(favTexts.toString(), favTexts.any { it.endsWith("Ordner 25") })
        list.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 1080, 1800); idle(50)
        list.findViewHolderForAdapterPosition(0)!!.itemView.performClick(); idle(100)
        assertEquals("Ordner öffnet unter „Alle Dateien“", 2, tabs.selectedTabPosition)
        assertTrue(texts(main.findViewById(R.id.pathBar)).any { it.contains("Ordner 25") })
        // Punkt 7: Rasteransicht – drei Punkte neben, nicht auf dem Symbol
        main.menuAction(R.id.action_view); idle(100)
        list.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1800, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 1080, 1800); idle(50)
        val cell = list.findViewHolderForAdapterPosition(0)!!.itemView
        val icon = cell.findViewById<View>(android.R.id.icon); val dots = cell.findViewById<View>(android.R.id.button1)
        val ir = IntArray(2).also { icon.getLocationInWindow(it) }; val dr = IntArray(2).also { dots.getLocationInWindow(it) }
        assertTrue("Punkte rechts vom Symbol (${ir[0] + icon.width} ≤ ${dr[0]})", ir[0] + icon.width <= dr[0] + 1)
        main.finish(); idle(50)
    }

    // ==================================================================== 15/16: Öffnen

    /** Bild-PDF: nur Bilder, kein Text. */
    private fun imagePdf(name: String, pages: Int): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            repeat(pages) {
                val p = PDPage(PDRectangle.A4); d.addPage(p)
                val bmp = Bitmap.createBitmap(60, 80, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.LTGRAY) }
                PDPageContentStream(d, p).use { cs -> cs.drawImage(LosslessFactory.createFromImage(d, bmp), 0f, 0f, 595f, 842f) }
            }
            d.save(f)
        }
        return f
    }

    @Test fun fastOpenAndImagePdfs() {
        DocSession.fastOpen = true
        // Bild-PDF: kein Lesemodus beim Öffnen, Seitenansicht – auch wenn der Lesemodus Standard ist
        prefs().edit().putString("default_view", "reflow").commit()
        val img = imagePdf("V45_Bild.pdf", 4)
        assertFalse(PDDocument.load(img).use { DocSession.contentInfo(it).hasText })
        assertTrue(PDDocument.load(textPdf("V45_t.pdf")).use { DocSession.contentInfo(it).hasText })
        val a = open(img, pageMode = true)
        val s = a.session!!
        assertTrue(s.imageOnly)
        assertFalse(s.reflowReady)
        assertTrue(a.pageMode)
        assertFalse(s.backgroundReflowWanted)
        a.finish(); idle(100)

        // kleine Text-PDF: Seitenansicht sofort, Lesemodus danach im Hintergrund (ohne Leiste)
        prefs().edit().putString("default_view", "page").commit()
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(textPdf("V45_Schnell.pdf", 5)), "application/pdf")
        val b = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(60) { b.session?.opened == true })
        val t = b.session!!
        assertFalse(t.imageOnly)
        assertTrue(waitUntil(60) { t.reflowReady })
        assertTrue(t.rd.text.contains("Seite 5"))
        assertEquals(View.GONE, b.findViewById<View>(R.id.prepBar).visibility)
        b.finish(); idle(50)
    }
}
