package open.pdfreader.ultimate.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.PreferenceManager
import open.pdfreader.ultimate.BuildConfig
import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.LangDefaults

/** V48: App neu starten, damit alle Texte (auch bereits angelegte Listen) in der neuen Sprache erscheinen. */
object AppRestart {
    fun restart(a: Activity) {
        if (I18n.underTest) { a.recreate(); return }
        val i = a.packageManager.getLaunchIntentForPackage(a.packageName) ?: Intent(a, MainActivity::class.java)
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        a.startActivity(i)
        a.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}

/**
 * V48: Erster Start der öffentlichen Ausführung – Sprachwahl, kurze Einführung, Einrichten (Stift oder Finger, Zusatzmodule).
 * Die Einführung lässt sich später über Einstellungen › Allgemein › Info erneut zeigen.
 */
object Onboarding {
    const val INTRO_DONE = "intro_done"
    const val EXTRA_INTRO_ONLY = "intro_only"

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)
    private fun askLanguage(ctx: Context) = BuildConfig.ASK_LANGUAGE_ON_FIRST_START && !I18n.languageChosen(ctx)
    private fun showIntro(ctx: Context) = BuildConfig.PUBLIC_EDITION && !sp(ctx).getBoolean(INTRO_DONE, false)

    /** Vom Startbildschirm aus: zuerst Sprachwahl bzw. Einführung zeigen? */
    fun redirect(a: Activity): Boolean {
        if (I18n.underTest || !(askLanguage(a) || showIntro(a))) return false
        a.startActivity(Intent(a, OnboardingActivity::class.java))
        a.finish()
        return true
    }

    /** Hat das Gerät einen aktiven Stift (S Pen o. Ä.)? Im Zweifel nein – dann gelten fingerfreundliche Voreinstellungen. */
    fun hasStylus(ctx: Context): Boolean = try {
        ctx.packageManager.hasSystemFeature("com.sec.feature.spen_usp") ||
            InputDevice.getDeviceIds().any { id ->
                val d = InputDevice.getDevice(id)
                d != null && !d.isVirtual && d.supportsSource(InputDevice.SOURCE_STYLUS) && !d.supportsSource(InputDevice.SOURCE_TOUCHSCREEN)
            }
    } catch (_: Exception) { false }

    /**
     * Öffentliche Ausführung, allererster Start (auch wenn die App zuerst über „Öffnen mit“ startet und die Einführung
     * noch nicht gezeigt hat): Auf Geräten ohne Stift zeichnet der Finger.
     */
    fun inputDefault(ctx: Context) {
        if (!BuildConfig.PUBLIC_EDITION || I18n.underTest || sp(ctx).contains("finger_draw")) return
        if (!hasStylus(ctx)) sp(ctx).edit().putBoolean("finger_draw", true).apply()
    }

    /** Voreinstellungen für die Bedienung mit oder ohne Stift. */
    fun applyInput(ctx: Context, stylus: Boolean) {
        sp(ctx).edit().putBoolean("finger_draw", !stylus).apply()
        DebugLog.i("Einrichten: Bedienung mit " + if (stylus) "Stift" else "Finger")
    }

    fun pages(): List<Pair<String, String>> = listOf(
        tr("Zwei Ansichten für jede PDF") to tr("Im Lesemodus fließt der Text wie in einem E-Book – Schriftgröße, Zeilenabstand und Farben sind frei wählbar. Die Seitenansicht zeigt die Originalseiten. Mit dem Knopf oben wechselt man jederzeit zwischen beiden; die Stelle bleibt erhalten."),
        tr("Markieren – auch im Lesemodus") to tr("Mit einem Stift über den Text fahren markiert ihn sofort; der Finger scrollt weiter. Ohne Stift: lange auf ein Wort drücken und „Markieren“ wählen. Der markierte Text steht automatisch als Notiz in der Anmerkung. Alle Markierungen sind echte PDF-Anmerkungen, die auch andere PDF-Programme anzeigen."),
        tr("Werkzeuge für die Seite") to tr("In der Seitenansicht stehen Leisten zum Annotieren, Zeichnen, Ausfüllen und Unterschreiben, für Formulare, zum Messen, Schwärzen und Konvertieren bereit. Der Reiter „Erklärung“ im Leistenmenü beschreibt jedes Werkzeug; jede Leiste lässt sich bearbeiten."),
        tr("Seiten, Gliederung, Dateien") to tr("Seiten lassen sich verschieben, drehen, löschen, zuschneiden und einfügen, PDFs zusammenführen oder aufteilen. Die Gliederung (die Lesezeichen der PDF) kann bearbeitet oder automatisch erstellt werden. Der Werkzeugkasten auf der Startseite bündelt die Dateiwerkzeuge."),
        tr("Übersetzen und KI – nur auf Wunsch") to tr("Die App arbeitet offline. Nur „Übersetzen“ und der KI-Assistent senden Text ins Internet – nie die Datei. Der KI-Assistent braucht einen eigenen, kostenlosen Schlüssel von Mistral oder Google Gemini (Einstellungen › KI-Assistent)."),
    )
}

