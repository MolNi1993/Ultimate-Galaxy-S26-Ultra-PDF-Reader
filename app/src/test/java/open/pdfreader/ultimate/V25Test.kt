package open.pdfreader.ultimate

import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.ui.MarkTextView
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.ReaderView
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.ShareTexts
import open.pdfreader.ultimate.ui.TextActions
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
 * V25: (1–3) Texte für die GPT-Einträge in „Einstellungen zum Teilen“ mit Vorlagen; (4) Debug-Protokoll abschaltbar,
 * Standard nur 24 h nach der Erstinstallation; (5) „=“ und andere Sonderzeichen einzeln markierbar;
 * (6) „l'hôpital“ wird als ein Wort markiert.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V25Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        TextActions.lastIntent = null
        runCatching { androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() } }
    }

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun idle(ms: Long = 25) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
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
    private fun clip(): String = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

    // ==================================================================== Punkte 5 und 6: Wortlogik

    private fun w(t: String, at: Int, punct: Boolean = true): String? = MarkText.wordAt(t, at, punct)?.let { t.substring(it.start, it.end) }

    @Test fun wordLogicJoinsApostropheWordsAndMarksSymbols() {
        val t = "l'hôpital de jour = die Tagesklinik"
        // Punkt 6: egal wo man in „l'hôpital“ tippt → ganzes Wort
        for (o in 0..9) assertEquals("Grenze $o", "l'hôpital", w(t, o))
        for (q in listOf("l’hôpital", "aujourd’hui", "aujourd'hui", "peut-être", "3.000", "14:15", "und/oder", "m²", "e.g.")) {
            val txt = "vor $q nach"
            val i = txt.indexOf(q)
            for (o in i + 1 until i + q.length) assertEquals("„$q“ bei $o", q, w(txt, o))
        }
        // Ziehen über einen Teil → ganzes Wort
        val h = t.indexOf("hôp")
        assertEquals(Span(0, 9), MarkText.snap(t, h, h + 3, true, true))
        assertEquals(Span(0, 9), MarkText.snap(t, 0, 1, true, true))
        // Punkt 5: „=“ allein (beide Seiten des Zeichens)
        val eq = t.indexOf('=')
        assertEquals("=", w(t, eq)); assertEquals("=", w(t, eq + 1))
        assertEquals(Span(eq, eq + 1), MarkText.snap(t, eq - 1, eq + 2, true, true))
        // weitere Sonderzeichen / Zahlen
        assertEquals("§", w("siehe § 12", 6)); assertEquals("→", w("A → B", 2)); assertEquals("12", w("siehe § 12", 8))
        assertEquals("%", w("50 % mehr", 3))
        // Satzzeichen am Wortende bleiben beim Wort (wie bisher), nicht einzeln
        val c = "patients, y"
        assertEquals("patients", w(c, c.indexOf(','), false))
        assertEquals("patients", w(c, c.indexOf(',') + 1, false))
        // Klammern, Anführungszeichen und „=“ verbinden nicht
        assertEquals("hôpital", w("(hôpital)", 3, false))
        assertEquals("l'hôpital", w("«l'hôpital»", 4, false))
        assertEquals("x", w("x=y", 0)); assertEquals("y", w("x=y", 3))
        // Leerraum → nichts
        assertNull(w("a   b", 2))
        // bisheriges Verhalten: Bindestrich-Wörter, Satzzeichen mitnehmen
        val r = "Der Rathaus-Überfall. Danach"
        assertEquals("Rathaus-Überfall.", MarkText.snap(r, 6, 8, true, true).let { r.substring(it.start, it.end) })
        assertEquals("Rathaus-Überfall", MarkText.snap(r, 6, 8, true, false).let { r.substring(it.start, it.end) })
    }

    // ---- Lesemodus/Seitenansicht mit echter PDF
    private fun pdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            PDPageContentStream(d, p).use { cs ->
                val lines = listOf(
                    "#188 Highlight",
                    "la Policlinique non programmée = die Ambulanz für Patienten ohne Termin",
                    "#193 Highlight",
                    "l'hôpital de jour = die Tagesklinik",
                    "Sur une surface d’environ 3.000 m², les circuits patients y bénéficieront d’une nouvelle architecture.",
                )
                var y = 780f
                for (l in lines) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, y); cs.showText(l); cs.endText(); y -= 40f }
            }
            d.save(f)
        }
        return f
    }
    private fun open(f: File, pageMode: Boolean = false): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil { a.session?.opened == true })
        a.setPageMode(pageMode); idle(300)
        if (!pageMode) assertTrue(waitUntil(30) { a.reader.childCount > 0 })
        return a
    }
    private fun ev(down: Long, action: Int, x: Float, y: Float): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f; size = 0.05f })
        return MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, 0x4002, 0)
    }
    /** Bildschirmmitte des Zeichens needle[k] im Lesemodus. */
    private fun center(rv: ReaderView, needle: String, k: Int): Pair<Float, Float> {
        for (i in 0 until rv.childCount) {
            val tv = rv.getChildAt(i) as? MarkTextView ?: continue
            val idx = tv.text.indexOf(needle)
            if (idx < 0) continue
            val o = idx + k
            val l = tv.layout
            val line = l.getLineForOffset(o)
            val x = (l.getPrimaryHorizontal(o) + l.getPrimaryHorizontal(o + 1)) / 2f + tv.totalPaddingLeft
            val y = (l.getLineTop(line) + l.getLineBottom(line)) / 2f + tv.totalPaddingTop + tv.top
            return x to y
        }
        throw AssertionError("„$needle“ nicht sichtbar")
    }
    private fun penTap(rv: ReaderView, p: Pair<Float, Float>) {
        val down = SystemClock.uptimeMillis()
        rv.dispatchTouchEvent(ev(down, MotionEvent.ACTION_DOWN, p.first, p.second)); idle(40)
        rv.dispatchTouchEvent(ev(down, MotionEvent.ACTION_UP, p.first, p.second)); idle(200)
    }

    @Test fun penTapMarksEqualsSignAndWholeApostropheWord() {
        val a = open(pdf("V25_Woerter.pdf"))
        val s = a.session!!
        a.selectTool(Tool.HIGHLIGHT); idle(100)
        fun lastText() = MarkText.of(s.rd, s.marks.maxBy { it.created })

        // Video 5: Tippen auf „=“ markiert nur das Gleichheitszeichen
        penTap(a.reader, center(a.reader, "programmée = die", 11))
        assertEquals(1, s.marks.size)
        assertEquals("=", lastText())
        shot(a.window.decorView, "v25_01_gleichheitszeichen_markiert.png")
        a.selection.clear(); idle(50)

        // Video 6: Tippen auf „l“ und auf „hôpital“ → jeweils „l'hôpital“
        penTap(a.reader, center(a.reader, "l'hôpital", 0))
        assertTrue(lastText(), lastText().endsWith("hôpital") && lastText().length == 9)
        val m1 = s.marks.maxBy { it.created }
        s.delete(m1); a.selection.clear(); idle(50)
        penTap(a.reader, center(a.reader, "l'hôpital", 4))
        assertEquals(9, lastText().length); assertTrue(lastText().startsWith("l"))
        shot(a.window.decorView, "v25_02_lhopital_ganz.png")
        a.selection.clear(); idle(50)

        // Strich nur über „=“ (Stift) → „=“
        val t = s.rd.text
        val eq2 = t.indexOf("jour = die") + 5
        a.commitRange(eq2, eq2 + 1, "Stift"); idle(100)
        assertEquals("=", lastText())
        // d’environ / d’une ebenfalls ganz
        val de = t.indexOf("d’environ").takeIf { it >= 0 } ?: t.indexOf("d'environ")
        assertTrue(de >= 0)
        assertEquals(t.substring(de, de + 9), MarkText.of(s.rd, listOf(s.wordAt(de + 4)!!)))
        assertEquals("3.000", MarkText.of(s.rd, listOf(s.wordAt(t.indexOf("3.000") + 1)!!)))
    }

    @Test fun pageModeTapMarksEqualsSign() {
        val a = open(pdf("V25_Seite.pdf"), pageMode = true)
        val s = a.session!!
        val t = s.rd.text
        val eq = t.indexOf("programmée = die") + 11
        assertEquals('=', t[eq])
        a.onTextTool(Tool.HIGHLIGHT, eq, eq, tap = true, pen = true); idle(150)
        assertEquals("=", MarkText.of(s.rd, s.marks.single()))
        val l = t.indexOf("l'hôpital").takeIf { it >= 0 } ?: t.indexOf("l’hôpital")
        a.onTextTool(Tool.HIGHLIGHT, l + 5, l + 5, tap = true, pen = true); idle(150)
        assertEquals(t.substring(l, l + 9), MarkText.of(s.rd, s.marks.maxBy { it.created }))
    }

    // ==================================================================== Punkte 1–3: Einstellungen zum Teilen

    private fun inputOf(d: AlertDialog) = views(d.window!!.decorView).filterIsInstance<EditText>().first()

    @Test fun shareTextsEditableWithTemplates() {
        // PDF 1: neuer Reiter zwischen „Stift“ und „Übersetzen“
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val keys = (0 until root.preferenceCount).map { root.getPreference(it).key }
        assertEquals(keys.indexOf("s_pen") + 1, keys.indexOf("s_share"))
        assertEquals(keys.indexOf("s_share") + 1, keys.indexOf("s_translate"))
        assertEquals("Einstellungen zum Teilen", root.findPreference<Preference>("s_share")!!.title)

        // Standard: Übersetzungsbefehl bzw. kein Text
        assertEquals(TextActions.PROMPT_SHARE, ShareTexts.text(ctx, ShareTexts.Target.TRANSLATE))
        assertNull(ShareTexts.promptFor(ctx, ShareTexts.Target.PLAIN))

        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_share")!!.performClick(); idle(300)
        assertTrue(frag().findPreference<Preference>("gpt_prompt_translate_edit")!!.summary.toString().contains("(Standard)"))
        assertEquals("Kein Text – nur die Datei (Standard)", frag().findPreference<Preference>("gpt_prompt_plain_edit")!!.summary.toString())
        shot(sa.window.decorView, "v25_03_einstellungen_teilen.png")

        // Punkt 1: Text ändern und speichern
        frag().findPreference<Preference>("gpt_prompt_translate_edit")!!.performClick(); idle(200)
        var d = ShareTexts.last!!
        assertEquals(TextActions.PROMPT_SHARE, inputOf(d).text.toString())
        inputOf(d).setText("Übersetze alle Anmerkungen ins Spanische.")
        shot(d.window!!.decorView, "v25_04_text_bearbeiten.png")
        // Punkt 3: als Vorlage speichern
        views(d.window!!.decorView).first { (it as? TextView)?.text == "Als Vorlage speichern …" }.performClick(); idle(150)
        val nameDlg = ShareTexts.last!!
        inputOf(nameDlg).setText("Spanisch")
        nameDlg.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle(100)
        assertEquals(listOf("Spanisch"), ShareTexts.userTemplates(ctx).map { it.name })
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle(150)
        assertEquals("Übersetze alle Anmerkungen ins Spanische.", ShareTexts.text(ctx, ShareTexts.Target.TRANSLATE))
        assertEquals("„Übersetze alle Anmerkungen ins Spanische.“", frag().findPreference<Preference>("gpt_prompt_translate_edit")!!.summary.toString())

        // Punkt 2: Text für „Mit GPT teilen“ – Vorlage auswählen
        frag().findPreference<Preference>("gpt_prompt_plain_edit")!!.performClick(); idle(200)
        d = ShareTexts.last!!
        assertEquals("", inputOf(d).text.toString())
        views(d.window!!.decorView).first { (it as? TextView)?.text == "Vorlage wählen …" }.performClick(); idle(150)
        val chooser = ShareTexts.last!!
        val lv = views(chooser.window!!.decorView).filterIsInstance<ListView>().first()
        val names = (0 until lv.adapter.count).map { lv.adapter.getItem(it).toString() }
        // V26: keine mitgelieferten Vorlagen mehr
        assertEquals(listOf("Spanisch"), names)
        shot(chooser.window!!.decorView, "v25_05_vorlage_waehlen.png")
        lv.performItemClick(lv.getChildAt(0) ?: lv, 0, 0L); idle(100)
        assertEquals("Übersetze alle Anmerkungen ins Spanische.", inputOf(d).text.toString())
        inputOf(d).setText("Fasse dieses PDF in fünf Punkten zusammen.")
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); idle(150)
        assertEquals("Fasse dieses PDF in fünf Punkten zusammen.", ShareTexts.promptFor(ctx, ShareTexts.Target.PLAIN))

        // „Standard“ setzt zurück (erst mit „Speichern“ übernommen)
        frag().findPreference<Preference>("gpt_prompt_translate_edit")!!.performClick(); idle(200)
        d = ShareTexts.last!!
        d.getButton(DialogInterface.BUTTON_NEUTRAL).performClick(); idle(50)
        assertEquals(TextActions.PROMPT_SHARE, inputOf(d).text.toString())
        assertTrue(d.isShowing)
        d.getButton(DialogInterface.BUTTON_NEGATIVE).performClick(); idle(50)
        assertEquals("Übersetze alle Anmerkungen ins Spanische.", ShareTexts.text(ctx, ShareTexts.Target.TRANSLATE))

        // Vorlage löschen (Verwalten)
        frag().findPreference<Preference>("gpt_templates_edit")!!.performClick(); idle(200)
        val mg = ShareTexts.last!!
        val lv2 = views(mg.window!!.decorView).filterIsInstance<ListView>().first()
        assertEquals("Spanisch", lv2.adapter.getItem(0).toString())
        lv2.performItemClick(lv2.getChildAt(0) ?: lv2, 0, 0L); idle(150)
        ShareTexts.last!!.getButton(DialogInterface.BUTTON_NEGATIVE).performClick(); idle(150)   // „Löschen“
        assertTrue(ShareTexts.userTemplates(ctx).isEmpty())
        // gespeicherte Texte bleiben trotzdem erhalten
        assertEquals("Übersetze alle Anmerkungen ins Spanische.", ShareTexts.text(ctx, ShareTexts.Target.TRANSLATE))
        ShareTexts.last?.dismiss()

        // Wirkung im Leser: beide Einträge übertragen die gespeicherten Texte
        val a = open(pdf("V25_Teilen.pdf"), pageMode = true)
        assertTrue(a.menuAction(R.id.action_share_gpt))
        assertTrue(waitUntil { TextActions.lastIntent != null })
        assertEquals("Übersetze alle Anmerkungen ins Spanische.", TextActions.lastIntent!!.getStringExtra(Intent.EXTRA_TEXT))
        TextActions.lastIntent = null
        assertTrue(a.menuAction(R.id.action_share_gpt_plain))
        assertTrue(waitUntil { TextActions.lastIntent != null })
        assertEquals("Fasse dieses PDF in fünf Punkten zusammen.", TextActions.lastIntent!!.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("Fasse dieses PDF in fünf Punkten zusammen.", clip())
        // leer → wieder ohne Text
        ShareTexts.setText(ctx, ShareTexts.Target.PLAIN, "  ")
        TextActions.lastIntent = null
        assertTrue(a.menuAction(R.id.action_share_gpt_plain))
        assertTrue(waitUntil { TextActions.lastIntent != null })
        assertFalse(TextActions.lastIntent!!.hasExtra(Intent.EXTRA_TEXT))
    }

    // ==================================================================== Punkt 4: Debug-Protokoll

    @Test fun debugLogCanBeSwitchedOffAndDefaultsTo24Hours() {
        val h = 60L * 60 * 1000
        val inst = 1_700_000_000_000L
        assertTrue(DebugLog.activeFor("auto", inst, inst + 1 * h))
        assertTrue(DebugLog.activeFor("auto", inst, inst + 23 * h))
        assertFalse(DebugLog.activeFor("auto", inst, inst + 24 * h))
        assertFalse(DebugLog.activeFor("auto", inst, inst + 30 * 24 * h))
        assertTrue(DebugLog.activeFor("on", inst, inst + 300 * 24 * h))
        assertFalse(DebugLog.activeFor("off", inst, inst + 1))

        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val g = root.findPreference<PreferenceGroup>("s_debug")!!
        val mode = g.findPreference<ListPreference>("debug_log_mode")!!
        assertEquals(listOf("auto", "on", "off"), mode.entryValues.map { it.toString() })
        assertEquals("Automatisch: nur 24 Stunden nach der Erstinstallation", mode.entries[0].toString())
        assertEquals("auto", DebugLog.mode(ctx))
        assertNotNull(g.findPreference<Preference>("debug_log"))

        // Aus → keine Datei, nichts wird geschrieben
        DebugLog.applyMode(ctx, "off")
        assertFalse(DebugLog.enabled); assertNull(DebugLog.current())
        val before = DebugLog.all(ctx).size
        DebugLog.i("darf nicht erscheinen")
        assertEquals(before, DebugLog.all(ctx).size)
        // Immer an → neue Datei
        DebugLog.applyMode(ctx, "on")
        assertTrue(DebugLog.enabled)
        DebugLog.i("V25-Test-Zeile")
        assertTrue(DebugLog.current()!!.readText().contains("V25-Test-Zeile"))
        assertTrue(DebugLog.current()!!.readText().contains("Protokollierung: on"))
        DebugLog.applyMode(ctx, "off")
        assertTrue(DebugLog.stateText(ctx).startsWith("Läuft") || DebugLog.stateText(ctx).startsWith("Automatik") || DebugLog.stateText(ctx).contains("24 Stunden"))

        // Einstellung in der App umschalten
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_debug")!!.performClick(); idle(300)
        val lp = frag().findPreference<ListPreference>("debug_log_mode")!!
        assertTrue(lp.callChangeListener("on")); lp.value = "on"; idle(100)
        assertTrue(DebugLog.enabled)
        assertEquals("Läuft (immer an).", frag().findPreference<Preference>("debug_log_state")!!.summary.toString())
        shot(sa.window.decorView, "v25_06_debug_protokoll.png")
        assertTrue(lp.callChangeListener("off")); lp.value = "off"; idle(100)
        assertFalse(DebugLog.enabled)
        assertTrue(frag().findPreference<Preference>("debug_log_state")!!.summary.toString().startsWith("Ausgeschaltet"))
    }
}
