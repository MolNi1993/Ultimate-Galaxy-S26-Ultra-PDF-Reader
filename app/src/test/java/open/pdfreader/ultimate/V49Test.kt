package open.pdfreader.ultimate

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.Whisper
import open.pdfreader.ultimate.ui.AudioRecorderUi
import open.pdfreader.ultimate.ui.FuncMarkers
import open.pdfreader.ultimate.ui.MainActivity
import open.pdfreader.ultimate.ui.MenuCustom
import open.pdfreader.ultimate.ui.MergeName
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.StorePlaces
import open.pdfreader.ultimate.ui.TabLabels
import open.pdfreader.ultimate.ui.TextCard
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.ToolGlyph
import open.pdfreader.ultimate.ui.ToolHelp
import open.pdfreader.ultimate.ui.Toolbars
import open.pdfreader.ultimate.ui.VoiceTextUi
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
import kotlin.math.PI
import kotlin.math.sin

/**
 * V49: Funktionsmarker, frei platzierte Werkzeuge, Text per Spracheingabe, Ausschnitt als PNG/PDF (auch im Lesemodus),
 * neue Werkzeuge (Video aufnehmen, Audio, Video, Bildschirmaufnahme), Speicherorte je Werkzeug, Zusammenführen mit
 * Namensfrage, „Verarbeitet“ (mehrere löschen, fehlende Dateien), Extrahieren & löschen, Menüs der Seitenübersicht,
 * neue Gliederung der Einstellungen, Tableiste.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V49Test {
    private lateinit var ctx: Context

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putString("default_view", "page").commit()
        ctx.getSharedPreferences("files", Context.MODE_PRIVATE).edit().clear().commit()
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        DocSession.knownPasswords.clear()
        DocSession.fastOpen = false
    }

    @After fun done() {
        Whisper.testRecognizer = null
        VoiceTextUi.sourceFactory = null
        VoiceTextUi.assumePermission = false
        StorePlaces.testOutput = null
    }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }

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

    private fun open(f: File, pageMode: Boolean = true): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        if (!pageMode) assertTrue(waitUntil(120) { a.session?.reflowReady == true })
        a.setPageMode(pageMode); idle(300)
        return a
    }

    // ==================================================================== Werkzeuge, Leisten, Hilfe (Punkte 3, 4, 14–18)

    @Test fun toolsBarsAndHelp() {
        val bars = Toolbars.BUILTIN.associateBy { it.name }
        // Leistennamen werden zur Laufzeit übersetzt (tr(bar.name)) – jeder braucht einen Eintrag in den Sprachtabellen
        val keys = ctx.assets.open("i18n/keys.txt").bufferedReader().readLines().toSet()
        for (n in bars.keys + Toolbars.EXPLAIN) assertTrue("Übersetzungsschlüssel für „$n“", n in keys)
        val func = bars.getValue("Funktionsmarker").tools
        assertEquals(listOf(Tool.F_TRANSLATE, Tool.F_SHARE, Tool.F_SUMMARY, Tool.F_ASK_KI, Tool.F_CHATGPT, Tool.F_CLAUDE, Tool.F_GEMINI,
            Tool.F_SPEAK, Tool.F_COPY, Tool.F_WEB, Tool.F_VOCAB, Tool.F_FLATTEN), func)
        assertTrue(func.all { it.isFunc && it.followsText && !it.pageOnly && it.markType == null })
        val ann = bars.getValue("Annotieren").tools
        assertEquals(ann.indexOf(Tool.TEXT_INLINE) + 1, ann.indexOf(Tool.TEXT_VOICE))
        assertEquals(ann.indexOf(Tool.TEXT_VOICE) + 1, ann.indexOf(Tool.TEXT_INLINE_VOICE))
        assertTrue(bars.getValue("Konvertieren").tools.containsAll(listOf(Tool.SNAPSHOT, Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF, Tool.SCREEN_REC)))
        assertTrue(bars.getValue("Einfügen").tools.containsAll(listOf(Tool.IMAGE, Tool.AUDIO_FILE, Tool.VIDEO_FILE, Tool.VIDEO_REC, Tool.SOUND)))
        // Punkt 4: Ausschnitt auch im Lesemodus; Punkt 16: „Kamera“ heißt „Bild aufnehmen“
        assertFalse(Tool.SNAPSHOT.pageOnly); assertFalse(Tool.SNAPSHOT_PNG.pageOnly); assertFalse(Tool.SNAPSHOT_PDF.pageOnly)
        assertEquals("Bild aufnehmen", Tool.CAMERA.label)
        assertEquals("Video aufnehmen", Tool.VIDEO_REC.label)
        assertTrue(Tool.SCREEN_REC.isAction)
        // jedes Werkzeug hat eine Erklärung und ein Symbol
        val bmp = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
        for (t in Tool.entries) {
            assertTrue(t.name, ToolHelp.info(t).what.isNotBlank())
            ToolGlyph(t, 0xFF2196F3.toInt(), 0xFFFFFFFF.toInt(), ctx).apply { setBounds(0, 0, 48, 48) }.draw(android.graphics.Canvas(bmp))
        }
        // Speicherorte (Punkt 13): Ausschnitte und Bildschirmaufnahme wie bisher in die Galerie, sonst wie neue Dateien
        assertEquals(StorePlaces.MEDIA, StorePlaces.value(ctx, Tool.SNAPSHOT))
        assertEquals(StorePlaces.DEFAULT, StorePlaces.value(ctx, Tool.SNAPSHOT_PDF))
        assertEquals(StorePlaces.DEFAULT, StorePlaces.value(ctx, Tool.TO_WORD))
        assertFalse(StorePlaces.MEDIA in StorePlaces.values(Tool.TO_WORD))
        StorePlaces.set(ctx, Tool.TO_WORD, StorePlaces.BESIDE)
        assertEquals(StorePlaces.BESIDE, StorePlaces.mode(ctx, Tool.TO_WORD))
        assertEquals("ask", StorePlaces.mode(ctx, Tool.TO_PPT))
    }

    @Test fun tabLabelsShrinkToSixCharacters() {
        assertEquals("Reisebericht", TabLabels.stem("Reisebericht.pdf"))
        assertEquals("Buch", TabLabels.stem("Buch.djvu"))
        assertEquals("v1.0 Notizen", TabLabels.stem("v1.0 Notizen"))
        val names = listOf("Reiseberichte_Formular", "Rezepte_Markierungen")
        val w: (String) -> Float = { it.length * 10f }
        assertEquals(22, TabLabels.fit(names, 1000, 20, w))
        assertEquals(15, TabLabels.fit(names, 340, 20, w))
        assertEquals(6, TabLabels.fit(names, 100, 20, w))
        assertEquals("Reiseb", TabLabels.cut(names[0], 6))
    }

    // ==================================================================== Punkt 3: Funktionsmarker

    @Test fun functionMarkersRunWithoutMarking() {
        val a = open(textPdf("v49_func.pdf"), pageMode = false)
        val s = a.session!!
        a.selectTool(Tool.F_COPY); idle(100)
        assertTrue(a.penHighlights)
        a.commitRange(4, 13, "Stift"); idle(100)
        val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()
        assertEquals(MarkText.of(s.rd, listOf(a.actionSpan(4, 13)!!)).trim(), clip)
        assertTrue("keine Markierung", s.marks.isEmpty())
        assertEquals(Tool.F_COPY, FuncMarkers.last!!.first)
        // Antippen (Lesemodus): Wort unter der Spitze
        a.selectTool(Tool.F_WEB); idle(50)
        assertTrue(a.penTap(6))
        assertEquals(Tool.F_WEB, FuncMarkers.last!!.first)
        assertEquals("Elferrat", FuncMarkers.last!!.second)
        // Seitenansicht: Ziehen über Text
        a.setPageMode(true); idle(200)
        a.selectTool(Tool.F_COPY); idle(50)
        a.onTextTool(Tool.F_COPY, 0, 3, tap = false, pen = true); idle(100)
        assertEquals(Tool.F_COPY, FuncMarkers.last!!.first)
        assertTrue(s.marks.isEmpty())
        // Abflachen: nur mit Markierungen im Bereich
        a.selectTool(Tool.HIGHLIGHT); idle(50)
        a.onTextTool(Tool.HIGHLIGHT, 4, 13, tap = false, pen = true); idle(200)
        assertEquals(1, s.marks.size)
        a.selectTool(Tool.F_FLATTEN); idle(50)
        a.onTextTool(Tool.F_FLATTEN, 0, 20, tap = false, pen = true); idle(200)
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(views(d.window!!.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Auswahl abflachen?" })
        d.dismiss()
    }

    // ==================================================================== Punkt 14: Text per Spracheingabe

    @Test fun voiceTextInsertsRecognizedTextAndEmbedsRecording() {
        val a = open(textPdf("v49_voice.pdf"))
        val s = a.session!!
        VoiceTextUi.assumePermission = true
        var heard: Pair<Int, String>? = null
        Whisper.testRecognizer = { pcm, lang -> heard = pcm.size to lang; "Hallo Welt, das ist ein Test." }
        // 1,2 s Ton (440 Hz) statt Mikrofon
        val tone = ByteArray(Whisper.RATE * 12 / 10 * 2).also { b ->
            for (i in 0 until b.size / 2) { val v = (sin(2 * PI * 440 * i / Whisper.RATE) * 8000).toInt(); b[2 * i] = (v and 0xFF).toByte(); b[2 * i + 1] = (v shr 8).toByte() }
        }
        VoiceTextUi.sourceFactory = {
            object : AudioRecorderUi.PcmSource {
                var pos = 0
                override fun start() = true
                override fun read(buf: ByteArray): Int { if (pos >= tone.size) { Thread.sleep(5); return 0 }; val n = minOf(buf.size, tone.size - pos); System.arraycopy(tone, pos, buf, 0, n); pos += n; return n }
                override fun stop() {}
            }
        }
        a.selectTool(Tool.TEXT_VOICE); idle(50)
        val sh = a.pages.dragShape(Tool.TEXT_VOICE, 0, floatArrayOf(100f, 600f), floatArrayOf(100f, 600f), small = true)!!
        a.onShapeCreated(sh, Tool.TEXT_VOICE); idle(100)
        assertTrue(a.voice.showing)
        assertTrue(waitUntil(10) { a.voice.isRecording })
        Thread.sleep(300); idle(100)
        a.voice.finish()
        assertTrue(waitUntil(30) { TextCard.lastField?.text?.toString() == "Hallo Welt, das ist ein Test." })
        assertEquals("de", heard!!.second)
        assertTrue(heard!!.first >= Whisper.RATE)
        // Aufnahme als Audio-Anhang links neben dem Text (ohne MediaCodec unter Robolectric: WAV)
        val att = VoiceTextUi.lastAttachment!!
        assertEquals(ShapeKind.ATTACH, att.kind)
        assertTrue(ShapeData.str(att.data, "mime")!!.startsWith("audio/"))
        assertTrue(s.shapes.any { it.id == att.id })
        assertTrue(att.bounds()[2] <= sh.bounds()[0])
        assertFalse(a.voice.showing)
    }

    // ==================================================================== Punkte 4, 15: Ausschnitt als PNG/PDF, auch im Lesemodus

    @Test fun snapshotFormatsAlsoInReadingMode() {
        val outDir = File(ctx.cacheDir, "v49_snap").apply { deleteRecursively(); mkdirs() }
        StorePlaces.testOutput = { File(outDir, it) }
        val a = open(textPdf("v49_snap.pdf"), pageMode = false)
        a.selectTool(Tool.SNAPSHOT_PNG); idle(100)
        assertFalse("bleibt im Lesemodus", a.pageMode)
        assertEquals(0, a.readSnapshotMode())
        a.onReadSnapshot(RectF(10f, 10f, 210f, 130f), null)
        assertTrue(waitUntil(20) { outDir.listFiles()?.any { it.name.endsWith(".png") && it.length() > 0 } == true })
        val png = outDir.listFiles()!!.first { it.name.endsWith(".png") }
        assertArrayEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), png.readBytes().copyOf(4))
        a.selectTool(Tool.SNAPSHOT_PDF); idle(100)
        a.onReadSnapshot(RectF(0f, 0f, 300f, 200f), null)
        assertTrue(waitUntil(20) { outDir.listFiles()?.any { it.name.endsWith(".pdf") && it.length() > 0 } == true })
        PDDocument.load(outDir.listFiles()!!.first { it.name.endsWith(".pdf") }).use { assertEquals(1, it.numberOfPages) }
        // Seitenansicht: JPEG wie bisher
        a.setPageMode(true); idle(200)
        a.selectTool(Tool.SNAPSHOT); idle(100)
        a.onSnapshot(RectF(20f, 20f, 220f, 160f), null)
        assertTrue(waitUntil(20) { outDir.listFiles()?.any { it.name.endsWith(".jpg") } == true })
    }

    // ==================================================================== Punkt 6: frei platzierte Werkzeuge

    @Test fun floatingToolsDetachGroupAndReturn() {
        val a = open(textPdf("v49_float.pdf"))
        val f = a.floating
        fun inBar(t: Tool) = views(a.window.decorView).any { it is android.widget.ImageButton && it.contentDescription == t.label }
        a.prefs.toolbarName = "Annotieren"; a.buildToolRow(); idle(100)
        assertTrue(inBar(Tool.HIGHLIGHT))
        // dreimal schnell antippen
        assertFalse(f.countTap(Tool.HIGHLIGHT)); assertFalse(f.countTap(Tool.HIGHLIGHT)); assertTrue(f.countTap(Tool.HIGHLIGHT))
        f.detach(Tool.HIGHLIGHT); idle(200)
        assertTrue(f.has(Tool.HIGHLIGHT))
        assertEquals(Tool.HIGHLIGHT, f.editing)
        assertFalse("nicht mehr in der Leiste", inBar(Tool.HIGHLIGHT))
        assertNotNull(f.viewOf(Tool.HIGHLIGHT))
        f.endEdit()
        // zweites Werkzeug nah daneben → zusammengeklebt (gemeinsame Gruppe)
        f.detach(Tool.UNDERLINE); f.endEdit(); idle(100)
        val h = f.items.first { it.tool == Tool.HIGHLIGHT }
        val layerW = (f.viewOf(Tool.HIGHLIGHT)!!.parent as View).width.toFloat()
        f.moveTo(Tool.UNDERLINE, h.x + (48 * ctx.resources.displayMetrics.density + 6) / layerW, h.y); idle(100)
        val u = f.items.first { it.tool == Tool.UNDERLINE }
        assertTrue(u.group.isNotEmpty() && u.group == h.group)
        // gemerkt über einen Neustart
        val saved = PreferenceManager.getDefaultSharedPreferences(ctx).getString("floating_tools", "")!!
        assertTrue(saved.contains("HIGHLIGHT") && saved.contains("UNDERLINE"))
        // Antippen wirkt wie in der Leiste
        f.viewOf(Tool.UNDERLINE)!!.let { v ->
            val t0 = android.os.SystemClock.uptimeMillis()
            v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0, android.view.MotionEvent.ACTION_DOWN, 5f, 5f, 0))
            v.dispatchTouchEvent(android.view.MotionEvent.obtain(t0, t0 + 50, android.view.MotionEvent.ACTION_UP, 5f, 5f, 0))
        }
        idle(100)
        assertEquals(Tool.UNDERLINE, a.activeTool)
        // ✕: zurück in die Leiste
        f.remove(Tool.HIGHLIGHT); idle(100)
        assertFalse(f.has(Tool.HIGHLIGHT))
        assertTrue(inBar(Tool.HIGHLIGHT))
    }

    // ==================================================================== Punkt 19: Extrahieren & löschen

    @Test fun extractAndDeleteRemovesPagesOutlineAndBookmarks() {
        val src = File(ctx.cacheDir, "v49_extract.pdf")
        PDDocument().use { d ->
            repeat(4) { p ->
                val page = PDPage(PDRectangle.A4); d.addPage(page)
                PDPageContentStream(d, page).use { cs -> cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 14f); cs.newLineAtOffset(60f, 760f); cs.showText("Kapitel ${'A' + p}"); cs.endText() }
            }
            PageOps.writeOutline(d, listOf(PageOps.ONode("A", 0), PageOps.ONode("B", 1, arrayListOf(PageOps.ONode("B1", 1))), PageOps.ONode("C", 2, arrayListOf(PageOps.ONode("C-D", 3))), PageOps.ONode("D", 3)))
            d.save(src)
        }
        val a = open(src)
        val s = a.session!!
        s.addBookmark(1, "Lesezeichen B"); s.addBookmark(3, "Lesezeichen D"); idle(100)
        a.v4.org.extractAndDelete(listOf(1, 2)); idle(100)
        val req = shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, req.intent.action)
        assertEquals("v49_extract_Seiten_2-3.pdf", req.intent.getStringExtra(Intent.EXTRA_TITLE))
        val target = File(ctx.cacheDir, "v49_extracted.pdf")
        shadowOf(a).receiveResult(req.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))
        assertTrue(waitUntil(60) { a.session?.pageBoxes?.size == 2 && a.session?.opened == true })
        PDDocument.load(target).use { assertEquals(2, it.numberOfPages) }
        PDDocument.load(src).use { d ->
            assertEquals(2, d.numberOfPages)
            // B, B1, C weg; das Kind „C-D“ (Seite 4) rückt hoch
            assertEquals(listOf("A", "C-D", "D"), PageOps.readOutline(d).map { it.title })
        }
        assertTrue(waitUntil(20) { a.session!!.bookmarks.map { it.page to it.title } == listOf(1 to "Lesezeichen D") })
    }

    // ==================================================================== Punkt 20 und 19a: Menüs der Seitenübersicht

    @Test fun pageMenusCustomizable() {
        assertEquals(listOf("labels", "extract", "split", "chapter_delete"), MenuCustom.load(ctx, MenuCustom.PAGES).map { it.id })
        val edit = MenuCustom.load(ctx, MenuCustom.EDIT)
        assertEquals("Extrahieren", edit.first { it.id == "extract" }.label)
        assertEquals("Extrahieren & löschen", edit.first { it.id == "extract_delete" }.label)
        assertEquals(edit.indexOfFirst { it.id == "extract" } + 1, edit.indexOfFirst { it.id == "extract_delete" })
        MenuCustom.save(ctx, MenuCustom.PAGES, listOf("split", "labels", "extract", "chapter_delete"), setOf("chapter_delete"))
        assertEquals(listOf("split", "labels", "extract"), MenuCustom.load(ctx, MenuCustom.PAGES).map { it.id })
        assertEquals("3 von 4 Befehlen", MenuCustom.summary(ctx, MenuCustom.PAGES))
        MenuCustom.reset(ctx, MenuCustom.PAGES)
        assertEquals(4, MenuCustom.load(ctx, MenuCustom.PAGES).size)
    }

    // ==================================================================== Punkte 7–9, 11–13, 20: Einstellungen

    @Test fun settingsStructure() {
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val keys = (0 until root.preferenceCount).map { root.getPreference(it).key }
        assertFalse("s_tabs" in keys); assertFalse("s_tts" in keys)
        assertTrue(keys.indexOf("s_merge") > keys.indexOf("s_outline"))
        assertEquals(keys.indexOf("s_merge") + 1, keys.indexOf("s_storage"))
        // Punkt 12: keine Beschreibung unter den Kategorien
        for (i in 0 until root.preferenceCount) assertNull(root.getPreference(i).key, root.getPreference(i).summary)
        // Punkt 11: Registerkarten in „Ansicht“
        assertNotNull((root.findPreference<PreferenceGroup>("s_view"))!!.findPreference<Preference>("show_tab_bar"))
        // Punkt 9: Übersetzen & Vorlesen
        val tr = root.findPreference<PreferenceScreen>("s_translate")!!
        assertEquals("Übersetzen & Vorlesen", tr.title)
        assertNotNull(tr.findPreference<Preference>("tts_lang"))
        // Punkt 1b
        val merge = root.findPreference<PreferenceScreen>("s_merge")!!
        assertEquals("ask", (merge.findPreference<ListPreference>("merge_name")!!).value ?: "ask")
        assertNotNull(merge.findPreference<Preference>("merge_outline"))
        // Punkt 13: Kopien der bisherigen Speicherorte + Werkzeuge
        val st = root.findPreference<PreferenceScreen>("s_storage")!!
        for (k in listOf("save_target", "save_folder_pick", "export_target", "export_folder_pick", "reflow_folder_pick")) assertNotNull(k, st.findPreference<Preference>(k))
        for (t in StorePlaces.TOOLS) assertNotNull(t.name, st.findPreference<Preference>(StorePlaces.key(t)))
        assertNotNull(root.findPreference<PreferenceGroup>("s_general")!!.findPreference<Preference>("save_target"))
        // Punkt 7: einheitlich „Speicherort“
        assertEquals("Speicherort wählen", root.findPreference<PreferenceGroup>("s_annot")!!.findPreference<Preference>("export_folder_pick")!!.title)
        assertEquals("Speicherort wählen", root.findPreference<PreferenceGroup>("s_general")!!.findPreference<Preference>("save_folder_pick")!!.title)
        // Punkt 20
        assertNotNull(root.findPreference<PreferenceGroup>("s_custom")!!.findPreference<Preference>("menu_pages_edit_custom"))

        // Oberfläche: Beschreibungen standardmäßig aus, Werte bleiben; die Änderung an einem Ort gilt auch am anderen
        val sa = Robolectric.buildActivity(open.pdfreader.ultimate.ui.SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<androidx.preference.PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_general")!!.performClick(); idle(300)
        assertNull(frag().findPreference<Preference>("fullscreen_start")!!.summary)
        assertNotNull(frag().findPreference<Preference>("save_target")!!.summary)
        frag().findPreference<ListPreference>("save_target")!!.value = "beside"
        sa.onBackPressedDispatcher.onBackPressed(); idle(300)
        frag().findPreference<Preference>("s_storage")!!.performClick(); idle(300)
        assertEquals("beside", frag().findPreference<ListPreference>("save_target")!!.value)
        assertEquals("Wie neue Dateien (Allgemein)", frag().findPreference<ListPreference>(StorePlaces.key(Tool.TO_WORD))!!.summary.toString())
    }

    // ==================================================================== Punkt 1: Zusammenführen mit Namensfrage

    @Test fun mergeAsksForFileName() {
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle(100)
        // Speicherort wird ohnehin abgefragt → keine eigene Frage
        assertFalse(MergeName.asks(main))
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString("save_target", "folder").commit()
        assertTrue(MergeName.asks(main))
        var got: String? = null
        MergeName.ask(main, "Zusammengefuehrt") { got = it }; idle(200)
        val d = org.robolectric.shadows.ShadowDialog.getLatestDialog() as AlertDialog
        val et = views(d.window!!.decorView).filterIsInstance<EditText>().first()
        assertEquals("Zusammengefuehrt", et.text.toString())
        et.setText("Kapitel 1-3: Übung.pdf")
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        assertEquals("Kapitel 1-3_ Übung", got)
        // „Sofort zusammenführen“
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString(MergeName.KEY, MergeName.DIRECT).commit()
        got = null
        MergeName.ask(main, "Zusammengefuehrt") { got = it }
        assertEquals("Zusammengefuehrt", got)
    }

    // ==================================================================== Punkte 2 und 18: „Verarbeitet“

    @Test fun processedListDropsMissingFilesAndClears() {
        val keep = textPdf("v49_keep.pdf"); val gone = textPdf("v49_gone.pdf")
        FileStore.addProcessed(ctx, DocSource(Uri.fromFile(keep), keep.path, keep.name), "Kopie")
        FileStore.addProcessed(ctx, DocSource(Uri.fromFile(gone), gone.path, gone.name), "Kopie")
        assertTrue(gone.delete())
        ctx.getSharedPreferences("files", Context.MODE_PRIVATE).edit().putInt("tab", 3).commit()
        val main = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle(300)
        // still entfernt – kein Dialog, kein Hinweis
        assertEquals(listOf(keep.name), FileStore.processed(ctx).map { it.source.name })
        assertNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
        val list = main.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.list)
        assertEquals(1, list.adapter!!.itemCount)
        // mehrere aus der Liste entfernen bzw. Liste leeren
        FileStore.removeProcessed(ctx, listOf(DocSource(Uri.fromFile(keep), keep.path, keep.name)))
        assertTrue(FileStore.processed(ctx).isEmpty())
        FileStore.addProcessed(ctx, DocSource(Uri.fromFile(keep), keep.path, keep.name), "Kopie")
        FileStore.clearProcessed(ctx)
        assertTrue(FileStore.processed(ctx).isEmpty())
        assertTrue("Datei bleibt", keep.exists())
    }
}
