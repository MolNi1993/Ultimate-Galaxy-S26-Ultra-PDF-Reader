package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import open.pdfreader.ultimate.io.DebugLog

/**
 * V23: Websuche in Chrome (google.de) und Teilen mit der ChatGPT-App.
 * Die App selbst geht dafür nicht ins Internet – Chrome bzw. ChatGPT übernehmen.
 */
object TextActions {
    const val CHATGPT = "com.openai.chatgpt"
    const val CLAUDE = "com.anthropic.claude"
    const val GEMINI = "com.google.android.apps.bard"
    const val CHROME = "com.android.chrome"

    /** V43 (C): Ziel-App der beiden KI-Knöpfe (Einstellungen › Einstellungen zum Teilen). */
    enum class AiApp(val key: String, val label: String, val pkg: String) {
        CHATGPT_APP("chatgpt", "ChatGPT", CHATGPT), CLAUDE_APP("claude", "Claude", CLAUDE), GEMINI_APP("gemini", "Gemini", GEMINI);
        companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: CHATGPT_APP }
    }

    /**
     * Auftrag für die Taste „GPT“ im Dialog „Anmerkungen exportieren“ (V23, Punkt 4).
     * V48: eigener Standardtext über assets/defaults/prompt_annotations.txt (siehe README, „Eigene Voreinstellungen“).
     */
    val PROMPT_ANNOTATIONS: String get() = open.pdfreader.ultimate.io.Defaults.text("prompt_annotations")
        ?: tr("Hier ist eine Übersicht meiner Anmerkungen als PDF. Fasse die wichtigsten Punkte zusammen und ordne sie nach Themen.")

    /**
     * Auftrag für „Zu KI mit Übersetzungsbefehl“ im „⋮“-Menü (V23 Punkt 9, in V24 umbenannt).
     * V48: eigener Standardtext über assets/defaults/prompt_share.txt.
     */
    val PROMPT_SHARE: String get() = open.pdfreader.ultimate.io.Defaults.text("prompt_share")
        ?: tr("Übersetze die Anmerkungen in dieser PDF ins Deutsche und gib mir das Ergebnis zurück.")

    /** Letzte an ChatGPT übergebene Absicht (für Tests). */
    var lastIntent: Intent? = null

    fun searchUrl(text: String): String =
        "https://" + open.pdfreader.ultimate.io.LangDefaults.searchHost() + "/search?q=" + Uri.encode(text.replace(Regex("\\s+"), " ").trim().take(400))

    /** Sucht den Text in der Chrome-App bei Google (ohne Chrome: Standardbrowser). */
    fun webSearch(ctx: Context, text: String) {
        if (text.isBlank()) { Toast.makeText(ctx, tr("Kein Text ausgewählt."), Toast.LENGTH_SHORT).show(); return }
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(searchUrl(text))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        DebugLog.i("Websuche: „${text.take(60)}“")
        lastIntent = i
        try { ctx.startActivity(Intent(i).setPackage(CHROME)) }
        catch (_: ActivityNotFoundException) {
            try { ctx.startActivity(i) } catch (_: ActivityNotFoundException) { Toast.makeText(ctx, tr("Kein Browser gefunden."), Toast.LENGTH_LONG).show() }
        }
    }

    /**
     * Öffnet einen neuen Chat in der ChatGPT-App mit der Datei als Anhang und dem Auftrag im Eingabefeld.
     * Der Auftrag liegt zusätzlich in der Zwischenablage, falls ChatGPT das Textfeld nicht vorbelegt.
     * V24: [prompt] = null → nur die Datei, kein Text (Zwischenablage bleibt unverändert).
     */
    fun sendToChatGpt(ctx: Context, uri: Uri, name: String, prompt: String?) = sendToAi(ctx, uri, name, prompt, AiApp.CHATGPT_APP)

    /** V43 (C): wie [sendToChatGpt], aber an die gewählte KI-App (ChatGPT, Claude oder Gemini). */
    fun sendToAi(ctx: Context, uri: Uri, name: String, prompt: String?, app: AiApp) {
        if (prompt != null) (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(tr("KI-Auftrag"), prompt))
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            if (prompt != null) putExtra(Intent.EXTRA_TEXT, prompt)
            putExtra(Intent.EXTRA_TITLE, name)
            clipData = ClipData.newUri(ctx.contentResolver, name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        lastIntent = send
        DebugLog.i((if (prompt != null) "Zu KI (${app.label}) mit Auftrag: " else "Mit KI (${app.label}) teilen (ohne Text): ") + name)
        try {
            ctx.startActivity(Intent(send).setPackage(app.pkg))
            Toast.makeText(ctx, if (prompt != null) tr("An {1} übergeben – der Text liegt auch in der Zwischenablage.", app.label) else tr("An {1} übergeben.", app.label), Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(ctx, tr("{1}-App nicht gefunden – bitte im Teilen-Menü wählen.", app.label) + (if (prompt != null) tr(" Der Text liegt in der Zwischenablage.") else ""), Toast.LENGTH_LONG).show()
            try { ctx.startActivity(Intent.createChooser(send, tr("Mit KI teilen"))) } catch (_: Exception) {}
        }
    }
}

/** V23: Aktionen der S-Pen-Taste („gedrückt halten“ beim Zug über den Text, „kurz drücken“ auf die Auswahl). */
object PenButton {
    /** Aktionen, bei denen der Stiftzug Text auswählt statt zu markieren. */
    val TEXT = setOf("copy", "select", "search", "translate")
    fun markTool(action: String): Tool? = when (action) { "underline" -> Tool.UNDERLINE; "strike" -> Tool.STRIKEOUT; else -> null }
}
