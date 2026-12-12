package open.pdfreader.ultimate

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDDestinationNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.Redactor
import open.pdfreader.ultimate.core.ReflowExtractor
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.OutlineEditor
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.ShareTexts
import open.pdfreader.ultimate.ui.TextActions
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
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V44: (1a/1b) „Nur KI-Vorlagetext kopieren“ mit eigener Vorlagenverwaltung; (2) „Markierungen als PDF exportieren“
 * unter „Exportieren“; (3) benannte Ziele (LaTeX/hyperref) überstehen das Löschen von Kapiteln samt Seiten;
 * (4) Wortabstände ohne Leerzeichen im Lesemodus; (5) Schwärzen entfernt Text auch nach T*, TD, ' und ".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V44Test {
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
        TextActions.lastIntent = null
        // FileProvider merkt sich die Pfade statisch – in Robolectric hat jeder Test ein eigenes Datenverzeichnis
        runCatching { androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() } }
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
    private fun clickText(root: View, label: String) = views(root).filterIsInstance<TextView>().first { it.text.toString() == label && it.isShown }
        .let { v -> var p: View? = v; while (p != null && !p.isClickable) p = p.parent as? View; (p ?: v).performClick() }.also { idle(160) }
    private fun clickDescription(root: View, label: String) = views(root).first { it.contentDescription?.toString() == label && it.visibility == View.VISIBLE }.performClick().also { idle(160) }
    private fun clip() = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString()

    private fun open(f: File, pageMode: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        a.setPageMode(pageMode); idle(300)
        return a
    }

    private fun textPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(60f, 760f); cs.showText("Ein kurzer Text."); cs.endText()
            }
            d.save(f)
        }
        return f
    }

    // ==================================================================== 1a/1b: Nur KI-Vorlagetext kopieren

    @Test fun copyOnlyButtonAndOwnTemplates() {
        val a = open(textPdf("V44_KI.pdf"))
        // Platz im Menü: direkt unter „Mit KI teilen“
        a.chrome.overflowSheet(); idle(200)
        val sheet = ShadowDialog.getLatestDialog()
        val t = texts(sheet.window!!.decorView)
        val i = t.indexOf("Teilen")
        // V46: „KI-Assistent“ folgt direkt auf „Nur KI-Vorlagetext kopieren“
        assertEquals(listOf("Teilen", "Zu KI mit Übersetzungsbefehl", "Mit KI teilen", "Nur KI-Vorlagetext kopieren", "KI-Assistent", "Exportieren"), t.subList(i, i + 6))
        // Standard: der Übersetzungsbefehl – nur Zwischenablage, keine App, keine Datei
        clickText(sheet.window!!.decorView, "Nur KI-Vorlagetext kopieren"); idle(200)
        assertEquals(TextActions.PROMPT_SHARE, clip())
        assertNull(shadowOf(a).nextStartedActivity)
        assertNull(TextActions.lastIntent)
        assertEquals("KI-Vorlagetext kopiert.", ShadowToast.getTextOfLatestToast())
        // eigener Text
        ShareTexts.setText(ctx, ShareTexts.Target.COPY, "Bitte fasse zusammen.")
        assertTrue(a.menuAction(R.id.action_ai_copy)); idle(100)
        assertEquals("Bitte fasse zusammen.", clip())
        assertNull(shadowOf(a).nextStartedActivity)
        // leerer Text: nichts kopiert, Hinweis
        ShareTexts.setText(ctx, ShareTexts.Target.COPY, "")
        assertFalse(ShareTexts.copyOnly(a))
        assertEquals("Bitte fasse zusammen.", clip())
        assertTrue(ShadowToast.getTextOfLatestToast().startsWith("Kein Vorlagetext festgelegt"))
        // die anderen beiden Knöpfe bleiben unverändert
        assertEquals("", ShareTexts.text(ctx, ShareTexts.Target.PLAIN))
        assertEquals(TextActions.PROMPT_SHARE, ShareTexts.text(ctx, ShareTexts.Target.TRANSLATE))
        a.finish(); idle(100)

        // 1b: eigene Sektion in „Einstellungen zum Teilen“ mit eigener Vorlagenverwaltung
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().remove(ShareTexts.KEY_COPY).commit()
        ShareTexts.saveTemplate(ctx, "Gemeinsam", "für die KI-Knöpfe")
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_share")!!.performClick(); idle(300)
        val cat = frag().findPreference<PreferenceCategory>("cat_ai_copy")!!
        assertEquals("Nur KI-Vorlagetext kopieren", cat.title.toString())
        assertEquals(listOf("gpt_prompt_copy_edit", "gpt_templates_copy_edit", "gpt_copy_info"), (0 until cat.preferenceCount).map { cat.getPreference(it).key })
        assertEquals("Text für „Nur KI-Vorlagetext kopieren“", frag().findPreference<Preference>("gpt_prompt_copy_edit")!!.title.toString())
        assertTrue(frag().findPreference<Preference>("gpt_prompt_copy_edit")!!.summary.toString().endsWith("(Standard)"))
        val tpl = frag().findPreference<Preference>("gpt_templates_copy_edit")!!
        assertEquals("Noch keine Vorlagen", tpl.summary.toString())
        assertEquals("1 Vorlage", frag().findPreference<Preference>("gpt_templates_edit")!!.summary.toString())
        // Verwaltung: eigene Liste
        tpl.performClick(); idle(200)
        val d = ShareTexts.last!!
        assertTrue(texts(d.window!!.decorView).contains("Vorlagen für „Nur KI-Vorlagetext kopieren“"))
        assertTrue(texts(d.window!!.decorView).contains("Noch keine Vorlagen."))
        (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)     // „Neue Vorlage …“
        val nd = ShareTexts.last!!
        views(nd.window!!.decorView).filterIsInstance<android.widget.EditText>().first().setText("Kurzfassung auf Deutsch")
        (nd as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)   // „Weiter …“
        val name = ShareTexts.last!!
        views(name.window!!.decorView).filterIsInstance<android.widget.EditText>().first().setText("Kurz")
        (name as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        assertEquals(listOf("Kurz"), ShareTexts.userTemplates(ctx, ShareTexts.KEY_TEMPLATES_COPY).map { it.name })
        assertEquals("gemeinsame Liste unberührt", listOf("Gemeinsam"), ShareTexts.userTemplates(ctx).map { it.name })
        ShareTexts.last?.dismiss(); idle(100)
        // Text bearbeiten: „Vorlage wählen …“ zeigt nur die eigenen Vorlagen
        frag().findPreference<Preference>("gpt_prompt_copy_edit")!!.performClick(); idle(200)
        val ed = ShareTexts.last!!
        assertTrue(texts(ed.window!!.decorView).any { it.contains("nur in die Zwischenablage kopiert") })
        views(ed.window!!.decorView).filterIsInstance<Button>().first { it.text.toString() == "Vorlage wählen …" }.performClick(); idle(200)
        val ch = ShareTexts.last!!
        val items = texts(ch.window!!.decorView)
        assertTrue(items.contains("Kurz")); assertFalse(items.contains("Gemeinsam"))
        (ch as AlertDialog).listView.let { lv -> lv.performItemClick(lv.getChildAt(0), 0, 0L) }; idle(200)
        (ed as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(200)
        assertEquals("Kurzfassung auf Deutsch", ShareTexts.text(ctx, ShareTexts.Target.COPY))
        assertEquals("1 Vorlage", frag().findPreference<Preference>("gpt_templates_copy_edit")!!.summary.toString())
        sa.finish(); idle(100)
    }

    // ==================================================================== 2: Markierungsexport unter „Exportieren“

    @Test fun marksExportMovedIntoExportMenu() {
        val a = open(textPdf("V44_Export.pdf"))
        val m = androidx.appcompat.widget.PopupMenu(a, a.pages).menu.also { a.menuInflater.inflate(R.menu.reader, it) }
        val top = (0 until m.size()).map { m.getItem(it).title.toString() }
        assertFalse(top.contains("Markierungen als PDF exportieren"))
        val sub = m.findItem(R.id.action_file_menu).subMenu!!
        assertEquals("Markierungen als PDF exportieren", sub.getItem(0).title.toString())
        assertEquals(R.id.action_export, sub.getItem(0).itemId)
        // Blatt „⋮“ › „Exportieren“ › „Markierungen als PDF exportieren“ öffnet den Export
        a.chrome.overflowSheet(); idle(200)
        val sheet = ShadowDialog.getLatestDialog()
        assertFalse(texts(sheet.window!!.decorView).contains("Markierungen als PDF exportieren"))
        clickText(sheet.window!!.decorView, "Exportieren"); idle(200)
        val st = texts(sheet.window!!.decorView)
        assertEquals("Markierungen als PDF exportieren", st[st.indexOf("Identische Kopie") - 1])
        clickText(sheet.window!!.decorView, "Markierungen als PDF exportieren"); idle(300)
        // ohne Markierungen meldet der Export das (= Funktion wurde aufgerufen)
        assertTrue(waitUntil(10) { texts(a.window.decorView).contains("Keine Anmerkungen zum Exportieren.") })
        a.finish(); idle(100)
    }

    // ==================================================================== 3: benannte Ziele

    /** Wie LaTeX/hyperref: Gliederung und Link springen über benannte Ziele („art01.1“ …) aus /Names /Dests. */
    private fun namedPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val pages = List(5) { PDPage(PDRectangle.A4).also(d::addPage) }
            for ((i, p) in pages.withIndex()) PDPageContentStream(d, p).use { cs ->
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 18f); cs.newLineAtOffset(60f, 780f); cs.showText("0${i + 1} Artikel ${i + 1}"); cs.endText()
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, 740f); cs.showText("Text von Artikel ${i + 1} auf Seite ${i + 1}."); cs.endText()
            }
            val tree = PDDestinationNameTreeNode()
            tree.names = pages.withIndex().associate { (i, p) -> "art0${i + 1}.1" to PDPageXYZDestination().apply { page = p; top = 800 } }
            d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { dests = tree }
            val outline = PDDocumentOutline()
            for (i in pages.indices) outline.addLast(PDOutlineItem().apply {
                title = "0${i + 1} Artikel ${i + 1}"
                action = PDActionGoTo().apply { destination = PDNamedDestination("art0${i + 1}.1") }
            })
            d.documentCatalog.documentOutline = outline
            // interner Link auf Seite 2 → Artikel 4 (benannt)
            pages[1].annotations = listOf(PDAnnotationLink().apply {
                rectangle = PDRectangle(60f, 700f, 200f, 20f)
                action = PDActionGoTo().apply { destination = PDNamedDestination("art04.1") }
            })
            d.save(f)
        }
        return f
    }

    @Test fun namedDestinationsSurviveDeletingChapterWithPages() {
        val f = namedPdf("V44_Benannt.pdf")
        val a = open(f)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady })
        assertEquals(listOf(0, 1, 2, 3, 4), PDDocument.load(f).use { PageOps.readOutline(it).map { n -> n.page } })
        // Gliederung bearbeiten › „01 Artikel 1“ › Löschen › „Auch Seiten löschen“
        OutlineEditor.lastDialog = null
        a.v4.outlineEditor()
        assertTrue(waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true && ShadowDialog.getLatestDialog() !is android.app.AlertDialog && ShadowDialog.getLatestDialog() !is AlertDialog })
        val editor = ShadowDialog.getLatestDialog()
        idle(260)
        clickDescription(editor.window!!.decorView, "01 Artikel 1")
        views(editor.window!!.decorView).filterIsInstance<TextView>().first { it.text.toString() == "Löschen" && it.isClickable }.performClick(); idle(160)
        val d = OutlineEditor.lastDialog!!
        views(d.window!!.decorView).filterIsInstance<Button>().first { it.text.toString() == "Auch Seiten löschen" }.performClick(); idle(100)
        assertTrue(waitUntil { s.opened && s.pageBoxes.size == 4 && !editor.isShowing })
        idle(300)
        // Gliederung: alle Punkte haben weiter ein Ziel (nicht ausgegraut)
        assertEquals(listOf("02 Artikel 2", "03 Artikel 3", "04 Artikel 4", "05 Artikel 5"), s.rd.outline.map { it.title })
        assertTrue(s.rd.outline.toString(), s.rd.outline.all { it.page >= 0 })
        PDDocument.load(f).use { doc ->
            assertEquals(4, doc.numberOfPages)
            assertEquals(listOf(0, 1, 2, 3), PageOps.readOutline(doc).map { it.page })
            // der Link auf Seite 1 (vorher 2) führt weiter zu Artikel 4 (jetzt Seite 3)
            val link = doc.getPage(0).annotations.filterIsInstance<PDAnnotationLink>().single()
            val dest = (link.destination ?: (link.action as? PDActionGoTo)?.destination) as PDPageDestination
            assertEquals(2, doc.pages.indexOf(dest.page))
        }
        a.finish(); idle(100)

        // auch ohne Gliederung im Spiel: Seiten löschen über die Seitenübersicht-Logik
        val g = namedPdf("V44_Benannt2.pdf")
        PDDocument.load(g).use { doc ->
            PageOps.apply(doc, listOf(4, 2, 0).map { PageOps.Item(PageOps.Src.Own(it)) })
            val out = File(ctx.cacheDir, "V44_Benannt2_neu.pdf"); doc.save(out)
            PDDocument.load(out).use { r ->
                // Artikel 2 und 4 sind gelöscht → ohne Ziel; 5, 3, 1 → Seiten 0, 1, 2
                assertEquals(listOf(2, -1, 1, -1, 0), PageOps.readOutline(r).map { it.page })
            }
        }
    }

    // ==================================================================== 4: Wortabstände ohne Leerzeichen

    /** Wie die LuaTeX-PDF von Gemini: OpenType-Teilschrift ohne Leerzeichen, Wortabstand nur als Sprung (TJ). */
    private fun gapPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            val font = ctx.assets.open("fonts/LiberationSans-Regular.ttf").use { PDType0Font.load(d, it, true) }
            fun line(y: Float, gap: Float, vararg words: String) {
                PDPageContentStream(d, page, PDPageContentStream.AppendMode.APPEND, true).use { cs ->
                    cs.beginText(); cs.setFont(font, 10.91f); cs.newLineAtOffset(60f, y)
                    val arr = ArrayList<Any>()
                    words.forEachIndexed { i, w -> if (i > 0) arr.add(-gap * 1000f); arr.add(w) }
                    cs.showTextWithPositioning(arr.toTypedArray()); cs.endText()
                }
            }
            line(760f, 0.174f, "Bei", "einer", "nationalen", "Gedenkfeier", "im", "Pariser", "Invalidendom", "rechnete", "Valérie")
            line(745f, 0.211f, "mit", "rassistischem", "Hass", "in", "Frankreich", "ab.", "Pengo", "Bossio", "Wangi", "war", "am", "23.")
            // Kerning bzw. enge Buchstaben bleiben ein Wort
            line(730f, 0.03f, "Wa", "schbär", "fallen")
            d.save(f)
        }
        return f
    }

    @Test fun missingSpacesFromPositionGapsInReadingMode() {
        val f = gapPdf("V44_Abstaende.pdf")
        val plain = PDDocument.load(f).use { PDFTextStripper().getText(it) }
        // Ausgangslage: der bloße Textextraktor übersieht hier Wortabstände
        assertTrue(plain, listOf("nationalenGedenkfeier", "imPariser", "rassistischemHass", "BossioWangi").any { plain.contains(it) })
        val rd = PDDocument.load(f).use { ReflowExtractor(it).extract() }
        val t = rd.text.replace('\n', ' ')
        for (w in listOf("Bei einer nationalen Gedenkfeier im Pariser Invalidendom rechnete Valérie", "mit rassistischem Hass in Frankreich ab. Pengo Bossio Wangi war am 23."))
            assertTrue(t, t.contains(w))
        assertTrue(t, t.contains("Waschbärfallen"))

        // Lesemodus zeigt die Leerzeichen
        val a = open(f, pageMode = false)
        assertTrue(waitUntil { a.session!!.reflowReady && a.reader.childCount > 0 })
        val shown = views(a.reader).filterIsInstance<TextView>().joinToString(" ") { it.text.toString() }
        assertTrue(shown, shown.contains("nationalen Gedenkfeier") && shown.contains("Bossio Wangi"))
        a.finish(); idle(100)
    }

    // ==================================================================== 5: Schwärzen

    /** Inhalt wie aus ReportLab/älteren Programmen: Zeilen mit T*, TD, ' und " (zusammengesetzte Operatoren). */
    private fun composedPdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            page.resources = PDResources().apply { put(COSName.getPDFName("F1"), PDType1Font.HELVETICA) }
            val content = """
                BT /F1 12 Tf 14 TL 72 700 Td (Zeile eins offen) Tj
                T* (Zeile zwei GEHEIMA offen) Tj
                0 -14 TD (Zeile drei GEHEIMB offen) Tj
                (Zeile vier GEHEIMC offen) '
                2 1 (Zeile fuenf GEHEIMD offen) "
                0 0 Tw 0 Tc T* (Zeile sechs offen) Tj ET
                /Span <</ActualText (GEHEIME)>> BDC BT /F1 12 Tf 72 600 Td (GEHEIME) Tj ET EMC
                BT /F1 12 Tf 72 560 Td (Teilweise GEHEIMF bedeckt) Tj ET
            """.trimIndent()
            val st = PDStream(d); st.createOutputStream().use { it.write(content.toByteArray()) }
            page.setContents(st)
            d.save(f)
        }
        return f
    }

    @Test fun redactionRemovesTextAfterComposedOperators() {
        val f = composedPdf("V44_Schwaerzen.pdf")
        val font = PDType1Font.HELVETICA
        fun w(s: String, tc: Float = 0f, tw: Float = 0f) = s.sumOf { (font.getWidth(it.code) / 1000f * 12f + tc + if (it == ' ') tw else 0f).toDouble() }.toFloat()
        // Rechtecke genau über den Wörtern (Grundlinie y, Höhe wie eine Textauswahl)
        fun box(prefix: String, word: String, y: Float, tc: Float = 0f, tw: Float = 0f): FloatArray {
            val x0 = 72f + w(prefix, tc, tw); val x1 = x0 + w(word, tc, tw)
            return floatArrayOf(x0 + 0.5f, y - 2.5f, x1 - 0.5f, y + 9f)
        }
        PDDocument.load(f).use { d ->
            val before = PDFTextStripper().getText(d)
            for (g in listOf("GEHEIMA", "GEHEIMB", "GEHEIMC", "GEHEIMD", "GEHEIME", "GEHEIMF")) assertTrue(before, before.contains(g))
            val rects = listOf(
                box("Zeile zwei ", "GEHEIMA", 686f),
                box("Zeile drei ", "GEHEIMB", 672f),
                box("Zeile vier ", "GEHEIMC", 658f),
                box("Zeile fuenf ", "GEHEIMD", 644f, tc = 1f, tw = 2f),
                box("", "GEHEIME", 600f),
                // nur der untere Teil der Zeile bedeckt (Zeichenmitte liegt außerhalb)
                box("Teilweise ", "GEHEIMF", 560f).also { it[3] = 560f + 2.5f },
            )
            val r = Redactor.apply(d, listOf(Redactor.Area(0, rects)))
            assertEquals(42, r.glyphs)
            val out = File(ctx.cacheDir, "V44_Schwaerzen_neu.pdf"); d.save(out)
            PDDocument.load(out).use { d2 ->
                val after = PDFTextStripper().getText(d2)
                assertFalse(after, after.contains("GEHEIM"))
                for (k in listOf("Zeile eins offen", "Zeile zwei", "offen", "Zeile sechs offen", "Teilweise", "bedeckt")) assertTrue(after, after.contains(k))
                // auch kein Ersatztext (ActualText) und keine Reste im Seiteninhalt
                val raw = d2.getPage(0).contents.readBytes().toString(Charsets.ISO_8859_1)
                assertFalse(raw, raw.contains("GEHEIM"))
                assertFalse(raw, raw.contains("ActualText"))
                // Vorschub erhalten: „offen“ in Zeile 5 steht an der alten Stelle (mit Tc/Tw aus ")
                val offen = ArrayList<Float>()
                object : PDFTextStripper() {
                    override fun writeString(text: String, tps: MutableList<com.tom_roush.pdfbox.text.TextPosition>) {
                        var i = text.indexOf("offen")
                        while (i >= 0) { val tp = tps[i]; if (kotlin.math.abs(tp.yDirAdj - (842f - 644f)) < 1f) offen.add(tp.xDirAdj); i = text.indexOf("offen", i + 1) }
                    }
                }.apply { sortByPosition = true }.getText(d2)
                assertEquals(72f + w("Zeile fuenf GEHEIMD ", 1f, 2f), offen.single(), 0.5f)
            }
        }
    }
}
