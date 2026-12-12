package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.AutoOutline
import open.pdfreader.ultimate.core.KiText
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.ReflowExtractor
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.KiClient
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.Organizer
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SelMenu
import open.pdfreader.ultimate.ui.TextApps
import org.json.JSONObject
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
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V46: (1) Seiten löschen ohne Rückfrage, (2) KI-Assistent: Gliederung automatisch, Zusammenfassen als Notiz,
 * Fragen an das Dokument (Mistral über einen Testhaken statt Netz).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V46Test {
    private lateinit var ctx: Context

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putString("default_view", "page")
            .putString("mistral_key", "test-schluessel-1234567890").putBoolean("ki_notice_shown", true).commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        DocSession.knownPasswords.clear()
        DocSession.fastOpen = false
        TextApps.lister = null
        FileStore.rootOverride = null
        KiClient.testTransport = null
        File(ctx.filesDir, "ki").deleteRecursively()
        org.robolectric.shadows.ShadowLog.stream = null
    }
    @After fun done() { KiClient.testTransport = null; DocSession.fastOpen = false }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private val out = File(System.getProperty("test.out") ?: "build/test-out").apply { mkdirs() }
    private fun shot(v: View, name: String) {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun find(root: View, desc: String) = views(root).first { it.contentDescription?.toString() == desc || (it is TextView && it.text.toString() == desc && it.isShown) }

    private fun open(f: File, pageMode: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        a.setPageMode(pageMode); idle(300)
        return a
    }
    private fun render(a: ReaderActivity) {
        val b = Bitmap.createBitmap(a.pages.width.coerceAtLeast(1), a.pages.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        repeat(3) { a.pages.draw(Canvas(b)); waitUntil(1) { false } }
    }

    // ------------------------------------------------------------------ Testzeitung

    private val HEAD = "LE QUOTIDIEN LUXEMBOURGEOIS - Mardi 9 decembre 2026"
    private val H1 = "Le Grand-Duc visite une ecole a Wiltz"
    private val H2 = "Nouvelle piste cyclable entre Esch et Belval"
    private val H3 = "Le budget 2027 est adopte par la Chambre"
    private val SUB = "Les reactions des syndicats"
    private val H4 = "Football : victoire du Progres Niederkorn"

    private fun body(topic: String, n: Int) = List(n) { i ->
        when (topic) {
            "ecole" -> "Le Grand-Duc a rencontre les eleves et les enseignants de l'ecole primaire, ligne ${i + 1} du reportage."
            "piste" -> "La commune a inaugure une piste cyclable de huit kilometres pour les cyclistes, ligne ${i + 1}."
            "budget" -> "Les deputes ont vote le budget; le deficit atteint 1,2 milliard d'euros selon le ministre, ligne ${i + 1}."
            "syndicats" -> "Les syndicats critiquent les economies prevues dans la sante et l'education, ligne ${i + 1}."
            else -> "Le Progres a gagne deux a un contre Differdange devant mille spectateurs, ligne ${i + 1}."
        }
    }

    /** Drei Seiten: Kopfzeile, Schlagzeilen (Helvetica-Bold 20), Zwischentitel (13), Fließtext (Times 11), Seitenzahl. */
    private fun newspaper(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            fun page(blocks: List<Triple<String, Float, List<String>>>, sub: Pair<String, List<String>>? = null, no: Int) {
                val pg = PDPage(PDRectangle.A4); d.addPage(pg)
                PDPageContentStream(d, pg).use { cs ->
                    fun line(font: PDType1Font, size: Float, x: Float, y: Float, t: String) { cs.beginText(); cs.setFont(font, size); cs.newLineAtOffset(x, y); cs.showText(t); cs.endText() }
                    line(PDType1Font.HELVETICA, 9f, 50f, 815f, HEAD)
                    for ((title, y, lines) in blocks) {
                        line(PDType1Font.HELVETICA_BOLD, 20f, 50f, y, title)
                        lines.forEachIndexed { i, t -> line(PDType1Font.TIMES_ROMAN, 11f, 50f, y - 26f - i * 14f, t) }
                    }
                    if (sub != null) {
                        line(PDType1Font.HELVETICA_BOLD, 13f, 50f, 600f, sub.first)
                        sub.second.forEachIndexed { i, t -> line(PDType1Font.TIMES_ROMAN, 11f, 50f, 580f - i * 14f, t) }
                    }
                    line(PDType1Font.HELVETICA, 9f, 280f, 20f, "Page $no")
                }
            }
            page(listOf(Triple(H1, 760f, body("ecole", 6)), Triple(H2, 560f, body("piste", 6))), no = 1)
            page(listOf(Triple(H3, 760f, body("budget", 6))), SUB to body("syndicats", 5), no = 2)
            page(listOf(Triple(H4, 760f, body("foot", 6))), no = 3)
            d.save(f)
        }
        return f
    }

    private fun extract(f: File): ReflowDoc = PDDocument.load(f).use { ReflowExtractor(it).extract() }

    /** Zeitung mit automatisch erstellter Gliederung (offline). */
    private fun newspaperWithOutline(name: String): File {
        val f = newspaper(name)
        val rd = extract(f)
        val entries = AutoOutline.entries(AutoOutline.levels(AutoOutline.candidates(rd), 2))
        PDDocument.load(f).use { d -> PageOps.writeOutline(d, AutoOutline.toNodes(entries)); d.save(f) }
        return f
    }

    // ==================================================================== 1: Löschen ohne Rückfrage

    @Test fun deleteWithoutConfirmation() {
        val f = newspaper("V46_Loeschen.pdf")
        val a = open(f)
        render(a)
        val s = a.session!!
        a.v4.org.open(); idle(200)
        val root = Organizer.last!!.window!!.decorView
        assertTrue(waitUntil(20) { views(root).filterIsInstance<RecyclerView>().firstOrNull()?.findViewHolderForAdapterPosition(1) != null })
        find(root, "Bearbeiten").performClick(); idle(50)
        views(root).filterIsInstance<RecyclerView>().first().findViewHolderForAdapterPosition(1)!!.itemView.performClick(); idle(30)
        find(root, "Löschen").performClick(); idle(100)
        // keine Rückfrage – die Seite ist sofort weg
        val latest = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        assertFalse(latest is AlertDialog && latest.isShowing && texts(latest.window!!.decorView).any { it.contains("endgültig löschen") })
        assertTrue(waitUntil { s.opened && s.pageBoxes.size == 2 })
        idle(300)
        assertEquals(2, PDDocument.load(f).use { it.numberOfPages })
        a.finish(); idle(50)
    }

    // ==================================================================== A: Gliederung automatisch (Kern)

    @Test fun autoOutlineCore() {
        val rd = extract(newspaper("V46_Kern.pdf"))
        val cands = AutoOutline.candidates(rd)
        val titles = cands.map { it.title }
        assertEquals(listOf(H1, H2, H3, SUB, H4), titles)   // ohne Kopfzeile und Seitenzahl
        val lv = AutoOutline.levels(cands, 2)
        assertEquals(listOf(1, 1, 1, 2, 1), lv.map { it.level })
        assertEquals(listOf(0, 0, 1, 1, 2), lv.map { it.page })
        // nur eine Ebene gewünscht → alle auf Ebene 1
        assertEquals(listOf(1, 1, 1, 1, 1), AutoOutline.levels(cands, 1).map { it.level })
        // als Baum, mit Lage der Überschrift (zweiter Artikel mitten auf Seite 1)
        val nodes = AutoOutline.toNodes(AutoOutline.entries(lv))
        assertEquals(listOf(H1, H2, H3, H4), nodes.map { it.title })
        assertEquals(listOf(SUB), nodes[2].children.map { it.title })
        assertTrue(nodes[1].yFromTop!! > 200f)
        // KI-Antwort anwenden: Kandidat 3 verworfen, Titel 0 geändert, Ebenen ohne Sprung
        val ki = AutoOutline.applyKi(lv, """{"keep":[[0,1],[1,2],[2,1],[4,3]],"titles":{"0":"Besuch in Wiltz"}}""", 2)!!
        assertEquals(listOf("Besuch in Wiltz", H2, H3, H4), ki.map { it.title })
        assertEquals(listOf(1, 2, 1, 2), ki.map { it.level })
        assertNull(AutoOutline.applyKi(lv, "kein json", 2))
        val (lines, sent) = AutoOutline.prompt(cands)
        assertEquals(cands.size, sent.size)
        assertTrue(lines.lines().first().startsWith("0|S.1|1.8|F|-|$H1||Le Grand-Duc"))
        // Lücken füllen: vorhandener Punkt auf Seite 2 bleibt, neue nur für Seiten 1 und 3
        val existing = listOf(PageOps.ONode("Eigenes Kapitel", 1))
        val gaps = AutoOutline.merge(existing, nodes, AutoOutline.Mode.GAPS)
        assertEquals(listOf(H1, H2, "Eigenes Kapitel", H4), gaps.map { it.title })
        assertEquals(5, AutoOutline.merge(existing, nodes, AutoOutline.Mode.APPEND).size)
    }

    @Test fun outlineTargetsHeadingInsidePage() {
        val f = newspaperWithOutline("V46_Ziele.pdf")
        val rd = extract(f)
        assertEquals(listOf(H1, H2, H3, SUB, H4), rd.outline.map { it.title })
        // der zweite Artikel auf Seite 1 beginnt an seiner Schlagzeile, nicht am Seitenanfang
        val e2 = rd.outline[1]
        assertEquals(0, e2.page)
        assertTrue(rd.text.substring(e2.offset).startsWith(H2))
        // Abschnitte: Artikel 1 endet vor Artikel 2; der Haushalt umfasst den Zwischentitel
        val secs = KiText.sections(rd)
        val s1 = secs.first { it.title == H1 }
        val t1 = rd.text.substring(s1.start, s1.end)
        assertTrue(t1.contains("eleves") && !t1.contains("piste cyclable"))
        val s3 = secs.first { it.title == H3 }
        assertTrue(rd.text.substring(s3.start, s3.end).contains("syndicats critiquent"))
        // tiefster Punkt an einer Stelle: der Zwischentitel
        val inSub = rd.text.indexOf("Les syndicats critiquent")
        assertEquals(SUB, KiText.sectionAt(rd, inSub)!!.title)
        // Lage bleibt beim Einlesen erhalten (Rückgängig/Neuschreiben)
        PDDocument.load(f).use { d -> assertTrue(PageOps.readOutline(d)[1].yFromTop!! > 200f) }
    }

    // ==================================================================== Text für die KI

    @Test fun kiTextHelpers() {
        val rd = extract(newspaper("V46_Text.pdf"))
        val all = KiText.marked(rd, 0, rd.length)
        assertTrue(all.startsWith("[S. 1]"))
        assertTrue(all.contains("[S. 2]\n") && all.contains("[S. 3]\n"))
        // Stellensuche: die Haushaltsstelle kommt zuerst, obwohl nur wenig Platz ist
        val pick = KiText.select(rd, 0, rd.length, "Wie hoch ist das Defizit? deficit milliard", 1500)
        assertTrue(pick.isNotEmpty())
        assertTrue(pick.any { rd.text.substring(it.start, it.end).contains("deficit") })
        assertTrue(pick.sumOf { it.end - it.start } <= 1500 && rd.length > 1500)
        // Belege
        val ans = "Der Haushalt 2027 wurde angenommen [S. 2]. Mehr dazu [S. 1, 3] und [S. 2–3]; falsch [S. 99]."
        val cites = KiText.cites(ans, rd.pageCount)
        assertEquals(listOf(listOf(1), listOf(0, 2), listOf(1, 2)), cites.map { it.pages })
        assertEquals("Der Haushalt 2027 wurde angenommen", KiText.claimBefore(ans, cites[0].start))
        // passender Satz auf der Seite (Zahl und Name stimmen überein)
        val r = KiText.bestSentence(rd, 1, "Der Haushalt 2027 wurde von der Chambre angenommen")!!
        assertTrue(rd.text.substring(r.first, r.last + 1).contains("Le budget 2027"))
    }

    @Test fun clientFallsBackToSmallModel() {
        val models = ArrayList<String>()
        KiClient.testTransport = { req ->
            models.add(req.getString("model"))
            if (req.getString("model") == KiClient.DEFAULT_MODEL) throw KiClient.KiError("unbekannt", 400) else "{\"ok\":true}"
        }
        val r = KiClient.chat("schluessel", KiClient.DEFAULT_MODEL, listOf(KiClient.Msg("user", "Hallo")), json = true)
        assertEquals("{\"ok\":true}", r)
        // V47: Large → Medium (→ Small)
        assertEquals(listOf(KiClient.DEFAULT_MODEL, KiClient.MEDIUM_MODEL), models)
        assertEquals("json_object", KiClient.lastRequest!!.getJSONObject("response_format").getString("type"))
        try { KiClient.chat("", "x", emptyList()); fail() } catch (e: KiClient.KiError) { assertTrue(e.message!!.contains("Schlüssel")) }
    }

    // ==================================================================== B: Zusammenfassen als Notiz

    @Test fun summarizeChapterAsNote() {
        val f = newspaperWithOutline("V46_Zusammenfassen.pdf")
        val a = open(f, pageMode = false)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady && s.rd.outline.size == 5 })
        KiClient.testTransport = { "• Neue Piste mit acht Kilometern\n• Für Radfahrer zwischen Esch und Belval" }
        a.ki.summarizeEntry(1); idle(200)
        assertTrue(waitUntil { a.ki.lastSummary != null })
        val d = a.ki.lastDialog!!
        assertTrue(texts(d.window!!.decorView).any { it.contains(H2) })
        idle(100); shot(d.window!!.decorView, "V46_Zusammenfassung.png")
        // gesendet: nur der zweite Artikel, in der eingestellten Sprache (Deutsch)
        val req = KiClient.lastRequest!!
        val user = req.getJSONArray("messages").getJSONObject(1).getString("content")
        val sys = req.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(user.contains("piste cyclable") && !user.contains("Grand-Duc a rencontre"))
        assertTrue(sys.contains("Antworte auf Deutsch") && sys.contains("Stichpunkte"))
        // Als Notiz einfügen
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        val note = s.shapes.single { it.kind == ShapeKind.NOTE }
        assertEquals(0, note.page)
        assertTrue(note.text.startsWith("KI-Zusammenfassung: $H2"))
        assertTrue(note.text.contains("Esch und Belval"))
        assertTrue(note.author.startsWith("KI ("))
        // neben der Schlagzeile mitten auf der Seite (nicht am Seitenkopf)
        assertTrue(note.pts[0][3] < 842f - 200f)
        a.finish(); idle(50)
    }

    @Test fun summarizeAllChaptersOneUndo() {
        val f = newspaperWithOutline("V46_Alle.pdf")
        val a = open(f, pageMode = false)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady && s.rd.outline.size == 5 })
        var n = 0
        KiClient.testTransport = { n++; "Kurzfassung $n" }
        val top = KiText.sections(s.rd).filter { it.level == 0 }
        assertEquals(4, top.size)
        a.ki.summarizeSections(top)
        assertTrue(waitUntil { a.ki.lastInfo?.contains("Notizen eingefügt") == true })
        assertEquals("4 Notizen eingefügt", a.ki.lastInfo)
        assertEquals(4, s.shapes.count { it.kind == ShapeKind.NOTE })
        assertEquals(listOf(0, 0, 1, 2), s.shapes.filter { it.kind == ShapeKind.NOTE }.map { it.page })
        s.undo(); idle(50)
        assertEquals(0, s.shapes.count { it.kind == ShapeKind.NOTE })
        a.finish(); idle(50)
    }

    @Test fun summarizeSelectionFromMenu() {
        val f = newspaperWithOutline("V46_Auswahl.pdf")
        val a = open(f, pageMode = false)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady })
        KiClient.testTransport = { "Zusammenfassung der Auswahl" }
        val st = s.rd.text.indexOf("Les deputes"); val en = s.rd.text.indexOf("Les reactions")
        a.runSelAction(SelMenu.byId("ki_summary")!!, open.pdfreader.ultimate.core.Span(st, en), false); idle(200)
        assertTrue(waitUntil { a.ki.lastSummary == "Zusammenfassung der Auswahl" })
        val user = KiClient.lastRequest!!.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue(user.contains("deficit atteint") && !user.contains("syndicats critiquent"))
        a.finish(); idle(50)
    }

    // ==================================================================== C: Fragen an das Dokument

    @Test fun askDocumentWithPageCitations() {
        val f = newspaperWithOutline("V46_Fragen.pdf")
        val a = open(f, pageMode = false)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady })
        a.ki.openPanel(); idle(200)
        assertTrue(waitUntil { a.ki.panel?.isShowing == true })
        val p = a.ki.panel!!
        KiClient.testTransport = { "Das Budget 2027 wurde von der Chambre angenommen [S. 2]. Das Defizit beträgt **1,2 Milliarden** Euro [S. 2]." }
        p.ask("Was passiert mit dem Budget?")
        assertTrue(waitUntil { p.lastAnswer != null })
        // ganzes Dokument (klein) mit Seitenmarken und Gliederung in der Anweisung
        val sys = KiClient.lastRequest!!.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(sys.contains("[S. 2]") && sys.contains("Le budget 2027") && sys.contains("Gliederung des Dokuments"))
        assertTrue(sys.contains("Antworte auf Deutsch"))
        val last = KiClient.lastRequest!!.getJSONArray("messages").let { it.getJSONObject(it.length() - 1) }
        assertEquals("Was passiert mit dem Budget?", last.getString("content"))
        idle(100)
        // Antwort mit anklickbaren Belegen; Fettdruck ohne Sternchen
        val tv = views(p.root).filterIsInstance<TextView>().first { it.text.contains("Chambre angenommen") }
        assertFalse(tv.text.contains("**"))
        val spans = (tv.text as Spanned).getSpans(0, tv.text.length, ClickableSpan::class.java)
        assertEquals(2, spans.size)
        shot(a.window.decorView, "V46_Fragen.png")
        spans[0].onClick(tv)
        // Sprung zur Schlagzeile auf Seite 2, die kurz aufleuchtet
        val head = s.rd.text.indexOf(H3)
        assertTrue(waitUntil(10) { a.adapter.flash?.first?.start == head })
        assertEquals(1, s.rd.pageAt(a.adapter.flash!!.first.start))
        val v0 = a.lm.findFirstVisibleItemPosition(); val v1 = a.lm.findLastVisibleItemPosition()
        assertTrue(s.rd.paraIndexAt(head) in v0..v1)
        // Verlauf bleibt erhalten
        p.close(); idle(50)
        assertFalse(p.isShowing)
        a.ki.openPanel(); idle(200)
        assertTrue(waitUntil { a.ki.panel?.isShowing == true })
        assertEquals(2, a.ki.panel!!.turns.size)
        // Antwort als Notiz (auf der belegten Seite)
        a.ki.panel!!.saveAsNote(a.ki.panel!!.turns[1]); idle(50)
        val note = s.shapes.single { it.kind == ShapeKind.NOTE }
        assertEquals(1, note.page)
        assertTrue(note.text.startsWith("Frage: Was passiert mit dem Budget?"))
        a.finish(); idle(50)
    }

    @Test fun askLargeDocumentSendsMatchingExcerpts() {
        // großes Dokument: 60 Seiten Füllstoff, nur Seite 42 enthält den gesuchten Begriff
        val f = File(ctx.cacheDir, "V46_Gross.pdf")
        PDDocument().use { d ->
            repeat(60) { p ->
                val pg = PDPage(PDRectangle.A4); d.addPage(pg)
                PDPageContentStream(d, pg).use { cs ->
                    for (i in 0 until 40) {
                        cs.beginText(); cs.setFont(PDType1Font.TIMES_ROMAN, 11f); cs.newLineAtOffset(50f, 780f - i * 18f)
                        cs.showText(if (p == 41 && i == 10) "Le tresor cache se trouve sous le vieux chene du parc municipal." else "Texte ordinaire sans importance particuliere numero $i de la page ${p + 1} ici.")
                        cs.endText()
                    }
                }
            }
            d.save(f)
        }
        val a = open(f, pageMode = false)
        val s = a.session!!
        assertTrue(waitUntil(120) { s.reflowReady })
        assertTrue(s.rd.length > 120_000)
        a.ki.openPanel(); idle(200)
        assertTrue(waitUntil { a.ki.panel?.isShowing == true })
        KiClient.testTransport = { "Unter der alten Eiche [S. 42]." }
        a.ki.panel!!.ask("Wo ist der tresor versteckt?")
        assertTrue(waitUntil { a.ki.panel!!.lastAnswer != null })
        val sys = KiClient.lastRequest!!.getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue(sys.contains("passende Auszüge"))
        assertTrue(sys.contains("tresor cache") && sys.contains("[S. 42]"))
        assertTrue(sys.length < 80_000)
        a.finish(); idle(50)
    }

    // ==================================================================== A: im Gliederungseditor

    @Test fun autoOutlineInEditor() {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putBoolean("ki_outline_ai", false).commit()
        val f = newspaper("V46_Editor.pdf")
        val a = open(f, pageMode = false)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady })
        assertTrue(s.rd.outline.isEmpty())
        a.v4.org.outlineEditor(auto = true); idle(300)
        assertTrue(waitUntil { a.ki.lastDialog?.isShowing == true && texts(a.ki.lastDialog!!.window!!.decorView).contains("Gliederung automatisch erstellen") })
        shot(a.ki.lastDialog!!.window!!.decorView, "V46_Gliederung_Optionen.png")
        a.ki.lastDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        val ed = a.v4.org.lastEditor!!
        assertTrue(waitUntil { ed.lastAutoNote != null })
        assertEquals("5 Einträge erkannt (ohne KI)", ed.lastAutoNote)
        assertEquals(5, ed.nodeCount)
        idle(200); shot(ed.window.window!!.decorView, "V46_Gliederung_Entwurf.png")
        // noch nicht in der PDF – erst mit „Fertig“
        assertTrue(s.rd.outline.isEmpty())
        find(ed.window.window!!.decorView, "Fertig").performClick(); idle(100)
        assertTrue(waitUntil { s.rd.outline.size == 5 })
        assertEquals(listOf(H1, H2, H3, SUB, H4), s.rd.outline.map { it.title })
        assertTrue(s.rd.text.substring(s.rd.outline[1].offset).startsWith(H2))
        a.finish(); idle(50)
    }

    @Test fun autoOutlineWithKi() {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putBoolean("ki_outline_ai", true).commit()
        val f = newspaper("V46_EditorKi.pdf")
        val a = open(f, pageMode = false)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady })
        KiClient.testTransport = { req ->
            val user = req.getJSONArray("messages").getJSONObject(1).getString("content")
            assertTrue(user.contains("|$H2||La commune"))
            assertFalse(user.contains("LE QUOTIDIEN"))
            """{"keep":[[0,1],[1,1],[2,1],[4,1]],"titles":{"4":"Fussball: Sieg des Progrès"}}"""
        }
        a.v4.org.outlineEditor(auto = true); idle(300)
        assertTrue(waitUntil { a.ki.lastDialog?.isShowing == true })
        a.ki.lastDialog!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        val ed = a.v4.org.lastEditor!!
        assertTrue(waitUntil { ed.lastAutoNote != null })
        assertEquals("4 Einträge (mit KI geordnet)", ed.lastAutoNote)
        assertTrue(JSONObject(KiClient.lastRequest.toString()).getJSONObject("response_format").getString("type") == "json_object")
        find(ed.window.window!!.decorView, "Fertig").performClick(); idle(100)
        assertTrue(waitUntil { s.rd.outline.size == 4 })
        assertEquals("Fussball: Sieg des Progrès", s.rd.outline[3].title)
        a.finish(); idle(50)
    }

    // ==================================================================== Menüs, Einstellungen

    @Test fun menusAndSettings() {
        assertTrue(SelMenu.MORE_DEFAULT.containsAll(listOf("ki_summary", "ki_ask")))
        assertEquals("KI fragen", SelMenu.byId("ki_ask")!!.label)
        val f = newspaper("V46_Menue.pdf")
        val a = open(f)
        val ki = a.chrome.menu.findItem(R.id.action_ki_menu)
        assertNotNull(ki)
        assertEquals(listOf("Fragen an das Dokument", "Aktuelles Kapitel zusammenfassen", "Kapitel zusammenfassen …", "Gliederung automatisch erstellen …", "Einstellungen KI-Assistent …"),
            (0 until ki.subMenu!!.size()).map { ki.subMenu!!.getItem(it).title.toString() })
        // Ohne Schlüssel: Eingabe des Schlüssels statt Anfrage
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().remove("mistral_key").commit()
        a.ki.openPanel(); idle(100)
        assertTrue(texts(a.ki.lastDialog!!.window!!.decorView).contains("KI-Schlüssel eintragen"))   // V47: Mistral und Gemini
        a.finish(); idle(50)
        val root = androidx.preference.PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val sc = root.findPreference<androidx.preference.PreferenceScreen>("s_ki")!!
        for (k in listOf("mistral_key", "ki_model", "ki_lang", "ki_summary_len", "ki_outline_ai", "ki_outline_depth", "ki_history_clear")) assertNotNull(k, sc.findPreference(k))
        assertEquals("de", open.pdfreader.ultimate.io.Prefs(ctx).kiLang)
    }
}
