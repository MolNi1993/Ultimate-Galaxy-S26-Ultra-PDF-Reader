package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary
import com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.ReflowExtractor
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.Translator
import open.pdfreader.ultimate.ui.MarkTextView
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.TextActions
import open.pdfreader.ultimate.ui.TranslateSheet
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V43: (A) PDFs aus Samsung Notes (.sdocx) – Seiten rufen nur ein Formular auf → eigene Kennung, kein fremder
 * Lesemodus-Zwischenspeicher; (B) Durchstreichungen der PDF im Lesemodus; (C) „Zu KI …“ / „Mit KI teilen“ an
 * ChatGPT, Claude oder Gemini; (D) kein Anhang-Hinweis beim Öffnen; (E) „Übersetzen“ als eigener Knopf.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V43Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }
    private val origTransport = Translator.transport

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putString("default_view", "reflow").commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        DocSession.knownPasswords.clear()
        TextActions.lastIntent = null
        TranslateSheet.last = null
        // FileProvider merkt sich die Pfade statisch – in Robolectric hat jeder Test ein eigenes Datenverzeichnis
        runCatching { androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() } }
        org.robolectric.shadows.ShadowLog.stream = null
    }
    @After fun done() { Translator.transport = origTransport }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun prefs() = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun shared() = assertTrue(waitUntil { TextActions.lastIntent != null })
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()

    private fun open(f: File, pageMode: Boolean = false): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true && a.session!!.reflowReady })
        a.setPageMode(pageMode); idle(300)
        if (!pageMode) assertTrue(waitUntil(30) { a.reader.childCount > 0 })
        return a
    }
    private fun render(a: ReaderActivity) {
        val b = Bitmap.createBitmap(a.pages.width.coerceAtLeast(1), a.pages.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        repeat(4) { a.pages.draw(Canvas(b)); waitUntil(1) { false } }
    }

    /**
     * Wie eine PDF aus Samsung Notes: jede Seite enthält nur „q /Fm1 Do Q“, Text und Hintergrund stecken im Formular.
     * Seitengröße und Seiteninhalt sind bei verschiedenen Notizen gleich – nur das Formular unterscheidet sich.
     */
    private fun notesPdf(name: String, lines: List<String>): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle(600f, 848f)); d.addPage(page)
            val form = PDFormXObject(d).apply {
                bBox = PDRectangle(600f, 848f)
                resources = PDResources().apply { put(COSName.getPDFName("F1"), PDType1Font.HELVETICA) }
            }
            val bos = ByteArrayOutputStream()
            bos.write("BT /F1 14 Tf 40 800 Td 18 TL\n".toByteArray())
            for (l in lines) bos.write("(${l}) Tj T*\n".toByteArray(Charsets.ISO_8859_1))
            bos.write("ET\n".toByteArray())
            form.cosObject.createOutputStream().use { it.write(bos.toByteArray()) }
            PDPageContentStream(d, page).use { cs -> cs.saveGraphicsState(); cs.drawForm(form); cs.restoreGraphicsState() }
            d.save(f)
        }
        return f
    }

    /** Text mit Durchstreichung wie in der PDF von Punkt B: rote Schrift, Linie 5 pt über der Grundlinie (Schrift 12 pt). */
    private fun strikePdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle(380f, 780f)); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                val font = PDType1Font.HELVETICA
                fun w(t: String) = font.getStringWidth(t) / 1000f * 12f
                val a = "Erste Zeile bleibt "; val b = "gestrichen"; val c = " normal."
                cs.beginText(); cs.setFont(font, 12f); cs.newLineAtOffset(30f, 700f); cs.showText(a + b + c); cs.endText()
                // Durchstreichung nur über „gestrichen“
                cs.setStrokingColor(200, 0, 0); cs.setLineWidth(0.8f)
                cs.moveTo(30f + w(a), 705f); cs.lineTo(30f + w(a + b), 705f); cs.stroke()
                // Zweite Zeile: Unterstreichung (unter der Grundlinie) – keine Durchstreichung
                cs.beginText(); cs.setFont(font, 12f); cs.newLineAtOffset(30f, 660f); cs.showText("Unterstrichen ist nicht gestrichen."); cs.endText()
                cs.moveTo(30f, 658f); cs.lineTo(30f + w("Unterstrichen"), 658f); cs.stroke()
                // Dritte Zeile: ganze Zeile gestrichen
                cs.beginText(); cs.setFont(font, 12f); cs.newLineAtOffset(30f, 620f); cs.showText("Ganz durchgestrichen"); cs.endText()
                cs.moveTo(29f, 625f); cs.lineTo(31f + w("Ganz durchgestrichen"), 625f); cs.stroke()
            }
            d.save(f)
        }
        return f
    }

    private fun textPdf(name: String, attach: Boolean = false): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(60f, 760f)
                cs.showText("Der Elferrat marschiert heute ins Rathaus."); cs.endText()
            }
            if (attach) {
                val bytes = "Lösungen: 1a 2c".toByteArray()
                val spec = PDComplexFileSpecification().apply {
                    val ef = PDEmbeddedFile(d, bytes.inputStream()); ef.subtype = "text/plain"; ef.size = bytes.size
                    file = "Loesungen.txt"; fileUnicode = file; embeddedFile = ef; embeddedFileUnicode = ef
                }
                val tree = PDEmbeddedFilesNameTreeNode(); tree.names = mapOf("Loesungen.txt" to spec)
                d.documentCatalog.names = PDDocumentNameDictionary(d.documentCatalog).apply { embeddedFiles = tree }
            }
            d.save(f)
        }
        return f
    }

    // ==================================================================== A: PDF aus .sdocx

    @Test fun formOnlyPagesGetTheirOwnKey() {
        val f1 = notesPdf("V43_Notiz1.pdf", listOf("Erste Notiz", "Einkaufsliste Milch Brot"))
        val f2 = notesPdf("V43_Notiz2.pdf", listOf("Zweite Notiz", "Ganz anderer Text hier"))
        val (k1, old1) = PDDocument.load(f1).use { DocSession.contentKeys(it) }
        val (k2, old2) = PDDocument.load(f2).use { DocSession.contentKeys(it) }
        assertEquals("bisherige Kennung: gleich (das war der Fehler)", old1, old2)
        assertNotEquals("neue Kennung unterscheidet die Notizen", k1, k2)
        assertEquals("stabil", k1, PDDocument.load(f1).use { DocSession.contentKey(it) })
        // gewöhnliche Text-PDFs behalten ihre Kennung (Zwischenspeicher und App-Sicherung bleiben gültig)
        val t = textPdf("V43_Text.pdf")
        val (kt, oldt) = PDDocument.load(t).use { DocSession.contentKeys(it) }
        assertEquals(oldt, kt)

        // Lesemodus: die zweite Notiz zeigt ihren eigenen Text, nicht den zwischengespeicherten der ersten
        val a1 = open(f1)
        assertTrue(a1.session!!.rd.text, a1.session!!.rd.text.contains("Einkaufsliste"))
        a1.finish(); idle(200)
        val a2 = open(f2)
        val txt = a2.session!!.rd.text
        assertTrue(txt, txt.contains("Ganz anderer Text") && !txt.contains("Einkaufsliste"))
    }

    // ==================================================================== B: Durchstreichungen

    @Test fun strikeoutFromPdfLinesShownInReadingMode() {
        val f = strikePdf("V43_Durchgestrichen.pdf")
        val rd = PDDocument.load(f).use { ReflowExtractor(it).extract() }
        val runs = rd.paras.flatMap { it.runs }
        fun struck(word: String): Boolean {
            val o = rd.text.indexOf(word); assertTrue(word, o >= 0)
            return (o until o + word.length).all { i -> runs.any { it.strike && i >= it.start && i < it.end } }
        }
        fun anyStruck(word: String): Boolean {
            val o = rd.text.indexOf(word)
            return (o until o + word.length).any { i -> runs.any { it.strike && i >= it.start && i < it.end } }
        }
        assertTrue(struck("gestrichen normal".substring(0, 10)))
        assertFalse(anyStruck("Erste Zeile"))
        assertFalse(anyStruck(" normal."))
        assertFalse("Unterstreichung ist keine Durchstreichung", anyStruck("Unterstrichen"))
        assertTrue(struck("Ganz durchgestrichen"))
        // Zwischenspeicher: Format mit Durchstreichung
        val bos = ByteArrayOutputStream(); DataOutputStream(bos).use { rd.write(it) }
        val back = ReflowDoc.read(DataInputStream(ByteArrayInputStream(bos.toByteArray())))!!
        assertEquals(runs.map { it.strike }, back.paras.flatMap { it.runs }.map { it.strike })

        // Lesemodus: StrikethroughSpan genau über „gestrichen“
        val a = open(f)
        val s = a.session!!
        val tvs = views(a.reader).filterIsInstance<MarkTextView>().toList()
        val spans = tvs.flatMap { tv -> (tv.text as? Spanned)?.let { sp -> sp.getSpans(0, sp.length, StrikethroughSpan::class.java).map { sp.subSequence(sp.getSpanStart(it), sp.getSpanEnd(it)).toString() } } ?: emptyList() }
        assertTrue("$spans", spans.any { it.trim() == "gestrichen" })
        assertTrue("$spans", spans.any { it.trim() == "Ganz durchgestrichen" })
        assertFalse("$spans", spans.any { it.contains("Unterstrichen") })
        assertTrue(s.rd.paras.any { p -> p.runs.any { it.strike } })
    }

    // ==================================================================== C: KI-Knöpfe

    @Test fun aiButtonsRenamedAndTargetChosenInSettings() {
        // Einstellungen › Einstellungen zum Teilen: Ziel-App je Knopf
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_share")!!.performClick(); idle(300)
        val lt = frag().findPreference<ListPreference>("ai_app_translate")!!
        val lp = frag().findPreference<ListPreference>("ai_app_plain")!!
        assertEquals("„Zu KI mit Übersetzungsbefehl“ geht an", lt.title.toString())
        assertEquals("„Mit KI teilen“ geht an", lp.title.toString())
        assertEquals(listOf("ChatGPT", "Claude", "Gemini"), lt.entries.map { it.toString() })
        assertEquals("ChatGPT", lt.summary.toString())
        assertEquals("Text für „Zu KI mit Übersetzungsbefehl“", frag().findPreference<Preference>("gpt_prompt_translate_edit")!!.title.toString())
        assertEquals("Text für „Mit KI teilen“", frag().findPreference<Preference>("gpt_prompt_plain_edit")!!.title.toString())
        sa.finish(); idle(100)

        val a = open(textPdf("V43_KI.pdf"))
        val pm = androidx.appcompat.widget.PopupMenu(a, a.reader); a.menuInflater.inflate(R.menu.reader, pm.menu)
        assertEquals("Zu KI mit Übersetzungsbefehl", pm.menu.findItem(R.id.action_share_gpt).title)
        assertEquals("Mit KI teilen", pm.menu.findItem(R.id.action_share_gpt_plain).title)

        // Standard: ChatGPT
        assertTrue(a.menuAction(R.id.action_share_gpt))
        shared()
        assertEquals(TextActions.CHATGPT, shadowOf(a).nextStartedActivity.`package`)
        // Übersetzungsknopf → Claude, Teilen-Knopf → Gemini
        prefs().edit().putString("ai_app_translate", "claude").putString("ai_app_plain", "gemini").commit()
        TextActions.lastIntent = null
        assertTrue(a.menuAction(R.id.action_share_gpt))
        shared()
        val tr = shadowOf(a).nextStartedActivity
        assertEquals(TextActions.CLAUDE, tr.`package`)
        assertEquals("com.anthropic.claude", tr.`package`)
        assertEquals(Intent.ACTION_SEND, tr.action); assertEquals("application/pdf", tr.type)
        assertEquals(TextActions.PROMPT_SHARE, tr.getStringExtra(Intent.EXTRA_TEXT))
        TextActions.lastIntent = null
        assertTrue(a.menuAction(R.id.action_share_gpt_plain))
        shared()
        val pl = shadowOf(a).nextStartedActivity
        assertEquals("com.google.android.apps.bard", pl.`package`)
        assertFalse(pl.hasExtra(Intent.EXTRA_TEXT))
        assertEquals(TextActions.AiApp.CLAUDE_APP, TextActions.AiApp.of("claude"))
        assertEquals("unbekannt → ChatGPT", TextActions.AiApp.CHATGPT_APP, TextActions.AiApp.of("xyz"))
        a.finish(); idle(200)
    }

    // ==================================================================== D: kein Anhang-Hinweis

    @Test fun noAttachmentHintByDefault() {
        val f = textPdf("V43_Anhang.pdf", attach = true)
        val a = open(f, pageMode = true)
        val s = a.session!!
        assertTrue(waitUntil(30) { s.attachmentsLoaded != null && s.attachmentsHinted })
        idle(300)
        assertEquals(1, s.attachmentsLoaded!!.size)
        assertFalse(texts(a.window.decorView).any { it.startsWith("Diese PDF enthält") })
        // Einstellung (Ansicht): standardmäßig aus
        assertFalse(prefs().getBoolean("attachments_hint", false))
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_view")!!.performClick(); idle(300)
        val sw = frag().findPreference<androidx.preference.SwitchPreferenceCompat>("attachments_hint")!!
        assertFalse(sw.isChecked)
        assertEquals("Beim Öffnen auf Anhänge hinweisen", sw.title.toString())
        sa.finish(); a.finish(); idle(200)
    }

    // ==================================================================== E: Übersetzen direkt

    @Test fun translateButtonInBothMarkMenus() {
        Translator.transport = { _, _, _ -> """[[["Elfer council","Elferrat",null,null,10]],null,"de"]""" }
        val a = open(textPdf("V43_Uebersetzen.pdf"))
        val s = a.session!!
        val o = s.rd.text.indexOf("Elferrat")
        val m = s.createFromDrag(o, o + 8)!!
        // Lesemodus: eigener Knopf neben Kopieren, nicht mehr unter dem kleinen Pfeil
        a.selection.select(s.marks.first { it.id == m.id }); idle(150)
        val btn = a.selection.popupView.findViewById<View>(R.id.selTranslate)
        assertEquals("Übersetzen", btn.contentDescription)
        val row = btn.parent as ViewGroup
        assertEquals(row.indexOfChild(a.selection.popupView.findViewById(R.id.selCopy)) + 1, row.indexOfChild(btn))
        a.selection.popupView.findViewById<View>(R.id.selMore).performClick(); idle(100)
        val pop = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu()
        val items = (0 until pop.menu.size()).map { pop.menu.getItem(it).title.toString() }
        assertFalse("$items", "Übersetzen" in items)
        pop.dismiss(); idle(50)
        btn.performClick(); idle(100)
        assertTrue(waitUntil(20) { TranslateSheet.last?.translation != null })
        assertEquals("Elfer council", TranslateSheet.last!!.translation)
        TranslateSheet.last!!.dialog.dismiss(); idle(100)
        TranslateSheet.last = null
        a.selection.clear(); idle(50)

        // Seitenansicht: erste Reihe Kopieren, Vorlesen, Suchen, Übersetzen, ⋮
        a.setPageMode(true); idle(300)
        render(a)
        a.selectPageMark(s.marks.first { it.id == m.id }); idle(150)
        val icons = views(a.barPage.content).filter { it is android.widget.ImageView && it.contentDescription != null }.map { it.contentDescription.toString() }.toList()
        assertEquals(listOf("Kopieren", "Vorlesen", "Suchen", "Übersetzen", "Weitere", "Stil", "Notiz", "Typ: Textmarker", "Löschen"), icons)
        val rows = views(a.barPage.content).filterIsInstance<android.widget.LinearLayout>()
            .filter { r -> (0 until r.childCount).any { r.getChildAt(it).contentDescription == "Übersetzen" } }.toList()
        assertTrue((0 until rows.single().childCount).any { rows.single().getChildAt(it).contentDescription == "Kopieren" })
        assertFalse(a.barPage.moreItems.any { it.label == "Übersetzen" })
        views(a.barPage.content).first { it.contentDescription == "Übersetzen" }.performClick(); idle(100)
        assertTrue(waitUntil(20) { TranslateSheet.last?.translation != null })
    }
}
