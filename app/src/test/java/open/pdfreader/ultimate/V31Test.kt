package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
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
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Vocab
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.Translator
import open.pdfreader.ultimate.io.VocabOnline
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
import open.pdfreader.ultimate.ui.Slots
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.Toolbars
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V31: (1) Vokabel-Textmarker aufgeteilt in zwei Werkzeuge mit festen Farben: „V“ (Vokabel) und „O“ (Original 1 zu 1).
 * (2) Eigene Gruppe „Vokabel- und Original-Textmarker“ in den Anmerkungseinstellungen. (3) Mistral als dritte
 * Übersetzungsoption und erster Ersatz vor Google. (4) „Exportiere annotierte Seiten“ am Ende von „Exportieren“.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V31Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }
    private val origVocab = VocabOnline.transport
    private val origTr = Translator.transport
    private val YELLOW = Prefs.PALETTE[0]
    private val GREEN = Prefs.PALETTE[1]
    private val ORANGE = Prefs.PALETTE[4]

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        VocabOnline.transport = { _ -> """{"error":{"code":"missingtitle"}}""" }
        Vocab.dict(ctx)
    }
    @After fun done() { VocabOnline.transport = origVocab; Translator.transport = origTr }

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

    private fun pdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            PDPageContentStream(d, p).use { cs ->
                val lines = listOf(
                    "L'information a été relayée par la presse régionale.",
                    "Les attributions du ministre ont changé depuis lundi.",
                    "Les habitants dorment.",
                    "Il marche tranquillement.",
                    "Les rivières débordent souvent.",
                )
                var y = 780f
                for (l in lines) { cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 12f); cs.newLineAtOffset(60f, y); cs.showText(l); cs.endText(); y -= 40f }
            }
            d.save(f)
        }
        return f
    }
    private fun open(f: File): ReaderActivity {
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil { a.session?.opened == true })
        a.setPageMode(false); idle(300)
        assertTrue(waitUntil(30) { a.reader.childCount > 0 })
        return a
    }
    private fun mark(a: ReaderActivity, word: String): Mark {
        val o = a.session!!.rd.text.indexOf(word).also { assertTrue("„$word“", it >= 0) }
        return a.session!!.createFromDrag(o, o + word.length)!!
    }
    private fun cur(a: ReaderActivity, m: Mark) = a.session!!.marks.first { it.id == m.id }
    private fun rgb(c: Int) = c and 0xFFFFFF

    // ==================================================================== Punkt 1: zwei Werkzeuge mit festen Farben

    @Test fun vocabAndOriginalHighlighters() {
        // zwei Werkzeuge, beide Textmarker, direkt hinter dem Textmarker; keine Farbvoreinstellungen
        for (t in listOf(Tool.VOCAB, Tool.ORIGINAL)) { assertEquals(MarkType.HIGHLIGHT, t.markType); assertFalse(t.pageOnly); assertFalse(Slots.has(t)) }
        assertEquals("Vokabel-Textmarker", Tool.VOCAB.label); assertEquals("Original-Textmarker", Tool.ORIGINAL.label)
        for (bar in listOf("Annotieren", "Stifte")) {
            val l = Toolbars.BUILTIN.first { it.name == bar }.tools
            assertEquals(bar, listOf(Tool.HIGHLIGHT, Tool.VOCAB, Tool.ORIGINAL), l.subList(l.indexOf(Tool.HIGHLIGHT), l.indexOf(Tool.HIGHLIGHT) + 3))
        }
        val pr = Prefs(ctx)
        // Übernahme aus V29/V30: Schalter „tool_vocab“ → Vokabel-Textmarker
        sp.edit().putBoolean("tool_vocab", true).commit()
        assertEquals("vocab", pr.textToolKind)
        sp.edit().remove("tool_vocab").commit()
        assertEquals("highlight", pr.textToolKind)

        val a = open(pdf("V31_Werkzeuge.pdf"))
        val s = a.session!!
        // feste Farbe: ein Versuch, die Farbe des Werkzeugs zu ändern, bleibt wirkungslos
        a.styles.set(Tool.VOCAB, a.styles.get(Tool.VOCAB).copy(color = GREEN))
        assertEquals(rgb(YELLOW), rgb(a.styles.get(Tool.VOCAB).color))
        assertEquals(rgb(ORANGE), rgb(a.styles.get(Tool.ORIGINAL).color))

        a.showToolbar(Toolbars.FAVORITES); idle(200)
        val v = views(a.window.decorView).firstOrNull { it.contentDescription == "Vokabel-Textmarker" && it.isShown }
        val o = views(a.window.decorView).firstOrNull { it.contentDescription == "Original-Textmarker" && it.isShown }
        assertNotNull("V in der Leiste", v); assertNotNull("O in der Leiste", o)

        // V: immer Vokabel (auch im Modus „Markierter Text“), immer Gelb
        v!!.performClick(); idle(100)
        assertEquals(Tool.VOCAB, a.activeTool); assertEquals("vocab", pr.textToolKind)
        shot(a.window.decorView, "v31_01_v_und_o.png")
        assertEquals("text", pr.noteMode)
        val m1 = mark(a, "relayée")
        assertEquals("relayer", cur(a, m1).note); assertFalse(cur(a, m1).noteAuto); assertEquals(rgb(YELLOW), rgb(cur(a, m1).color))
        // Umfärben ändert die Anmerkung nicht mehr – und nicht die feste Werkzeugfarbe
        s.recolor(cur(a, m1), GREEN); idle(50)
        assertEquals("relayer", cur(a, m1).note)
        val m2 = mark(a, "rivières")
        assertEquals(rgb(YELLOW), rgb(cur(a, m2).color)); assertEquals("rivière", cur(a, m2).note)

        // O: immer Text 1 zu 1, immer Orange – auch wenn „Anmerkung beim Markieren“ = Vokabel
        sp.edit().putString("note_mode", "vocab").commit()
        o!!.performClick(); idle(100)
        assertEquals(Tool.ORIGINAL, a.activeTool); assertEquals("original", pr.textToolKind)
        val m3 = mark(a, "attributions")
        assertTrue(cur(a, m3).noteAuto); assertEquals(rgb(ORANGE), rgb(cur(a, m3).color))
        // „Annotierten Text in Notiz kopieren“ aus → Text steht ausdrücklich in der Anmerkung
        sp.edit().putBoolean("copy_to_note", false).commit()
        val m4 = mark(a, "habitants")
        assertEquals(MarkText.of(s.rd, cur(a, m4)), cur(a, m4).note); assertFalse(cur(a, m4).noteAuto)
        sp.edit().putBoolean("copy_to_note", true).putString("note_mode", "text").commit()

        // S-Pen markiert automatisch (kein Werkzeug gewählt): mit dem zuletzt gewählten Textwerkzeug (hier O)
        a.activeTool = null; a.buildToolRow(); idle(50)
        assertTrue(a.penHighlights)
        val m5 = s.createAt(s.rd.text.indexOf("tranquillement"))!!
        assertTrue(cur(a, m5).noteAuto); assertEquals(rgb(ORANGE), rgb(cur(a, m5).color))

        // Farbe nur in den Einstellungen änderbar
        sp.edit().putString("vocab_tool_vocab_color", GREEN.toString()).commit()
        assertEquals(rgb(GREEN), rgb(a.styles.get(Tool.VOCAB).color))
        a.selectTool(Tool.VOCAB); idle(50)
        val m6 = mark(a, "ministre")
        assertEquals(rgb(GREEN), rgb(cur(a, m6).color)); assertEquals("ministre", cur(a, m6).note)

        // normaler Textmarker unverändert (Farbe frei, Anmerkung = markierter Text)
        a.selectTool(Tool.HIGHLIGHT); idle(50)
        assertEquals("highlight", pr.textToolKind)
        a.styles.set(Tool.HIGHLIGHT, a.styles.get(Tool.HIGHLIGHT).copy(color = 0xFF4E7DE9.toInt())); a.syncTextTool(Tool.HIGHLIGHT)
        val m7 = mark(a, "dorment")
        assertTrue(cur(a, m7).noteAuto); assertEquals(rgb(0xFF4E7DE9.toInt()), rgb(cur(a, m7).color))
    }

    @Test fun favoritesMigrationAndPenToolList() {
        // Neuinstallation: beide Werkzeuge in den Favoriten
        assertEquals(listOf(Tool.HIGHLIGHT, Tool.VOCAB, Tool.ORIGINAL), Toolbars.favorites(ctx).take(3))
        // vor V29 gespeichert → V und O hinter den Textmarker
        sp.edit().clear().putString("fav_tools", "[\"HIGHLIGHT\",\"PEN\",\"ERASER\"]").commit()
        assertEquals(listOf(Tool.HIGHLIGHT, Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION, Tool.PEN, Tool.ERASER), Toolbars.favorites(ctx))  // V45: Ausdruck-Textmarker
        // aus V29/V30 (Vokabel-Textmarker schon da) → O direkt dahinter, einmalig
        sp.edit().clear().putString("fav_tools", "[\"PEN\",\"HIGHLIGHT\",\"VOCAB\",\"ERASER\"]").putBoolean("fav_vocab_added", true).commit()
        assertEquals(listOf(Tool.PEN, Tool.HIGHLIGHT, Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION, Tool.ERASER), Toolbars.favorites(ctx))
        Toolbars.setFavorites(ctx, listOf(Tool.HIGHLIGHT, Tool.VOCAB))
        assertEquals("entfernt bleibt entfernt", listOf(Tool.HIGHLIGHT, Tool.VOCAB), Toolbars.favorites(ctx))
        // Werkzeug des Stifts: beide wählbar
        val vals = ctx.resources.getStringArray(R.array.pen_tool_values).toList()
        assertEquals(listOf("HIGHLIGHT", "VOCAB", "ORIGINAL"), vals.take(3))
        assertEquals(ctx.resources.getStringArray(R.array.pen_tool_labels).size, vals.size)
    }

    // ==================================================================== Punkt 2: eigene Gruppe in den Einstellungen

    @Test fun settingsSubsection() {
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val annot = root.findPreference<PreferenceGroup>("s_annot")!!
        val cat = annot.findPreference<PreferenceCategory>("c_vocab")!!
        assertEquals("Vokabel-, Original- und Ausdruck-Textmarker", cat.title)
        assertEquals(listOf("vocab_tool_info", "vocab_tool_vocab_color", "vocab_tool_copy_color", "vocab_tool_expr_color", "note_mode", "vocab_online", "vocab_info"),
            (0 until cat.preferenceCount).map { cat.getPreference(it).key })
        assertEquals("Farbe des Vokabel-Textmarkers (V)", cat.findPreference<ListPreference>("vocab_tool_vocab_color")!!.title)
        assertEquals("Farbe des Original-Textmarkers (O)", cat.findPreference<ListPreference>("vocab_tool_copy_color")!!.title)
        // die allgemeine Gruppe „Anmerkungen“ enthält sie nicht mehr; Gruppe steht vor „Gestaltung des Anmerkungsexports“
        val first = annot.getPreference(0) as PreferenceCategory
        assertEquals("Anmerkungen", first.title)
        assertNull(first.findPreference<Preference>("note_mode")); assertNull(first.findPreference<Preference>("vocab_tool_vocab_color"))
        val titles = (0 until annot.preferenceCount).map { annot.getPreference(it).title.toString() }
        assertTrue(titles.toString(), titles.indexOf("Vokabel-, Original- und Ausdruck-Textmarker") in 1 until titles.indexOf("Gestaltung des Anmerkungsexports"))

        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_annot")!!.performClick(); idle(300)
        val v = frag().findPreference<ListPreference>("vocab_tool_vocab_color")!!
        val c = frag().findPreference<ListPreference>("vocab_tool_copy_color")!!
        assertEquals("Gelb", v.summary.toString()); assertEquals("Orange", c.summary.toString())
        // gleiche Farbe gewählt → die andere tauscht (die beiden Werkzeuge bleiben unterscheidbar)
        assertTrue(v.callChangeListener(ORANGE.toString())); v.value = ORANGE.toString(); idle(50)
        assertEquals(YELLOW.toString(), c.value)
        val lv = frag().listView
        val pos = (0 until lv.adapter!!.itemCount).firstOrNull { (lv.adapter as androidx.preference.PreferenceGroupAdapter).getItem(it)?.key == "c_vocab" } ?: 0
        (lv.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).scrollToPositionWithOffset(pos, 0); idle(200)
        shot(sa.window.decorView, "v31_02_einstellungen.png")
    }

    // ==================================================================== Punkt 3: Mistral vor Google

    private fun googleReply(t: String) = """[[["$t","x",null,null,10]],null,"fr"]"""
    private fun mistralReply(t: String, src: String = "fr") =
        JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant")
            .put("content", JSONObject().put("source", src).put("translation", t).toString())))).toString()

    @Test fun mistralTranslationAndFallbackOrder() {
        // Reihenfolge: gewählter Anbieter → Mistral → Google; ohne Schlüssel übersprungen; Luxemburgisch nur Google
        assertEquals(listOf("deepl", "mistral", "google"), Translator.order("deepl", "de", "k:fx", "m"))
        assertEquals(listOf("mistral", "google"), Translator.order("deepl", "de", "", "m"))
        assertEquals(listOf("google"), Translator.order("deepl", "de", "", ""))
        assertEquals(listOf("mistral", "google"), Translator.order("mistral", "de", "", "m"))
        assertEquals(listOf("google", "mistral"), Translator.order("google", "de", "", "m"))
        assertEquals(listOf("google"), Translator.order("mistral", "lb", "", "m"))

        // Mistral: Anfrage und Antwort
        var seen: Triple<String, Map<String, String>, String>? = null
        Translator.transport = { url, h, body -> seen = Triple(url, h, body); mistralReply("Die Flüsse treten oft über die Ufer.") }
        val r = Translator.translate("Les rivières débordent souvent.", "de", "mistral", mistralKey = "abc")
        assertEquals("Die Flüsse treten oft über die Ufer.", r.text); assertEquals("fr", r.source); assertEquals("Mistral", r.provider); assertNull(r.fallbackNote)
        assertEquals("https://api.mistral.ai/v1/chat/completions", seen!!.first)
        assertEquals("Bearer abc", seen!!.second["Authorization"])
        val req = JSONObject(seen!!.third)
        assertEquals(Translator.MISTRAL_MODEL, req.getString("model"))
        assertEquals("json_object", req.getJSONObject("response_format").getString("type"))
        val msgs = req.getJSONArray("messages")
        assertTrue(msgs.getJSONObject(0).getString("content").contains("into German"))
        assertEquals("Les rivières débordent souvent.", msgs.getJSONObject(1).getString("content"))

        // DeepL-Kontingent erschöpft → Mistral übernimmt
        val calls = ArrayList<String>()
        Translator.transport = { url, _, _ ->
            calls.add(url)
            when {
                url.contains("deepl") -> throw Translator.HttpError(456, "Monatskontingent von DeepL aufgebraucht")
                url.contains("mistral") -> mistralReply("Hallo")
                else -> googleReply("Hallo (Google)")
            }
        }
        val r2 = Translator.translate("Bonjour", "de", "deepl", "k:fx", "m")
        assertEquals("Mistral", r2.provider); assertEquals("Hallo", r2.text)
        assertTrue(r2.fallbackNote!!.contains("DeepL: Monatskontingent"))
        // Mistral erschöpft (429) → Google
        calls.clear()
        Translator.transport = { url, _, _ ->
            calls.add(url)
            if (url.contains("mistral")) throw Translator.HttpError(429, "Zu viele Anfragen bzw. Kontingent erschöpft") else googleReply("Hallo (Google)")
        }
        val r3 = Translator.translate("Bonjour", "de", "mistral", mistralKey = "m")
        assertEquals("Google Übersetzer", r3.provider); assertEquals("Hallo (Google)", r3.text)
        assertEquals(2, calls.size); assertTrue(calls[0].contains("mistral")); assertTrue(calls[1].contains("googleapis"))
        // DeepL gewählt, aber kein Schlüssel und kein Mistral-Schlüssel → Google, mit Hinweis
        val r4 = Translator.translate("Bonjour", "de", "deepl")
        assertEquals("Google Übersetzer", r4.provider); assertEquals("DeepL: kein Schlüssel", r4.fallbackNote)
        // Modell nicht verfügbar → kleineres Mistral-Modell
        val models = ArrayList<String>()
        Translator.transport = { _, _, body -> val m = JSONObject(body).getString("model"); models.add(m)
            if (m == Translator.MISTRAL_MODEL) throw Translator.HttpError(400, "Fehler 400") else mistralReply("Gut") }
        assertEquals("Gut", Translator.translate("Bien", "de", "mistral", mistralKey = "m").text)
        // V47: nächstkleineres Modell ist Medium (Large → Medium → Small)
        assertEquals(listOf(Translator.MISTRAL_MODEL, open.pdfreader.ultimate.io.KiClient.MEDIUM_MODEL), models)
        // alle scheitern → Fehler des letzten
        Translator.transport = { _, _, _ -> throw java.io.IOException("keine Verbindung") }
        try { Translator.translate("Bien", "de", "mistral", mistralKey = "m"); fail() } catch (e: java.io.IOException) { assertEquals("keine Verbindung", e.message) }

        // Einstellungen: dritte Option; Schlüssel eingetragen → Mistral wird Anbieter (statt Google)
        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_translate")!!.performClick(); idle(300)
        val prov = frag().findPreference<ListPreference>("translate_provider")!!
        assertEquals(listOf("deepl", "mistral", "google"), prov.entryValues.map { it.toString() })
        assertEquals("google", prov.value)
        val key = frag().findPreference<androidx.preference.EditTextPreference>("mistral_key")!!
        assertTrue(key.callChangeListener("abc")); key.text = "abc"; idle(50)
        assertEquals("mistral", prov.value)
        assertEquals("abc", Prefs(ctx).mistralKey)
        shot(sa.window.decorView, "v31_03_uebersetzen.png")
    }

    // ==================================================================== Punkt 4: Export-Untermenü

    @Test fun exportAnnotatedPagesIsLast() {
        val a = open(pdf("V31_Export.pdf"))
        a.setPageMode(true); idle(200)
        a.chrome.overflowSheet(); idle(200)
        val sheet = ShadowDialog.getLatestDialog()
        val row = views(sheet.window!!.decorView).first { it is TextView && it.text.toString() == "Exportieren" && it.isShown }
        var v: View = row
        while (!v.hasOnClickListeners() && v.parent is View) v = v.parent as View
        v.performClick(); idle(200)
        val t = texts(ShadowDialog.getLatestDialog().window!!.decorView)
        val iLast = t.indexOf("Exportiere annotierte Seiten")
        assertTrue(t.toString(), iLast > t.indexOf("Neue leere PDF …") && t.indexOf("Neue leere PDF …") > t.indexOf("Identische Kopie"))
        shot(ShadowDialog.getLatestDialog().window!!.decorView, "v31_04_exportieren.png")
    }
}
