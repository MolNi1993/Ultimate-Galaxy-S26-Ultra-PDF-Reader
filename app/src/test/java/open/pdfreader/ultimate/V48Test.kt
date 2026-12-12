package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import open.pdfreader.ultimate.i18n.trc
import open.pdfreader.ultimate.i18n.trp
import open.pdfreader.ultimate.io.LangDefaults
import open.pdfreader.ultimate.ui.HelpActivity
import open.pdfreader.ultimate.ui.Modules
import open.pdfreader.ultimate.ui.Onboarding
import open.pdfreader.ultimate.ui.OnboardingActivity
import open.pdfreader.ultimate.ui.SelMenu
import open.pdfreader.ultimate.ui.TextActions
import open.pdfreader.ultimate.ui.Tool
import open.pdfreader.ultimate.ui.ToolHelp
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
import java.util.concurrent.TimeUnit

/**
 * V48: Oberflächensprachen (Übersetzungstabellen, Platzhalter, Zusammenhang), Zusatzmodule,
 * Sprachwahl und Einführung beim ersten Start, Hilfe-Seite, sprachabhängige Voreinstellungen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V48Test {
    private lateinit var ctx: Context
    private val LANGS = listOf("en", "zh", "hi", "es", "fr", "ar", "bn", "pt", "ru", "ur")
    private val PLACEHOLDER = Regex("\\{\\d\\}|\\{[a-z][a-z0-9]*\\}|%(?:\\d+\\$)?[-+0,#]*\\d*(?:\\.\\d+)?[sdfx]")

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear().commit()
        Modules.init(ctx)
    }
    @After fun done() {
        I18n.resetForTest(); I18n.init(ctx)
        Modules.set(ctx, Modules.LEARN, true); Modules.set(ctx, Modules.AI_SHARE, true)
    }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun lines(name: String) = ctx.assets.open("i18n/$name.txt").bufferedReader(Charsets.UTF_8).readLines()
    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView && v.visibility == View.VISIBLE) out.add(v.text.toString())
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }
    private fun <T : View> find(v: View, tag: String): T? {
        if (v.tag == tag) @Suppress("UNCHECKED_CAST") return v as T
        if (v is ViewGroup) for (i in 0 until v.childCount) find<T>(v.getChildAt(i), tag)?.let { return it }
        return null
    }

    /** Jede Sprachdatei hat genau eine Zeile je Schlüssel; nichts fehlt; Platzhalter und Ränder stimmen mit dem Deutschen überein. */
    @Test fun tablesAreCompleteAndConsistent() {
        val keys = lines("keys").map(I18n::unescape)
        assertTrue("Schlüssel: ${keys.size}", keys.size > 2000)
        val pub = lines("de_public")
        assertEquals(keys.size, pub.size)
        val en = lines("en")
        for (lang in LANGS) {
            val t = lines(lang)
            assertEquals("Zeilenzahl $lang", keys.size, t.size)
            var empty = 0
            for (i in keys.indices) {
                val k = keys[i]; val v = I18n.unescape(t[i])
                if (v.isEmpty()) { if (en[i].isNotEmpty()) empty++; continue }
                val src = k.substringAfter(I18n.CONTEXT_SEPARATOR)
                assertEquals("Platzhalter $lang Zeile ${i + 1}: $v", PLACEHOLDER.findAll(src).map { it.value }.sorted().toList(), PLACEHOLDER.findAll(v).map { it.value }.sorted().toList())
                assertEquals("Zeilenumbrüche $lang Zeile ${i + 1}", src.count { it == '\n' }, v.count { it == '\n' })
                assertEquals("Leerzeichen vorn $lang Zeile ${i + 1}", src.length - src.trimStart(' ').length, v.length - v.trimStart(' ').length)
                assertEquals("Leerzeichen hinten $lang Zeile ${i + 1}", src.length - src.trimEnd(' ').length, v.length - v.trimEnd(' ').length)
            }
            assertEquals("fehlende Übersetzungen $lang", 0, empty)
        }
        // öffentliche deutsche Fassung: gleiche Platzhalter, kein Verweis auf den S-Pen oder andere Produkte
        for (i in keys.indices) {
            val v = I18n.unescape(pub[i]); if (v.isEmpty()) continue
            assertEquals("Platzhalter de_public Zeile ${i + 1}", PLACEHOLDER.findAll(keys[i]).map { it.value }.sorted().toList(), PLACEHOLDER.findAll(v).map { it.value }.sorted().toList())
            assertFalse(v, v.contains("S-Pen") || v.contains("Xodo"))
        }
    }

    /** Deutsch ist die Ausgangssprache (unverändert); andere Sprachen kommen aus der Tabelle, sonst Englisch, sonst Deutsch. */
    @Test fun lookupFormatContextAndFallback() {
        assertEquals("de", I18n.lang)
        assertEquals("Seite 3 von 20", tr("Seite {1} von {2}", 3, 20))
        assertEquals("Abbrechen", tr("Abbrechen"))
        assertEquals("Stift", trc("Werkzeug", "Stift"))
        I18n.load(ctx, "en")
        assertEquals("Cancel", tr("Abbrechen"))
        assertEquals("Settings", tr("Einstellungen"))
        assertEquals("Pen", trc("Werkzeug", "Stift"))
        assertEquals("Stylus", tr("Stift"))
        assertEquals("Dot", trc("Werkzeug", "Punkt"))
        assertEquals("ohne Übersetzung bleibt der Ausgangstext", "Ein Text ohne Übersetzung", tr("Ein Text ohne Übersetzung"))
        assertEquals("unbekannter Zusammenhang → Übersetzung des Textes", "Cancel", trc("Irgendwo", "Abbrechen"))
        assertTrue(I18n.matches(tr("„{1}“ rückgängig gemacht.", "Seiten gelöscht"), "„{1}“ rückgängig gemacht."))
        assertFalse(I18n.matches(tr("Markierung gelöscht"), "„{1}“ rückgängig gemacht."))
        // Platzhalter dürfen in der Übersetzung an anderer Stelle stehen
        I18n.setForTest("xx", mapOf("{1} von {2}" to "{2} / {1}"))
        assertEquals("20 / 3", tr("{1} von {2}", 3, 20))
        // Text, der mit den eingebetteten Schriften in eine PDF geschrieben wird: nur lateinische Schrift, sonst Englisch
        I18n.load(ctx, "fr"); assertNotEquals("ENTWURF", trp("ENTWURF")); val fr = trp("ENTWURF")
        I18n.load(ctx, "en"); val en = trp("ENTWURF"); assertEquals("DRAFT", en); assertNotEquals(en, fr)
        for (l in listOf("zh", "hi", "ar", "bn", "ru", "ur")) { I18n.load(ctx, l); assertEquals(l, "DRAFT", trp("ENTWURF")); assertNotEquals(l, "Cancel", tr("Abbrechen")) }
        assertTrue(I18n.isRtl)
        I18n.load(ctx, "de"); assertFalse(I18n.isRtl)
        assertEquals(11, I18n.LANGS.size)
    }

    /** Sprachabhängige Voreinstellungen folgen der Oberflächensprache, solange sie niemand geändert hat. */
    @Test fun languageDependentDefaults() {
        I18n.load(ctx, "de"); assertEquals("https://www.google.de/search?q=a%20b", TextActions.searchUrl("a b"))
        I18n.load(ctx, "es"); assertEquals("https://www.google.com/search?q=a%20b", TextActions.searchUrl("a b"))
        assertEquals("www.google.com", LangDefaults.searchHost())
        // eigene Standardtexte nur, wenn der Ordner private/assets beim Bauen vorhanden war – sonst der neutrale, übersetzte Text
        assertTrue(TextActions.PROMPT_SHARE.isNotBlank()); assertTrue(TextActions.PROMPT_ANNOTATIONS.isNotBlank())
    }

    /** Zusatzmodule: ausgeschaltet erscheinen die Werkzeuge in keiner Leiste, keiner Liste und keinem Menü. */
    @Test fun modulesHideSpecialTools() {
        val learn = setOf(Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION, Tool.SPOILER)
        assertTrue(Modules.learn); assertTrue(Modules.aiShare)
        assertTrue(Toolbars.all(ctx).first { it.name == "Annotieren" }.tools.containsAll(listOf(Tool.VOCAB, Tool.ORIGINAL, Tool.EXPRESSION)))
        assertTrue(Toolbars.all(ctx).first { it.name == "Einfügen" }.tools.contains(Tool.SPOILER))
        assertTrue(ToolHelp.tools().containsAll(learn))
        Modules.set(ctx, Modules.LEARN, false)
        assertFalse(Modules.learn)
        for (bar in Toolbars.all(ctx) + Toolbars.explain()) assertTrue(bar.name, bar.tools.none { it in learn })
        assertTrue(Toolbars.all(ctx).first { it.name == "Annotieren" }.tools.contains(Tool.HIGHLIGHT))
        assertTrue(ToolHelp.tools().none { it in learn })
        assertTrue(SelMenu.TOOLS.none { val t = it.tool; t != null && t in learn })
        assertTrue(Modules.visible(Tool.HIGHLIGHT)); assertFalse(Modules.visible(Tool.SPOILER))
        Modules.set(ctx, Modules.LEARN, true)
        assertTrue(Toolbars.all(ctx).first { it.name == "Stifte" }.tools.contains(Tool.VOCAB))
        Modules.set(ctx, Modules.AI_SHARE, false); assertFalse(Modules.aiShare)
        assertFalse(PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(Modules.AI_SHARE, true))
    }

    /** Einführung: Seiten, Einrichten (Stift/Finger, Zusatzmodule), Abschluss; die Sprachwahl nur in der öffentlichen Ausführung. */
    @Test fun introductionAndSetup() {
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        assertEquals(5, Onboarding.pages().size)
        val c = Robolectric.buildActivity(OnboardingActivity::class.java, Intent(ctx, OnboardingActivity::class.java).putExtra(Onboarding.EXTRA_INTRO_ONLY, true)).setup()
        val a = c.get(); idle()
        val root = a.findViewById<View>(android.R.id.content)
        assertTrue(texts(root).any { it == "Zwei Ansichten für jede PDF" })
        fun next() { val b = allTextViews(root).first { it.text.toString() == "Weiter" || it.text.toString() == "Los geht's" }; b.performClick(); idle() }
        repeat(5) { next() }
        assertTrue(texts(root).any { it == "Einrichten" })
        val stylus = find<SwitchCompat>(root, "stylus")!!; val learn = find<SwitchCompat>(root, "learn")!!; val ai = find<SwitchCompat>(root, "aishare")!!
        stylus.isChecked = false; learn.isChecked = false; ai.isChecked = true
        next()
        assertTrue(a.isFinishing)
        assertTrue(sp.getBoolean(Onboarding.INTRO_DONE, false))
        assertTrue("ohne Stift zeichnet der Finger", sp.getBoolean("finger_draw", false))
        assertFalse(Modules.learn); assertTrue(Modules.aiShare)
        // unter Test und in der privaten Ausführung leitet der Startbildschirm nicht um
        assertFalse(Onboarding.redirect(a))
    }

    private fun allTextViews(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out.add(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) allTextViews(v.getChildAt(i), out)
        return out
    }

    /** Hilfe-Seite: alle Bereiche, in jeder Sprache vollständig übersetzt. */
    @Test fun helpPageInEveryLanguage() {
        val german = HelpActivity.sections()
        assertEquals(11, german.size)
        val a = Robolectric.buildActivity(HelpActivity::class.java).setup().get(); idle()
        val shown = texts(a.findViewById(android.R.id.content))
        assertTrue(shown.contains("Hilfe und Funktionsübersicht")); assertTrue(shown.contains("Erste Schritte")); assertTrue(shown.contains("Wenn etwas nicht klappt"))
        for (lang in LANGS) {
            I18n.load(ctx, lang)
            val s = HelpActivity.sections()
            for (i in german.indices) {
                assertNotEquals("$lang Titel $i", german[i].first, s[i].first)
                for (j in german[i].second.indices) assertNotEquals("$lang Bereich $i Zeile $j", german[i].second[j], s[i].second[j])
            }
            val p = Onboarding.pages()
            I18n.load(ctx, "de"); val d = Onboarding.pages()
            for (i in d.indices) { assertNotEquals(lang, d[i].first, p[i].first); assertNotEquals(lang, d[i].second, p[i].second) }
        }
    }
}
