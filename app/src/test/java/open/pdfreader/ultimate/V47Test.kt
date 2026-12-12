package open.pdfreader.ultimate

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import open.pdfreader.ultimate.core.AutoOutline
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.KiClient
import open.pdfreader.ultimate.io.KiClient.KiError
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.ReflowStore
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.Translator
import open.pdfreader.ultimate.ui.RasterizerFactory
import open.pdfreader.ultimate.ui.ReaderActivity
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
 * V47: Mistral wählt das Modell selbst (Large → Medium → Small), Fehler 402 (Kontingent aufgebraucht) wird erkannt,
 * Google Gemini antwortet, wenn Mistral ablehnt; dieselbe Modellreihenfolge beim Übersetzen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class V47Test {
    private lateinit var ctx: Context
    private val origTr = Translator.transport
    private val TIER = "This model is not available in your subscription tier."

    @Before fun init() {
        ctx = ApplicationProvider.getApplicationContext()
        PDFBoxResourceLoader.init(ctx)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear()
            .putBoolean("hint_shown", true).putBoolean("hint_v3", true).putBoolean("backups", false).putString("default_view", "page")
            .putBoolean("ki_notice_shown", true).putBoolean("ki_notice_gemini", true).commit()
        KiClient.attach(PreferenceManager.getDefaultSharedPreferences(ctx))
        TabStore.clear(ctx)
        ReflowStore(ctx).clear()
        RasterizerFactory.create = { PdfBoxRasterizer(it) }
        DocSession.knownPasswords.clear()
        DocSession.fastOpen = false
        KiClient.testTransport = null
    }
    @After fun done() { KiClient.testTransport = null; Translator.transport = origTr }

    private fun idle(ms: Long = 32) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun waitUntil(sec: Long = 60, c: () -> Boolean): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(sec)
        while (!c() && System.nanoTime() < end) { idle(); Thread.sleep(8) }
        return c()
    }
    private fun views(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i))) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private val msgs = listOf(KiClient.Msg("user", "Hallo"))

    /** Mistral wie im kostenlosen Plan: Large „nicht im Tarif“, Medium/Small 402. */
    private fun freeMistralExhausted(seen: MutableList<String>): (JSONObject) -> String = { req ->
        val m = req.getString("model"); seen.add(m)
        when {
            KiClient.lastUrl!!.contains("googleapis") -> "Antwort von Gemini"
            m == KiClient.DEFAULT_MODEL -> throw KiError("Mistral lehnt die Anfrage ab (403: $TIER).", 403, TIER)
            else -> throw KiError("Mistral: kostenloses Kontingent aufgebraucht bzw. kein Guthaben (402).", 402)
        }
    }

    @Test fun mistralPicksAvailableModelAndRemembersIt() {
        val seen = ArrayList<String>()
        KiClient.testTransport = { req ->
            val m = req.getString("model"); seen.add(m)
            if (m == KiClient.DEFAULT_MODEL) throw KiError("abgelehnt", 403, TIER) else "ok von $m"
        }
        val cfg = KiClient.Config(mistralKey = "m-schluessel-123456789", provider = KiClient.MISTRAL)
        assertEquals("ok von ${KiClient.MEDIUM_MODEL}", KiClient.chat(cfg, msgs))
        assertEquals(listOf(KiClient.DEFAULT_MODEL, KiClient.MEDIUM_MODEL), seen)
        assertEquals(KiClient.MEDIUM_MODEL, KiClient.lastModel)
        assertEquals("Mistral Medium", KiClient.label(KiClient.lastModel))
        // gemerkt: die nächste Anfrage beginnt gleich mit Medium
        seen.clear()
        KiClient.chat(cfg, msgs)
        assertEquals(listOf(KiClient.MEDIUM_MODEL), seen)
        assertEquals(KiClient.MEDIUM_MODEL, KiClient.remembered())
        // nach drei Tagen wird wieder bei Large begonnen
        assertNull(KiClient.remembered(now = System.currentTimeMillis() + 4L * 24 * 3600 * 1000))
        // ausdrücklich gewähltes Modell: es selbst, dann nur kleinere
        assertEquals(listOf(KiClient.MEDIUM_MODEL, KiClient.FALLBACK_MODEL), KiClient.chain(KiClient.MEDIUM_MODEL))
        assertEquals(listOf(KiClient.FALLBACK_MODEL), KiClient.chain(KiClient.FALLBACK_MODEL))
    }

    @Test fun quotaExhaustedSwitchesToGemini() {
        val seen = ArrayList<String>()
        KiClient.testTransport = freeMistralExhausted(seen)
        val cfg = KiClient.Config(mistralKey = "m-schluessel-123456789", geminiKey = "g-schluessel-123456789")
        assertEquals("Antwort von Gemini", KiClient.chat(cfg, msgs, json = true))
        // Large (Tarif) → Medium (402: Konto leer, Small wird nicht mehr versucht) → Gemini
        assertEquals(listOf(KiClient.DEFAULT_MODEL, KiClient.MEDIUM_MODEL, KiClient.GEMINI_CHAIN.first()), seen)
        assertEquals(KiClient.GEMINI, KiClient.lastProvider)
        assertEquals("Mistral: Kontingent aufgebraucht", KiClient.lastSwitchNote)
        assertTrue(KiClient.lastUrl!!.startsWith("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"))
        // Gemini: JSON nur über die Anweisung, kein response_format
        assertFalse(KiClient.lastRequest!!.has("response_format"))
        // Mistral wird für einige Stunden übersprungen – die nächste Anfrage geht direkt an Gemini
        seen.clear()
        assertEquals("Antwort von Gemini", KiClient.chat(cfg, msgs))
        assertEquals(1, seen.size)
        assertTrue(seen[0].startsWith("gemini"))
        assertNull(KiClient.lastSwitchNote)
    }

    @Test fun geminiModelFallbackAndErrors() {
        val seen = ArrayList<String>()
        KiClient.testTransport = { req ->
            val m = req.getString("model"); seen.add(m)
            if (m == "gemini-flash-latest") throw KiError("Gemini hat die Anfrage abgelehnt (404: models/gemini-flash-latest is not found).", 404) else "ok"
        }
        val cfg = KiClient.Config(mistralKey = "", geminiKey = "g-schluessel-123456789", provider = KiClient.AUTO)
        assertEquals(listOf(KiClient.GEMINI), KiClient.providers(cfg))
        assertEquals("ok", KiClient.chat(cfg, msgs))
        assertEquals(listOf("gemini-flash-latest", "gemini-3.8-flash"), seen)
        assertEquals("Gemini 3.8 Flash", KiClient.label(KiClient.lastModel))
        assertEquals("gemini-3.8-flash", KiClient.remembered(KiClient.GEMINI))
        // nur Mistral, Konto leer: klare Meldung
        KiClient.testTransport = { throw KiError("Mistral: kostenloses Kontingent aufgebraucht bzw. kein Guthaben (402).", 402) }
        try { KiClient.chat(KiClient.Config("m-schluessel-123456789", provider = KiClient.MISTRAL), msgs); fail() }
        catch (e: KiError) { assertEquals(402, e.code); assertTrue(e.message!!.contains("Kontingent aufgebraucht")) }
        // beide abgelehnt: Meldung nennt beide
        KiClient.testTransport = { throw KiError("abgelehnt", 401, "Invalid API Key") }
        try { KiClient.chat(KiClient.Config("m-schluessel-123456789", geminiKey = "g-schluessel-123456789"), msgs); fail() }
        catch (e: KiError) { assertTrue(e.message!!, e.message!!.contains("Mistral: abgelehnt") && e.message!!.contains("Gemini: abgelehnt")) }
        // Netzfehler (Code 0): kein Anbieterwechsel
        seen.clear()
        KiClient.testTransport = { req -> seen.add(req.getString("model")); throw KiError("Keine Internetverbindung.") }
        try { KiClient.chat(KiClient.Config("m-schluessel-123456789", geminiKey = "g-schluessel-123456789"), msgs); fail() } catch (_: KiError) {}
        assertEquals(1, seen.size)
    }

    @Test fun errorTextsOfBothProviders() {
        assertEquals("Unauthorized", KiClient.errorText("""{"detail":"Unauthorized"}"""))
        assertEquals(TIER, KiClient.errorText("""{"object":"error","message":"$TIER","type":"invalid_request_error","code":"3051"}"""))
        assertEquals("Quota exceeded for metric", KiClient.errorText("""[{"error":{"code":429,"message":"Quota exceeded for metric","status":"RESOURCE_EXHAUSTED"}}]"""))
        assertEquals("Bad key", KiClient.errorText("""{"error":{"message":"Bad key"}}"""))
        assertNull(KiClient.errorText("<html>"))
        // JSON in Text oder Codeblock (Gemini)
        val c = listOf(AutoOutline.Cand(0, "Kapitel", 0, 0, 10f, 1.8f, true, 0, true, ""))
        assertEquals("Neu", AutoOutline.applyKi(c, "Hier ist das Ergebnis:\n```json\n{\"keep\":[[0,1]],\"titles\":{\"0\":\"Neu\"}}\n```", 2)!!.single().title)
    }

    @Test fun translationTriesSmallerMistralModels() {
        val models = ArrayList<String>()
        Translator.transport = { url, _, body ->
            val m = JSONObject(body).getString("model"); models.add(m)
            if (url.contains("mistral") && m == KiClient.DEFAULT_MODEL) throw Translator.HttpError(403, "Zugriff verweigert (Schlüssel prüfen)")
            JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("content",
                JSONObject().put("source", "fr").put("translation", "Guten Tag").toString())))).toString()
        }
        val r = Translator.translate("Bonjour", "de", "mistral", mistralKey = "m-schluessel-123456789")
        assertEquals("Guten Tag", r.text)
        assertEquals("Mistral", r.provider)
        assertEquals(listOf(KiClient.DEFAULT_MODEL, KiClient.MEDIUM_MODEL), models)
        assertEquals(KiClient.MEDIUM_MODEL, KiClient.remembered())
    }

    @Test fun summaryFallsBackToGeminiInApp() {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
            .putString("mistral_key", "m-schluessel-123456789").putString("gemini_key", "g-schluessel-123456789").commit()
        val f = File(ctx.cacheDir, "V47_Gemini.pdf")
        PDDocument().use { d ->
            val pg = PDPage(PDRectangle.A4); d.addPage(pg)
            PDPageContentStream(d, pg).use { cs ->
                for (i in 0 until 12) { cs.beginText(); cs.setFont(PDType1Font.TIMES_ROMAN, 11f); cs.newLineAtOffset(50f, 760f - i * 14f)
                    cs.showText("La commune a inaugure une piste cyclable de huit kilometres, ligne ${i + 1}."); cs.endText() }
            }
            d.save(f)
        }
        val i = Intent(ctx, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf")
        val a = Robolectric.buildActivity(ReaderActivity::class.java, i).setup().get()
        assertTrue(waitUntil(120) { a.session?.opened == true })
        a.setPageMode(false); idle(300)
        val s = a.session!!
        assertTrue(waitUntil { s.reflowReady })
        val seen = ArrayList<String>()
        KiClient.testTransport = freeMistralExhausted(seen)
        val st = s.rd.text.indexOf("La commune")
        a.ki.summarizeSpan(open.pdfreader.ultimate.core.Span(st, s.rd.length)); idle(200)
        assertTrue(waitUntil { a.ki.lastSummary == "Antwort von Gemini" })
        idle(100)
        val d = a.ki.lastDialog!!
        assertTrue(texts(d.window!!.decorView).any { it.startsWith("Fertig · Gemini") && it.contains("Mistral: Kontingent aufgebraucht") })
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(100)
        val note = s.shapes.single { it.kind == ShapeKind.NOTE }
        assertEquals("KI (Gemini)", note.author)
        a.finish(); idle(50)
    }

    @Test fun keyDialogAndSettings() {
        val p = Prefs(ctx)
        assertEquals(KiClient.AUTO, p.kiModel)
        assertEquals(KiClient.AUTO, p.kiProvider)
        assertFalse(p.kiHasKey)
        p.geminiKey = " g-schluessel-123456789 "
        assertTrue(p.kiHasKey)
        assertEquals("g-schluessel-123456789", p.kiConfig().geminiKey)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putString("ki_provider", "mistral").commit()
        assertFalse(p.kiHasKey)
        val root = androidx.preference.PreferenceManager(ctx).inflateFromResource(ctx, R.xml.settings, null)
        val sc = root.findPreference<androidx.preference.PreferenceScreen>("s_ki")!!
        for (k in listOf("ki_provider", "mistral_key", "ki_model", "gemini_key", "ki_gemini_model")) assertNotNull(k, sc.findPreference(k))
        assertEquals("auto", sc.findPreference<androidx.preference.ListPreference>("ki_model")!!.entryValues.first().toString())
        assertEquals(open.pdfreader.ultimate.BuildConfig.APP_NAME, ctx.getString(R.string.app_name))
    }
}
