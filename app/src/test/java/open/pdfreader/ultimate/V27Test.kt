package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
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
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.Vocab
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.VocabOnline
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
import open.pdfreader.ultimate.ui.SettingsActivity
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
import org.robolectric.shadows.ShadowPopupMenu
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * V27: (1) „Zu Vokabel umwandeln“ – markiertes Wort → Grundform in der Anmerkung (offline, sonst Wiktionary);
 * (2) Einstellungen › Anmerkungen › „Anmerkung beim Markieren“: bisheriger Modus oder automatisch als Vokabel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V27Test {
    private lateinit var ctx: Context
    private val out = File("build/test-out").apply { mkdirs() }
    private val origTransport = VocabOnline.transport
    private val online = ArrayList<String>()

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).commit()
        TabStore.clear(ctx)
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        // kein echtes Netz im Test: nur „zorglubent“ ist „online“ bekannt
        VocabOnline.transport = { url ->
            online.add(url)
            if (url.endsWith("page=zorglubent")) """{"parse":{"title":"zorglubent","wikitext":"== {{langue|fr}} ==\n=== {{S|verbe|fr|flexion}} ===\n{{fr-verbe-flexion|zorgluber|ind.p.3p=oui}}\n'''zorglubent''' {{pron|zɔʁ.ɡlyb|fr}}\n# ''Troisième personne du pluriel du présent de l’indicatif de'' [[zorgluber]]."}}"""
            else """{"error":{"code":"missingtitle","info":"The page you specified doesn't exist."}}"""
        }
    }
    @After fun done() { VocabOnline.transport = origTransport }

    private val sp get() = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun idle(ms: Long = 25) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun shot(root: View, name: String) {
        val b = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private val dict by lazy { Vocab.dict(ctx) }
    private fun v(text: String, before: String = "") = Vocab.convert(dict, text, before)

    // ==================================================================== Punkt 1: Umwandlung

    @Test fun convertsWordsToTheirBaseForm() {
        assertTrue(dict.size > 200_000)
        // Beispiele aus der Anfrage
        assertEquals("s'étaler", v("S'étale")!!.text)
        assertEquals("relayer", v("relayé")!!.text)
        assertEquals("attribution", v("attributions")!!.text)
        assertTrue(v("S'étale")!!.found)
        // weitere Formen
        assertEquals("s'étaler", v("S’étale")!!.text)               // typografischer Apostroph
        assertEquals("s'étaler", v("se sont étalés")!!.text)
        assertEquals("s'étaler", v("ne s'étale pas")!!.text)
        assertEquals("se laver", v("nous nous lavons")!!.text)
        assertEquals("se laver", v("me lave")!!.text)
        assertEquals("s'habiller", v("s'habillent")!!.text)
        assertEquals("se hâter", v("se hâte")!!.text)
        assertEquals("relayer", v("a été relayée")!!.text)
        assertEquals("relayer", v("relayées,")!!.text)
        assertEquals("hôpital", v("hôpitaux")!!.text)
        assertEquals("hôpital", v("l'hôpital")!!.text)
        assertEquals("hôpital", v("les hôpitaux")!!.text)
        assertEquals("la maison", v("la Maison")!!.text)
        assertEquals("œil", v("yeux")!!.text)
        assertEquals("travail", v("travaux.")!!.text)
        assertEquals("prendre", v("prendrons")!!.text)
        assertEquals("aujourd'hui", v("aujourd’hui")!!.text)
        // Wortart aus dem Text davor
        assertEquals("laver", v("lave", "Il ")!!.text)
        assertEquals("lave", v("lave", "La ")!!.text)
        assertEquals("être", v("été", "il a ")!!.text)
        assertEquals("été", v("été", "pendant l'")!!.text)
        assertEquals("allée", v("allées", "les ")!!.text)
        assertEquals("aller", v("allées", "elles sont ")!!.text)
        assertEquals("commune", v("communes", "les ")!!.text)
        assertEquals("porte", v("porte", "la ")!!.text)
        assertEquals("porter", v("porte", "il ")!!.text)
        assertEquals("avion", v("avions", "des ")!!.text)
        // Wortgruppen bleiben (Satzanfang klein), unbekannte Wörter gelten als nicht gefunden
        v("Pour être financièrement serein")!!.let { assertEquals("pour être financièrement serein", it.text); assertFalse(it.found); assertNull(it.word) }
        v("zorglubent")!!.let { assertFalse(it.found); assertEquals("zorglubent", it.word); assertEquals("zorgluber", it.compose("zorgluber")) }
        v("s'zorglubent")?.let { assertEquals("se zorgluber", it.compose("zorgluber")) }
        assertFalse(v("=")!!.found)
        assertNull(v("   "))
    }

    @Test fun wiktionaryParserFindsLemma() {
        val plural = "== {{langue|fr}} ==\n=== {{S|nom|fr|flexion}} ===\n{{fr-rég|a.tʁi.by.sjɔ̃|s=attribution}}\n'''attributions''' {{pron|a.tʁi.by.sjɔ̃|fr}} {{f}}\n# ''Pluriel de'' [[attribution]].\n"
        assertEquals("attribution", VocabOnline.parse(plural, "attributions"))
        val part = "== {{langue|fr}} ==\n=== {{S|verbe|fr|flexion}} ===\n'''relayé''' {{pron|ʁə.le.je|fr}}\n# ''Participe passé masculin singulier de'' [[relayer]].\n"
        assertEquals("relayer", VocabOnline.parse(part, "relayé"))
        val verb = "== {{langue|fr}} ==\n=== {{S|verbe|fr|flexion}} ===\n{{fr-verbe-flexion|étaler|ind.p.1s=oui|ind.p.3s=oui}}\n'''étale'''\n# ''Troisième personne du singulier de l’indicatif présent de'' [[étaler]].\n"
        assertEquals("étaler", VocabOnline.parse(verb, "étale"))
        val lemma = "== {{langue|fr}} ==\n=== {{S|nom|fr}} ===\n'''policlinique''' {{f}}\n# Établissement de soins.\n== {{langue|en}} ==\n# ''Plural of'' [[x]]\n"
        assertEquals("policlinique", VocabOnline.parse(lemma, "policlinique"))
        assertNull(VocabOnline.parse("== {{langue|en}} ==\n=== {{S|nom|en}} ===\n", "word"))
        assertEquals("zorgluber", VocabOnline.lemma("zorglubent"))
        assertTrue(VocabOnline.url("s'étale").startsWith("https://fr.wiktionary.org/w/api.php?") && VocabOnline.url("s'étale").endsWith("page=s%27%C3%A9tale"))
    }

    // ==================================================================== in der App

    private fun pdf(name: String): File {
        val f = File(ctx.cacheDir, name)
        PDDocument().use { d ->
            val p = PDPage(PDRectangle.A4); d.addPage(p)
            PDPageContentStream(d, p).use { cs ->
                val lines = listOf(
                    "S'étale alors une nappe de pétrole sur la côte.",
                    "L'information a été relayée par la presse régionale.",
                    "Les attributions du ministre ont changé depuis lundi.",
                    "Les gens zorglubent ici.",
                    "Une policlinique non programmée = die Ambulanz.",
                    "Les habitants dorment.",
                    "Il marche tranquillement.",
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
    private fun mark(a: ReaderActivity, word: String): Mark {
        val s = a.session!!
        val o = s.rd.text.indexOf(word)
        assertTrue("„$word“", o >= 0)
        return s.createFromDrag(o, o + word.length)!!
    }
    private fun noteOf(a: ReaderActivity, m: Mark) = a.session!!.marks.first { it.id == m.id }.let { if (it.noteAuto) null else it.note }

    @Test fun convertButtonInBothMarkMenus() {
        val a = open(pdf("V27_Knopf.pdf"))
        val s = a.session!!
        // bisheriger Modus: Notiz = markierter Text (automatisch)
        assertEquals("text", open.pdfreader.ultimate.io.Prefs(ctx).noteMode)
        val m1 = mark(a, "S'étale")
        assertTrue(s.marks.first { it.id == m1.id }.noteAuto)

        // Lesemodus: kleiner Pfeil der ausgewählten Markierung
        a.selection.select(s.marks.first { it.id == m1.id }); idle(150)
        a.selection.popupView.findViewById<View>(R.id.selMore).performClick(); idle(100)
        val popup = ShadowPopupMenu.getLatestPopupMenu()
        val items = (0 until popup.menu.size()).map { popup.menu.getItem(it).title.toString() }
        assertEquals(listOf("Websuche", "Zu Vokabel umwandeln", "Markierten Text kopieren", "Abflachen"), items)
        val item = (0 until popup.menu.size()).map { popup.menu.getItem(it) }.first { it.title == "Zu Vokabel umwandeln" }
        shadowOf(popup).onMenuItemClickListener.onMenuItemClick(item)
        assertTrue(waitUntil { noteOf(a, m1) != null })
        assertEquals("s'étaler", noteOf(a, m1))
        a.selection.clear(); idle(50)

        // Seitenansicht: ⋮ der ausgewählten Markierung
        a.setPageMode(true); idle(300)
        val probe = Bitmap.createBitmap(a.pages.width, a.pages.height, Bitmap.Config.ARGB_8888)
        assertTrue(waitUntil(30) { a.pages.draw(Canvas(probe)); a.pages.queue.cachedBase(a.pages.currentPage) != null })
        val m2 = mark(a, "relayée")
        a.selectPageMark(s.marks.first { it.id == m2.id }); idle(150)
        val more = a.barPage.moreItems.map { it.label }
        assertTrue(more.toString(), "Zu Vokabel umwandeln" in more)
        assertEquals(more.indexOf("Websuche") + 1, more.indexOf("Zu Vokabel umwandeln"))
        a.barPage.moreItems.first { it.label == "Zu Vokabel umwandeln" }.action(); idle()
        assertTrue(waitUntil { noteOf(a, m2) != null })
        assertEquals("relayer", noteOf(a, m2))
        val m3 = mark(a, "attributions")
        a.vocabMark(s.marks.first { it.id == m3.id })
        assertTrue(waitUntil { noteOf(a, m3) != null })
        assertEquals("attribution", noteOf(a, m3))
        // unbekannt offline → Wiktionary
        val m4 = mark(a, "zorglubent")
        a.vocabMark(s.marks.first { it.id == m4.id })
        assertTrue(waitUntil { noteOf(a, m4) != null })
        assertEquals("zorgluber", noteOf(a, m4))
        assertTrue(online.any { it.endsWith("page=zorglubent") })
        // Wortgruppe → bereinigter Text als Anmerkung
        val m5 = mark(a, "Une policlinique non programmée")
        a.vocabMark(s.marks.first { it.id == m5.id })
        assertTrue(waitUntil { noteOf(a, m5) != null })
        assertEquals("une policlinique non programmée", noteOf(a, m5))
        // Online aus → keine Anfrage
        sp.edit().putBoolean("vocab_online", false).commit()
        online.clear()
        val m6 = mark(a, "habitants")
        a.vocabMark(s.marks.first { it.id == m6.id }); assertTrue(waitUntil { noteOf(a, m6) != null })
        assertEquals("habitant", noteOf(a, m6))
        assertTrue(online.isEmpty())
    }

    @Test fun vocabModeConvertsAutomaticallyWhenMarking() {
        // Punkt 2: Einstellung unter „Anmerkungen“
        val root = PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val g = root.findPreference<PreferenceGroup>("s_annot")!!
        val mode = g.findPreference<ListPreference>("note_mode")!!
        assertEquals("Anmerkung der übrigen Textwerkzeuge", mode.title)
        assertEquals(listOf("text", "vocab"), mode.entryValues.map { it.toString() })
        assertEquals("Markierter Text (bisheriger Modus)", mode.entries[0].toString())
        assertEquals("text", mode.value ?: "text")
        assertNotNull(g.findPreference<Preference>("vocab_online"))

        val sa = Robolectric.buildActivity(SettingsActivity::class.java).setup().get(); idle(200)
        fun frag() = sa.supportFragmentManager.fragments.filterIsInstance<PreferenceFragmentCompat>().last()
        frag().findPreference<Preference>("s_annot")!!.performClick(); idle(300)
        frag().findPreference<ListPreference>("note_mode")!!.value = "vocab"; idle(100)
        shot(sa.window.decorView, "v27_01_einstellung_anmerkung.png")
        assertTrue(open.pdfreader.ultimate.io.Prefs(ctx).vocabMode)

        // Wörterbuch noch nicht geladen → Grundform kommt kurz danach
        Vocab.unload()
        val a = open(pdf("V27_Auto.pdf"))
        val s = a.session!!
        val m1 = mark(a, "attributions")
        assertTrue(waitUntil { noteOf(a, m1) != null })
        assertEquals("attribution", noteOf(a, m1))
        // Wörterbuch geladen → sofort, in einem Schritt (ein Rückgängig entfernt die Markierung)
        assertNotNull(Vocab.loaded)
        val m2 = mark(a, "S'étale")
        assertEquals("s'étaler", s.marks.first { it.id == m2.id }.note)
        assertFalse(s.marks.first { it.id == m2.id }.noteAuto)
        val n = s.marks.size
        s.undo(); idle(100)
        assertEquals(n - 1, s.marks.size)
        // Stift-Strich (Lesemodus) ebenfalls
        val o = s.rd.text.indexOf("relayée")
        a.commitRange(o, o + 7, "Stift"); idle(100)
        assertEquals("relayer", s.marks.first { it.start == o }.note)
        // unbekanntes Wort → Wiktionary im Hintergrund
        val m3 = mark(a, "zorglubent")
        assertTrue(waitUntil { noteOf(a, m3) != null })
        assertEquals("zorgluber", noteOf(a, m3))
        // Wortgruppe: automatisch keine Änderung (Notiz = markierter Text wie bisher)
        val m4 = mark(a, "non programmée")
        idle(500)
        assertTrue(s.marks.first { it.id == m4.id }.noteAuto)
        // von Hand geänderte Notiz wird nicht überschrieben
        Vocab.unload()
        val m5 = mark(a, "habitants")
        s.update(s.marks.first { it.id == m5.id }, s.marks.first { it.id == m5.id }.copy(note = "eigene Notiz", noteAuto = false))
        idle(1500)
        assertEquals("eigene Notiz", s.marks.first { it.id == m5.id }.note)
        a.selection.select(s.marks.first { it.start == o }); idle(150)
        shot(a.window.decorView, "v27_02_auto_vokabel.png")

        // bisheriger Modus wieder: Notiz bleibt automatisch der markierte Text
        sp.edit().putString("note_mode", "text").commit()
        val m6 = mark(a, "tranquillement")
        idle(300)
        assertTrue(s.marks.first { it.id == m6.id }.noteAuto)
    }
}
