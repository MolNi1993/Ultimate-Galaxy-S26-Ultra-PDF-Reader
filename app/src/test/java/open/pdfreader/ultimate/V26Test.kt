package open.pdfreader.ultimate

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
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
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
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
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.OutlineEditor
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.ShareTexts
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
 * V26: (1) keine mitgelieferten Textvorlagen mehr (PDF 1); (2) Gliederung bearbeiten › Löschen: „Auch Seiten löschen“
 * und „Kapitel exportieren und löschen“ (PDF 2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V26Test {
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
    private fun pageText(f: File, page: Int) = PDDocument.load(f).use { d -> PDFTextStripper().apply { startPage = page + 1; endPage = page + 1 }.getText(d).trim() }

    // ==================================================================== Punkt 1

    @Test fun noBuiltInTemplates() {
        assertTrue(ShareTexts.BUILT_IN.isEmpty())
        assertTrue(ShareTexts.templates(ctx).isEmpty())
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_share")!!.performClick(); idle(300)
        assertEquals("Noch keine Vorlagen", frag().findPreference<Preference>("gpt_templates_edit")!!.summary.toString())
        frag().findPreference<Preference>("gpt_templates_edit")!!.performClick(); idle(200)
        val d = ShareTexts.last!!
        val t = texts(d.window!!.decorView)
        assertTrue(t.contains("Noch keine Vorlagen."))
        assertFalse(t.any { it.contains("mitgeliefert") || it.startsWith("Übersetzungsbefehl") || it.startsWith("Färbe-Auftrag") })
        shot(d.window!!.decorView, "v26_01_vorlagen_leer.png")
        d.dismiss(); idle(50)
        // eigene Vorlagen funktionieren weiter
        ShareTexts.saveTemplate(ctx, "Meine", "Text")
        assertEquals(listOf("Meine"), ShareTexts.templates(ctx).map { it.name })
        // „Standard“ im Editor stellt weiterhin den Übersetzungsbefehl her (keine Vorlage)
        assertEquals(open.pdfreader.ultimate.ui.TextActions.PROMPT_SHARE, ShareTexts.Target.TRANSLATE.default)
    }

    // ==================================================================== Punkt 2

    /** Sechs Seiten, Gliederung: A (S. 1) › A.1 (S. 2, endet oben auf S. 3), B (Mitte S. 3), C (S. 5–6). */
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
            write(4, listOf(Triple("08. Sassenheim: Kapitel C", 780f, true)) + body("C", 4, 745f, 20))
            write(5, body("C", 5, 780f, 20))
            val outline = PDDocumentOutline()
            fun item(title: String, p: Int, top: Int) = PDOutlineItem().apply { this.title = title; destination = PDPageXYZDestination().apply { page = pages[p]; this.top = top } }
            val a = item("Kapitel A", 0, 805); outline.addLast(a); a.addLast(item("Abschnitt A.1", 1, 805))
            outline.addLast(item("Kapitel B", 2, 625)); outline.addLast(item("08. Sassenheim: Kapitel C", 4, 805))
            d.documentCatalog.documentOutline = outline
            d.save(f)
        }
        return f
    }
    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil { a.session?.opened == true })
        a.setPageMode(true); idle(300)
        return a
    }
    /** Editor öffnen, Punkt auswählen, „Löschen“ tippen → Lösch-Dialog. */
    private fun deleteDialog(a: ReaderActivity, vararg titles: String, expand: String? = null): Pair<android.app.Dialog, AlertDialog> {
        OutlineEditor.lastDialog = null
        a.v4.outlineEditor()
        assertTrue(waitUntil { ShadowDialog.getLatestDialog()?.isShowing == true && ShadowDialog.getLatestDialog() !is AlertDialog })
        val editor = ShadowDialog.getLatestDialog()
        val root = editor.window!!.decorView
        idle(260)
        expand?.let { clickDescription(root, it) }
        titles.forEach { clickDescription(root, it) }
        clickText(root, "Löschen")
        return editor to OutlineEditor.lastDialog!!
    }
    private fun button(d: AlertDialog, label: String) = views(d.window!!.decorView).filterIsInstance<Button>().first { it.text.toString() == label }

    @Test fun deleteOutlineEntryAlsoDeletesItsPages() {
        val f = chapterPdf("V26_Seiten.pdf")
        val oldB = pageText(f, 2)
        val a = open(f)
        val s = a.session!!
        a.pages.goToPage(3); idle(100)
        val (editor, d) = deleteDialog(a, "Kapitel A")
        val root = d.window!!.decorView
        val msg = texts(root).joinToString("\n")
        assertTrue(msg, msg.contains("Ausgewählte Gliederungspunkte und ihre Unterpunkte löschen?"))
        assertTrue(msg, msg.contains("Zugeordnete Seiten: 1–2 (2 Seiten)."))
        assertTrue(msg, msg.contains("Seite 3 bleibt beim Löschen erhalten"))
        // PDF 2: zwei neue Knöpfe zwischen Text und „Abbrechen · Löschen“
        assertEquals("Abbrechen", d.getButton(DialogInterface.BUTTON_NEGATIVE).text.toString())
        assertEquals("Löschen", d.getButton(DialogInterface.BUTTON_POSITIVE).text.toString())
        assertTrue(button(d, "Auch Seiten löschen").isEnabled)
        assertTrue(button(d, "Kapitel exportieren und löschen").isEnabled)
        shot(root, "v26_02_eintrag_loeschen_dialog.png")

        button(d, "Auch Seiten löschen").performClick(); idle(100)
        assertTrue(waitUntil { s.opened && s.pageBoxes.size == 4 && !editor.isShowing })
        idle(300)
        assertEquals(listOf("Kapitel B", "08. Sassenheim: Kapitel C"), s.rd.outline.map { it.title })
        PDDocument.load(f).use { doc ->
            assertEquals(4, doc.numberOfPages)
            assertEquals(listOf("Kapitel B", "08. Sassenheim: Kapitel C"), PageOps.readOutline(doc).map { it.title })
        }
        assertEquals("geteilte Seite (Ende A.1, Anfang B) bleibt", oldB, pageText(f, 0))
        assertEquals("weiter dort, wo das Kapitel stand", 0, a.currentPage())
        shot(a.window.decorView, "v26_03_nach_loeschen.png")
    }

    @Test fun exportChapterThenDelete() {
        val f = chapterPdf("V26_Export.pdf")
        val oldC1 = pageText(f, 4); val oldC2 = pageText(f, 5)
        val a = open(f)
        val s = a.session!!
        val (editor, d) = deleteDialog(a, "08. Sassenheim: Kapitel C")
        assertTrue(texts(d.window!!.decorView).joinToString().contains("Zugeordnete Seiten: 5–6 (2 Seiten)."))
        button(d, "Kapitel exportieren und löschen").performClick(); idle(100)
        // Dateiname = Kapitelname (unerlaubtes „:“ ersetzt)
        val req = shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, req.intent.action)
        assertEquals("08. Sassenheim_ Kapitel C.pdf", req.intent.getStringExtra(Intent.EXTRA_TITLE))
        val target = File(ctx.cacheDir, "Kapitel_C_export.pdf")
        shadowOf(a).receiveResult(req.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))
        assertTrue(waitUntil { s.opened && s.pageBoxes.size == 4 && !editor.isShowing })
        idle(300)
        // neue Datei: genau die Kapitelseiten, Gliederung nur mit dem Kapitel
        PDDocument.load(target).use { doc ->
            assertEquals(2, doc.numberOfPages)
            assertEquals(listOf("08. Sassenheim: Kapitel C"), PageOps.readOutline(doc).map { it.title })
            assertEquals(0, PageOps.readOutline(doc).single().page)
            assertEquals("08. Sassenheim: Kapitel C", doc.documentInformation.title)
        }
        assertEquals(oldC1, pageText(target, 0)); assertEquals(oldC2, pageText(target, 1))
        // Original: Kapitel und seine Seiten entfernt
        PDDocument.load(f).use { doc ->
            assertEquals(4, doc.numberOfPages)
            assertEquals(listOf("Kapitel A", "Kapitel B"), PageOps.readOutline(doc).map { it.title })
        }
        assertEquals(listOf("Kapitel A", "Abschnitt A.1", "Kapitel B"), s.rd.outline.map { it.title })
        // in „Bearbeitete Dateien“ eingetragen
        assertTrue(open.pdfreader.ultimate.io.FileStore.processed(ctx).any { it.source.name == target.name && it.label == "Kapitel exportiert" })
    }

    @Test fun exportIncludesSharedPageAndCancelKeepsEverything() {
        val f = chapterPdf("V26_Geteilt.pdf")
        val a = open(f)
        val s = a.session!!
        // Kapitel B beginnt mitten auf S. 3: Export S. 3–4, gelöscht wird nur S. 4
        val (editor, d) = deleteDialog(a, "Kapitel B")
        val msg = texts(d.window!!.decorView).joinToString("\n")
        assertTrue(msg, msg.contains("Zugeordnete Seiten: 4 (1 Seite)."))
        assertTrue(msg, msg.contains("beim Export ist sie dabei"))
        button(d, "Kapitel exportieren und löschen").performClick(); idle(100)
        val req = shadowOf(a).nextStartedActivityForResult
        // Abbrechen im Dateidialog → nichts gelöscht, Editor bleibt offen
        shadowOf(a).receiveResult(req.intent, Activity.RESULT_CANCELED, null); idle(300)
        assertEquals(6, s.pageBoxes.size)
        assertTrue(editor.isShowing)
        PDDocument.load(f).use { assertEquals(6, it.numberOfPages) }
        editor.dismiss(); idle(100)

        // Export einzeln geprüft (gleiche Funktion wie im Dialog)
        val src = File(ctx.cacheDir, "V26_src.pdf"); f.copyTo(src, overwrite = true)
        val node = PDDocument.load(src).use { PageOps.readOutline(it) }[1]
        val outF = File(ctx.cacheDir, "Kapitel B.pdf")
        outF.outputStream().use { OutlineEditor.exportChapter(src, node, listOf(2, 3), it) }
        PDDocument.load(outF).use { doc ->
            assertEquals(2, doc.numberOfPages)
            assertEquals(listOf("Kapitel B"), PageOps.readOutline(doc).map { it.title })
        }
        assertTrue(pageText(outF, 0).contains("Kapitel B"))
    }

    @Test fun pageButtonsDisabledWithoutWholePages() {
        val f = chapterPdf("V26_Ohne.pdf")
        val a = open(f)
        // A.1 endet auf der geteilten S. 3 – zugeordnet ist ganz nur S. 2; „Abschnitt A.1“ ist Unterpunkt
        val (editor, d) = deleteDialog(a, "Abschnitt A.1", expand = "Kapitel A ausklappen")
        assertTrue(texts(d.window!!.decorView).joinToString().contains("Zugeordnete Seiten: 2 (1 Seite)."))
        d.dismiss(); idle(50)
        editor.dismiss(); idle(100)
        // alle Kapitel gewählt → alle Seiten → nicht erlaubt
        val (editor2, d2) = deleteDialog(a, "Kapitel A", "Kapitel B", "08. Sassenheim: Kapitel C")
        assertTrue(texts(d2.window!!.decorView).joinToString().contains("mindestens eine Seite muss bleiben"))
        assertFalse(button(d2, "Auch Seiten löschen").isEnabled)
        assertFalse(button(d2, "Kapitel exportieren und löschen").isEnabled)
        // normales „Löschen“ (nur Gliederung) bleibt wie bisher
        d2.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle(200)
        assertTrue(editor2.isShowing)
        assertEquals(6, a.session!!.pageBoxes.size)
        editor2.dismiss()
    }
}