class OnboardingActivity : AppCompatActivity() {
    private lateinit var content: FrameLayout
    private lateinit var back: TextView
    private lateinit var next: TextView
    private lateinit var dots: TextView
    private var step = 0
    private var steps = ArrayList<String>()   // "lang", "p0".."p4", "setup"
    private var chosen = I18n.lang
    private var stylus = true
    private var learn = false
    private var aiShare = false

    private fun dp(v: Float) = Xo.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val introOnly = intent.getBooleanExtra(Onboarding.EXTRA_INTRO_ONLY, false)
        if (!introOnly && BuildConfig.ASK_LANGUAGE_ON_FIRST_START && !I18n.languageChosen(this)) steps.add("lang")
        for (i in Onboarding.pages().indices) steps.add("p$i")
        steps.add("setup")
        val sp = PreferenceManager.getDefaultSharedPreferences(this)
        stylus = if (sp.contains("finger_draw")) !sp.getBoolean("finger_draw", false) else Onboarding.hasStylus(this)
        learn = Modules.learn; aiShare = Modules.aiShare
        step = savedInstanceState?.getInt("step") ?: 0

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        val top = LinearLayout(this).apply { gravity = Gravity.END; setPadding(dp(8f), dp(8f), dp(8f), 0) }
        top.addView(button(tr("Überspringen"), false) { finishIntro() }.apply { tag = "skip" })
        root.addView(top)
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), dp(8f), dp(12f), dp(16f)) }
        back = button(tr("Zurück"), false) { if (step > 0) { step--; render() } }
        dots = Xo.text(this, "", 14f, Xo.TEXT2).apply { gravity = Gravity.CENTER }
        next = button(tr("Weiter"), true) { onNext() }
        bar.addView(back); bar.addView(dots, LinearLayout.LayoutParams(0, -2, 1f)); bar.addView(next)
        root.addView(bar)
        setContentView(root)
        if (I18n.isRtl) root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putInt("step", step) }

    private fun button(label: String, primary: Boolean, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 16f; typeface = Xo.MEDIUM; gravity = Gravity.CENTER
        setTextColor(if (primary) Color.BLACK else Xo.ACCENT)
        setPadding(dp(20f), dp(11f), dp(20f), dp(11f)); minWidth = dp(96f)
        background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(if (primary) Xo.ACCENT else Color.TRANSPARENT) }
        isClickable = true; isFocusable = true
        setOnClickListener { click() }
    }

    private fun onNext() {
        when (steps[step]) {
            "lang" -> {
                val changed = chosen != I18n.lang
                I18n.setLanguage(this, chosen)
                LangDefaults.apply(this, chosen)
                DebugLog.i("Einrichten: Sprache $chosen")
                if (changed) { AppRestart.restart(this); return }
                step++; render()
            }
            "setup" -> { applySetup(); finishIntro() }
            else -> { step++; render() }
        }
    }

    private fun applySetup() {
        Onboarding.applyInput(this, stylus)
        Modules.set(this, Modules.LEARN, learn)
        Modules.set(this, Modules.AI_SHARE, aiShare)
    }

    private fun finishIntro() {
        val sp = PreferenceManager.getDefaultSharedPreferences(this)
        // Übersprungen: Sprache gilt als gewählt, Bedienung nach dem Gerät
        if (!I18n.languageChosen(this)) I18n.markLanguageChosen(this)
        if (!sp.contains("finger_draw")) Onboarding.applyInput(this, Onboarding.hasStylus(this))
        sp.edit().putBoolean(Onboarding.INTRO_DONE, true).apply()
        if (!intent.getBooleanExtra(Onboarding.EXTRA_INTRO_ONLY, false)) startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private fun render() {
        content.removeAllViews()
        val id = steps[step]
        back.visibility = if (step > 0) View.VISIBLE else View.INVISIBLE
        next.text = if (id == "setup") tr("Los geht's") else tr("Weiter")
        dots.text = steps.indices.joinToString(" ") { if (it == step) "●" else "○" }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(28f), dp(12f), dp(28f), dp(12f)) }
        when (id) {
            "lang" -> {
                col.addView(title(tr("Sprache wählen")))
                // die Namen der Sprachen stehen in ihrer eigenen Schrift – unabhängig von der gerade geltenden Sprache
                for (l in I18n.LANGS) {
                    val sel = l.code == chosen
                    col.addView(TextView(this).apply {
                        text = (if (sel) "●   " else "○   ") + l.native; textSize = 19f; setTextColor(if (sel) Xo.ACCENT else Xo.TEXT)
                        setPadding(dp(8f), dp(13f), dp(8f), dp(13f)); tag = "lang:" + l.code
                        textDirection = View.TEXT_DIRECTION_LTR
                        background = Xo.ripple(this@OnboardingActivity, radiusDp = 10f)
                        setOnClickListener { chosen = l.code; render() }
                    })
                }
            }
            "setup" -> {
                col.addView(title(tr("Einrichten")))
                col.addView(switchRow(tr("Ich benutze einen Stift"), tr("Ein: Der Stift markiert und zeichnet, der Finger scrollt. Aus: Der Finger zeichnet mit dem gewählten Werkzeug; gescrollt wird dann mit zwei Fingern."), stylus, "stylus") { stylus = it })
                col.addView(switchRow(tr("Sprachlern-Werkzeuge"), tr("Vokabel-, Original- und Ausdruck-Textmarker sowie Kästchen mit verdeckter Lösung."), learn, "learn") { learn = it })
                col.addView(switchRow(tr("PDF an KI-Apps senden"), tr("Menüpunkte, die die geöffnete PDF mit einem gespeicherten Auftrag an ChatGPT, Claude oder Gemini übergeben."), aiShare, "aishare") { aiShare = it })
                col.addView(body(tr("Alles lässt sich später in den Einstellungen ändern.")).apply { setTextColor(Xo.TEXT2) })
            }
            else -> {
                val (t, b) = Onboarding.pages()[id.substring(1).toInt()]
                col.addView(title(t)); col.addView(body(b))
            }
        }
        content.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun title(t: String) = TextView(this).apply {
        text = t; textSize = 26f; typeface = Xo.MEDIUM; setTextColor(Xo.TEXT); setPadding(0, dp(28f), 0, dp(18f)); tag = "title"
    }
    private fun body(t: String) = TextView(this).apply {
        text = t; textSize = 17f; setTextColor(Xo.TEXT); setLineSpacing(0f, 1.35f); setPadding(0, dp(4f), 0, dp(14f))
    }
    private fun switchRow(label: String, sub: String, on: Boolean, tagName: String, change: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10f), 0, dp(10f)) }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply { text = label; textSize = 18f; setTextColor(Xo.TEXT); typeface = Xo.MEDIUM })
        texts.addView(TextView(this).apply { text = sub; textSize = 14f; setTextColor(Xo.TEXT2); setLineSpacing(0f, 1.25f); setPadding(0, dp(3f), dp(12f), 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(SwitchCompat(this).apply { isChecked = on; tag = tagName; setOnCheckedChangeListener { _, v -> change(v) } })
        return row
    }
}

/** V48: Hilfe und Funktionsübersicht – was die App kann und wo es steht, nach Bereichen geordnet. */
class HelpActivity : AppCompatActivity() {
    companion object {
        fun sections(): List<Pair<String, List<String>>> = listOf(
            tr("Erste Schritte") to listOf(
                tr("PDF öffnen: auf der Startseite über „Dateien“, „Neueste“ oder das Plus-Symbol – oder aus einer anderen App mit „Öffnen mit“."),
                tr("Zwischen Lesemodus und Seitenansicht wechselt der Knopf oben in der Leiste."),
                tr("Ein Tipp in die Mitte des Dokuments blendet die Leisten aus und wieder ein (Vollbild)."),
                tr("Das Menü ⋮ oben rechts enthält Teilen, Exportieren, Drucken, Seiten bearbeiten und die Einstellungen.")),
            tr("Lesemodus") to listOf(
                tr("Der Text wird neu umbrochen. Zwei Finger ändern die Schriftgröße; weitere Optionen stehen unter „Ansicht“."),
                tr("Bilder der PDF erscheinen an ihrer Stelle im Text; Antippen zeigt sie im Vollbild."),
                tr("PDFs ohne Textebene (Scans) öffnen in der Seitenansicht. Eine Texterkennung (OCR) ist nicht enthalten.")),
            tr("Markieren") to listOf(
                tr("Mit dem Stift: über den Text ziehen. Mit dem Finger: lange drücken, Auswahl anpassen, „Markieren“ antippen."),
                tr("Markiermodus „Anfasser“: Wort antippen, dann die Griffe ziehen. Markiermodus „Strich“: Der Stiftzug markiert sofort."),
                tr("Eine Markierung antippen öffnet ihr Menü: Farbe, Art, Notiz, Kopieren, Übersetzen, Löschen."),
                tr("Die Liste aller Anmerkungen steht in der Seitenleiste; dort lässt sie sich filtern und exportieren.")),
            tr("Werkzeugleisten") to listOf(
                tr("Leisten: Annotieren, Funktionsmarker, Zeichnen, Ausfüllen und Unterschreiben, Formular vorbereiten, Einfügen, Messen, Stifte, Redigieren, Konvertieren, Favoriten, Alle."),
                tr("Funktionsmarker: Text mit dem Stift überstreichen – beim Loslassen wird er übersetzt, geteilt, zusammengefasst, vorgelesen, kopiert, gesucht … Auf dem Text bleibt keine Markierung."),
                tr("Ein Werkzeug dreimal schnell antippen löst es aus der Leiste: Es schwebt frei über dem Dokument. Doppelt antippen: verschieben, Größe ändern oder mit ✕ zurück in die Leiste."),
                tr("Ein Werkzeug zweimal antippen (oder lange drücken) öffnet seinen Stil: Farbe, Deckkraft, Strichstärke und vier Voreinstellungen."),
                tr("„Werkzeugleiste bearbeiten“ am Ende jeder Leiste fügt Werkzeuge hinzu, entfernt oder sortiert sie; eigene Leisten sind möglich."),
                tr("Der Reiter „Erklärung“ zeigt zu jedem Werkzeug Funktion, Bedienung und Einstellungen.")),
            tr("Formulare und Unterschrift") to listOf(
                tr("Vorhandene Formularfelder antippen und ausfüllen. „Formular vorbereiten“ legt neue Felder an oder erkennt Schreiblinien und Kästchen."),
                tr("Unterschriften zeichnen, tippen oder als Bild übernehmen und wiederverwenden; Stempel, Datum, Häkchen und Kreuze setzen."),
                tr("Text per Sprache einfügen (Leiste Annotieren): sprechen statt tippen – offline auf Deutsch, Französisch oder Englisch; die Aufnahme wird mit eingebettet.")),
            tr("Schwärzen") to listOf(
                tr("Text, Bereiche, ganze Seiten oder Suchtreffer zum Schwärzen vormerken. Erst „ANWENDEN“ entfernt den Inhalt endgültig aus der PDF.")),
            tr("Seiten und Gliederung") to listOf(
                tr("Seitenübersicht (Raster-Symbol): Seiten verschieben, drehen, löschen, duplizieren, einfügen, zuschneiden, extrahieren."),
                tr("Gliederung bearbeiten: Punkte anlegen, umbenennen, verschieben, färben; Kapitel exportieren oder samt Seiten löschen."),
                tr("Werkzeugkasten auf der Startseite: PDFs zusammenführen und aufteilen, Bilder in PDF umwandeln, Metadaten ändern, Passwortschutz setzen."),
                tr("„Extrahieren & löschen“ (Seitenübersicht › Bearbeiten › ⋮) speichert Seiten als neue PDF und entfernt sie samt Gliederungspunkten und Lesezeichen aus dieser PDF.")),
            tr("Konvertieren und Exportieren") to listOf(
                tr("PDF zu Word, PowerPoint, Excel, JPG, PNG, PDF/A und HTML – alles auf dem Gerät."),
                tr("Ausschnitt als JPEG, PNG oder PDF (auch im Lesemodus) und Bildschirmaufnahme als Video; wohin gespeichert wird, steht unter Einstellungen › Speicherorte festlegen."),
                tr("„Markierungen als PDF exportieren“ sammelt alle markierten Stellen in einer eigenen PDF."),
                tr("Anhänge der PDF anzeigen, abspielen und exportieren; DjVu-Dateien werden beim Öffnen umgewandelt.")),
            tr("Übersetzen und KI-Assistent") to listOf(
                tr("Text auswählen und „Übersetzen“ antippen. Zielsprache und Anbieter stehen in den Einstellungen."),
                tr("KI-Assistent: Fragen an das Dokument mit Seitenbelegen, Zusammenfassungen als Notiz, Gliederung automatisch erstellen."),
                tr("Gesendet wird nur Text, nie die Datei. Für den KI-Assistenten ist ein eigener Schlüssel nötig (Einstellungen › KI-Assistent).")),
            tr("Zusatzmodule und Sprache") to listOf(
                tr("Die Sprachlern-Werkzeuge und „PDF an KI-Apps senden“ lassen sich unter Einstellungen › Individuelle Anpassung › Zusatzmodule ein- und ausschalten."),
                tr("Die Sprache der Oberfläche steht unter Einstellungen › Allgemein.")),
            tr("Wenn etwas nicht klappt") to listOf(
                tr("Speichern nicht möglich: Die Datei wurde ohne Schreibrecht geöffnet – „Datei bestätigen“ wählen oder „Zugriff auf alle Dateien“ erlauben."),
                tr("Das Debug-Protokoll (Einstellungen › Debug-Protokoll) zeichnet auf Wunsch auf, was die App tut, und lässt sich teilen.")),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = { v: Float -> Xo.dp(this, v) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4f), dp(4f), dp(16f), dp(4f)) }
        head.addView(Xo.iconButton(this, Xo.icon(this, Ic.BACK), tr("Zurück")) { finish() })
        head.addView(Xo.text(this, tr("Hilfe und Funktionsübersicht"), 20f).apply { setPadding(dp(8f), 0, 0, 0) })
        root.addView(head)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(4f), dp(20f), dp(32f)) }
        col.addView(TextView(this).apply {
            text = tr("{1} · Version {2}", BuildConfig.APP_NAME, BuildConfig.VERSION_NAME); textSize = 14f; setTextColor(Xo.TEXT2); setPadding(0, 0, 0, dp(6f))
        })
        for ((t, lines) in sections()) {
            col.addView(TextView(this).apply { text = t; textSize = 19f; typeface = Xo.MEDIUM; setTextColor(Xo.ACCENT); setPadding(0, dp(22f), 0, dp(6f)); tag = "section" })
            for (l in lines) col.addView(TextView(this).apply {
                text = "•  $l"; textSize = 16f; setTextColor(Xo.TEXT); setLineSpacing(0f, 1.3f); setPadding(0, dp(5f), 0, dp(5f))
            })
        }
        col.addView(TextView(this).apply {
            text = tr("Einführung zeigen"); textSize = 16f; typeface = Xo.MEDIUM; setTextColor(Xo.ACCENT); setPadding(0, dp(26f), 0, dp(8f)); tag = "intro"
            setOnClickListener { startActivity(Intent(this@HelpActivity, OnboardingActivity::class.java).putExtra(Onboarding.EXTRA_INTRO_ONLY, true)) }
        })
        col.addView(TextView(this).apply {
            text = tr("Open-Source-Lizenzen"); textSize = 16f; typeface = Xo.MEDIUM; setTextColor(Xo.ACCENT); setPadding(0, dp(14f), 0, dp(8f)); tag = "licenses"
            setOnClickListener { showLicenses() }
        })
        root.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (I18n.isRtl) root.layoutDirection = View.LAYOUT_DIRECTION_RTL
    }

    /** Lizenzhinweise der App und der enthaltenen Bibliotheken, Schriften und Daten (assets/licenses.txt, englisch). */
    private fun showLicenses() {
        val text = try { assets.open("licenses.txt").bufferedReader(Charsets.UTF_8).use { it.readText() } } catch (_: Exception) { "" }
        val view = ScrollView(this).apply {
            addView(TextView(this@HelpActivity).apply {
                this.text = text; textSize = 13f; setTextColor(Xo.TEXT); setTextIsSelectable(true); textDirection = View.TEXT_DIRECTION_LTR
                val p = Xo.dp(this@HelpActivity, 20f); setPadding(p, p / 2, p, p / 2)
            })
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(tr("Open-Source-Lizenzen")).setView(view).setPositiveButton(tr("Schließen"), null).show()
    }
}
