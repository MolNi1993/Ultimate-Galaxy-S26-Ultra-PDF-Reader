package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Intent
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog

/**
 * V49 (Punkt 3): Funktionsmarker. Der Stift überstreicht Text wie beim Auswählen (gedrückt halten und ziehen); beim
 * Loslassen läuft die Funktion mit dem überstrichenen Text. Auf dem Text bleibt keine Markierung zurück.
 * Antippen wirkt auf das Wort (bzw. die Markierung) unter der Spitze.
 */
object FuncMarkers {
    /** Vorschau-Farbe beim Überstreichen (wie die Textauswahl). */
    const val PREVIEW = 0x6623A6E0

    /** Zuletzt ausgeführte Funktion (für Tests): Werkzeug und Text. */
    var last: Pair<Tool, String>? = null

    fun appName(t: Tool) = when (t) { Tool.F_CHATGPT -> "ChatGPT"; Tool.F_CLAUDE -> "Claude"; else -> "Gemini" }

    private fun isApp(t: Tool, a: TextApps.App) = when (t) {
        Tool.F_CHATGPT -> a.pkg == "com.openai.chatgpt"
        Tool.F_CLAUDE -> a.pkg == "com.anthropic.claude"
        else -> a.pkg == "com.google.android.apps.bard" || (a.pkg == "com.google.android.googlequicksearchbox" && a.label.contains("Gemini", true))
    }

    private fun pkg(t: Tool) = when (t) { Tool.F_CHATGPT -> "com.openai.chatgpt"; Tool.F_CLAUDE -> "com.anthropic.claude"; else -> "com.google.android.apps.bard" }

    /** Funktion [t] auf den Text [sp] anwenden ([page] = Seitenansicht, sonst Lesemodus). */
    fun run(a: ReaderActivity, t: Tool, sp: Span, page: Boolean) {
        val s = a.session ?: return
        val txt = MarkText.of(s.rd, listOf(sp)).trim()
        val anchor = if (page) a.pages else a.reader
        last = t to txt
        DebugLog.i("Funktionsmarker ${t.name}: „${txt.take(60)}“")
        if (txt.isEmpty() && t != Tool.F_FLATTEN && t != Tool.F_VOCAB) { a.readerNotice(anchor, tr("Kein Text im überstrichenen Bereich."), 2000); return }
        when (t) {
            Tool.F_TRANSLATE -> TranslateSheet(a, txt).show()
            Tool.F_SHARE -> try {
                a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, txt), tr("Teilen")))
            } catch (e: Exception) { DebugLog.w("Teilen: $e") }
            Tool.F_SUMMARY -> a.ki.summarizeSpan(sp)
            Tool.F_ASK_KI -> a.ki.openPanel(span = sp)
            Tool.F_CHATGPT, Tool.F_CLAUDE, Tool.F_GEMINI -> {
                val app = TextApps.all(a).firstOrNull { isApp(t, it) }
                if (app != null) TextApps.send(a, app, txt)
                else {
                    // ohne „Text verarbeiten“-Eintrag: über „Teilen“ direkt an die App, sonst Hinweis
                    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, txt).setPackage(pkg(t))
                    try { a.startActivity(i); TextApps.lastIntent = i }
                    catch (_: Exception) { a.copyText(txt); a.readerNotice(anchor, tr("{1} ist nicht installiert – der Text liegt in der Zwischenablage.", appName(t)), 3500) }
                }
            }
            Tool.F_SPEAK -> a.startSpeaking(sp.start)
            Tool.F_COPY -> { a.copyText(txt); a.readerNotice(anchor, tr("Kopiert"), 1500) }
            Tool.F_WEB -> TextActions.webSearch(a, txt)
            Tool.F_VOCAB -> {
                val marks = s.marks.filter { it.start < sp.end && it.end > sp.start }
                if (marks.isNotEmpty()) marks.forEach { a.vocabMark(it) }
                else a.lifecycleScope.launch {
                    // ohne Markierung: nur die Grundform zeigen (offline, sonst Wiktionary), nichts in die PDF
                    val before = s.vocabContext(sp.start)
                    val r = withContext(Dispatchers.Default) {
                        runCatching { open.pdfreader.ultimate.core.Vocab.convert(open.pdfreader.ultimate.core.Vocab.dict(a.applicationContext), txt, before) }.getOrNull()
                    }
                    var note = r?.takeIf { it.found }?.text
                    if (note == null && r?.word != null && a.prefs.vocabOnline) note = withContext(Dispatchers.IO) {
                        runCatching { open.pdfreader.ultimate.io.VocabOnline.lemma(r.word) }.getOrNull()
                    }?.let { r.compose(it) }
                    a.lastVocab = note
                    if (note == null) a.readerNotice(anchor, tr("Keine Grundform gefunden"), 2500)
                    else a.readerNotice(anchor, tr("Grundform: {1}", note), 5000) { setAction(tr("Kopieren")) { a.copyText(note) } }
                }
            }
            Tool.F_FLATTEN -> {
                val ids = s.marks.filter { it.start < sp.end && it.end > sp.start }.map { it.id }.toSet()
                if (ids.isEmpty()) a.readerNotice(anchor, tr("Keine Markierungen im überstrichenen Text."), 2500)
                else a.dialogs.flattenSelected(ids)
            }
            else -> Toast.makeText(a, t.label, Toast.LENGTH_SHORT).show()
        }
    }
}
