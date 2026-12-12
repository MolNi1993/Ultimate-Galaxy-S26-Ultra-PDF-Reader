package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.io.DebugLog
import org.json.JSONArray
import org.json.JSONObject

/**
 * V25: Texte, die „Zu GPT mit Übersetzungsbefehl“ und „Mit GPT teilen“ in den neuen ChatGPT-Chat übertragen,
 * plus Vorlagen (Einstellungen › Einstellungen zum Teilen). Gespeichert bleibt jeweils der zuletzt gesicherte Text.
 */
object ShareTexts {
    const val KEY_TRANSLATE = "gpt_prompt_translate"
    const val KEY_PLAIN = "gpt_prompt_plain"
    const val KEY_TEMPLATES = "gpt_templates"
    /** V44 (1a/1b): Text und eigene Vorlagen für „Nur KI-Vorlagetext kopieren“. */
    const val KEY_COPY = "gpt_prompt_copy"
    const val KEY_TEMPLATES_COPY = "gpt_templates_copy"

    enum class Target(val key: String, val button: String) {
        TRANSLATE(KEY_TRANSLATE, tr("Zu KI mit Übersetzungsbefehl")),
        PLAIN(KEY_PLAIN, tr("Mit KI teilen")),
        /** V44 (1a): kopiert nur den Text in die Zwischenablage, öffnet keine App. */
        COPY(KEY_COPY, tr("Nur KI-Vorlagetext kopieren"));

        /** V43 (C): Schlüssel der Ziel-App (ChatGPT, Claude, Gemini). */
        val appKey: String get() = if (this == TRANSLATE) "ai_app_translate" else "ai_app_plain"

        /** V44 (1b): eigene Vorlagenliste für „Nur KI-Vorlagetext kopieren“, gemeinsame für die beiden KI-Knöpfe. */
        val templatesKey: String get() = if (this == COPY) KEY_TEMPLATES_COPY else KEY_TEMPLATES

        /** Standard: Übersetzungsbefehl bzw. kein Text. */
        val default: String get() = if (this == PLAIN) "" else TextActions.PROMPT_SHARE
    }

    data class Template(val name: String, val text: String, val builtIn: Boolean = false)

    /** Mitgelieferte Vorlagen – V26 (PDF 1): keine mehr; nur noch eigene Vorlagen. */
    val BUILT_IN = emptyList<Template>()

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun text(ctx: Context, t: Target): String = sp(ctx).getString(t.key, null) ?: t.default
    fun setText(ctx: Context, t: Target, text: String) {
        sp(ctx).edit().putString(t.key, text).apply()
        DebugLog.i("Teilen: Text für „${t.button}“ gespeichert (${text.length} Zeichen)")
    }
    /** V43 (C): Ziel-App des Knopfs. */
    fun app(ctx: Context, t: Target): TextActions.AiApp = TextActions.AiApp.of(sp(ctx).getString(t.appKey, null))

    /** Text für den Chat oder null (= ohne Text). */
    fun promptFor(ctx: Context, t: Target): String? = text(ctx, t).takeIf { it.isNotBlank() }

    /** V44 (1a): Text von „Nur KI-Vorlagetext kopieren“ in die Zwischenablage – keine App, keine Datei. */
    fun copyOnly(ctx: Context): Boolean {
        val t = text(ctx, Target.COPY)
        if (t.isBlank()) {
            android.widget.Toast.makeText(ctx, tr("Kein Vorlagetext festgelegt – Einstellungen › Einstellungen zum Teilen."), android.widget.Toast.LENGTH_LONG).show()
            return false
        }
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(android.content.ClipData.newPlainText(tr("KI-Vorlagetext"), t))
        DebugLog.i("Teilen: KI-Vorlagetext kopiert (${t.length} Zeichen)")
        android.widget.Toast.makeText(ctx, tr("KI-Vorlagetext kopiert."), android.widget.Toast.LENGTH_SHORT).show()
        return true
    }

    fun userTemplates(ctx: Context, key: String = KEY_TEMPLATES): List<Template> {
        val a = try { JSONArray(sp(ctx).getString(key, "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { Template(it.optString("name"), it.optString("text")) } }
            .filter { it.name.isNotBlank() }
    }
    fun templates(ctx: Context, key: String = KEY_TEMPLATES): List<Template> = BUILT_IN + userTemplates(ctx, key)

    private fun storeTemplates(ctx: Context, list: List<Template>, key: String) {
        val a = JSONArray(); list.forEach { a.put(JSONObject().put("name", it.name).put("text", it.text)) }
        sp(ctx).edit().putString(key, a.toString()).apply()
    }
    /** Speichert (bzw. ersetzt bei gleichem Namen) eine eigene Vorlage. */
    fun saveTemplate(ctx: Context, name: String, text: String, key: String = KEY_TEMPLATES) {
        val n = name.trim()
        if (n.isEmpty() || BUILT_IN.any { it.name == n }) return
        storeTemplates(ctx, userTemplates(ctx, key).filter { it.name != n } + Template(n, text), key)
        DebugLog.i("Teilen: Vorlage „$n“ gespeichert" + if (key == KEY_TEMPLATES_COPY) " (Vorlagetext kopieren)" else "")
    }
    fun deleteTemplate(ctx: Context, name: String, key: String = KEY_TEMPLATES) {
        storeTemplates(ctx, userTemplates(ctx, key).filter { it.name != name }, key)
        DebugLog.i("Teilen: Vorlage „$name“ gelöscht")
    }
    /** Anzeige „n Vorlagen“ für die Einstellungen. */
    fun countLabel(ctx: Context, key: String = KEY_TEMPLATES): String =
        when (val n = userTemplates(ctx, key).size) { 0 -> tr("Noch keine Vorlagen"); 1 -> tr("1 Vorlage"); else -> tr("{1} Vorlagen", n) }

    /** Kurzfassung für die Einstellungsliste. */
    fun summary(ctx: Context, t: Target): String {
        val s = text(ctx, t).trim()
        val base = when {
            s.isEmpty() -> if (t == Target.COPY) tr("Kein Text – der Knopf kopiert nichts") else tr("Kein Text – nur die Datei")
            else -> "„" + s.replace(Regex("\\s+"), " ").let { if (it.length > 110) it.take(110) + " …" else it } + "“"
        }
        return if (sp(ctx).contains(t.key) && s != t.default.trim()) base else tr("{1} (Standard)", base)
    }

    /** Für Tests: zuletzt geöffneter Dialog. */
    var last: AlertDialog? = null
        internal set

    /** Editor: Text bearbeiten, Vorlage wählen, als Vorlage speichern, Standard wiederherstellen. */
    fun edit(a: android.app.Activity, t: Target, done: () -> Unit = {}) {
        val dp = { v: Float -> Xo.dp(a, v) }
        val input = EditText(a).apply {
            setText(text(a, t))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 5; maxLines = 14; gravity = Gravity.TOP or Gravity.START
            hint = when (t) {
                Target.PLAIN -> tr("Leer lassen = nur die Datei, kein Text")
                Target.COPY -> tr("Text, der in die Zwischenablage kopiert wird")
                else -> tr("Text für den neuen KI-Chat (leer = kein Text)")
            }
            textSize = 15f
        }
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(8f), dp(20f), 0) }
        val info = if (t == Target.COPY) tr("Wird beim Tippen auf „{1}“ nur in die Zwischenablage kopiert – es öffnet sich keine App.", t.button)
            else tr("Wird beim Tippen auf „{1}“ in das Eingabefeld des neuen Chats übertragen (und liegt zusätzlich in der Zwischenablage).", t.button)
        col.addView(Xo.text(a, info, 13f, Xo.TEXT2)
            .apply { isSingleLine = false; maxLines = 5; ellipsize = null })
        col.addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, click: () -> Unit) = MaterialButton(a, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = label; isAllCaps = false; setTextColor(Xo.ACCENT); setOnClickListener { click() }
        }
        row.addView(btn(tr("Vorlage wählen …")) { chooseTemplate(a, t.templatesKey) { input.setText(it.text); input.setSelection(input.text.length) } })
        row.addView(btn(tr("Als Vorlage speichern …")) { askTemplateName(a, input.text.toString(), t.templatesKey) })
        col.addView(row)
        val d = MaterialAlertDialogBuilder(a)
            .setTitle(tr("Text für „{1}“", t.button))
            .setView(ScrollView(a).apply { addView(col) })
            .setNegativeButton(tr("Abbrechen"), null)
            .setNeutralButton("Standard", null)
            .setPositiveButton(tr("Speichern")) { _, _ -> setText(a, t, input.text.toString()); done() }
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { input.setText(t.default); input.setSelection(input.text.length) }
        }
        last = d
        d.show()
    }

    /** Liste aller Vorlagen; Auswahl füllt das Textfeld. */
    fun chooseTemplate(a: android.app.Activity, key: String = KEY_TEMPLATES, pick: (Template) -> Unit) {
        val list = templates(a, key)
        val b = MaterialAlertDialogBuilder(a).setTitle(tr("Vorlage wählen"))
        if (list.isEmpty()) b.setMessage(tr("Noch keine Vorlagen. Text eingeben und „Als Vorlage speichern …“ tippen."))
        else b.setItems(list.map { it.name }.toTypedArray()) { _, i -> pick(list[i]) }
        val d = b
            .setNegativeButton(tr("Abbrechen"), null)
            .setNeutralButton(tr("Verwalten …")) { _, _ -> manage(a, key) }
            .create()
        last = d
        d.show()
    }

    fun askTemplateName(a: android.app.Activity, text: String, key: String = KEY_TEMPLATES, done: () -> Unit = {}) {
        if (text.isBlank()) { android.widget.Toast.makeText(a, tr("Leerer Text – nichts zu speichern."), android.widget.Toast.LENGTH_SHORT).show(); return }
        val name = EditText(a).apply {
            setText(text.trim().replace(Regex("\\s+"), " ").take(40)); selectAll()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES; isSingleLine = true
        }
        val box = LinearLayout(a).apply { setPadding(Xo.dp(a, 20f), Xo.dp(a, 8f), Xo.dp(a, 20f), 0); addView(name, LinearLayout.LayoutParams(-1, -2)) }
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Als Vorlage speichern")).setMessage(tr("Name der Vorlage (gleicher Name ersetzt die alte Vorlage):"))
            .setView(box)
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Speichern")) { _, _ ->
                val n = name.text.toString().trim()
                when {
                    n.isEmpty() -> Unit
                    BUILT_IN.any { it.name == n } -> android.widget.Toast.makeText(a, tr("Dieser Name gehört zu einer mitgelieferten Vorlage."), android.widget.Toast.LENGTH_SHORT).show()
                    else -> { saveTemplate(a, n, text, key); android.widget.Toast.makeText(a, tr("Vorlage „{1}“ gespeichert.", n), android.widget.Toast.LENGTH_SHORT).show(); done() }
                }
            }.create()
        last = d
        d.show()
    }

    /** Vorlagen verwalten: ansehen, löschen, neue Vorlage anlegen. */
    fun manage(a: android.app.Activity, key: String = KEY_TEMPLATES, done: () -> Unit = {}) {
        val list = templates(a, key)
        val labels = list.map { if (it.builtIn) it.name + " (mitgeliefert)" else it.name }.toTypedArray()
        val b = MaterialAlertDialogBuilder(a).setTitle(if (key == KEY_TEMPLATES_COPY) tr("Vorlagen für „Nur KI-Vorlagetext kopieren“") else tr("Vorlagen"))
        if (list.isEmpty()) b.setMessage(tr("Noch keine Vorlagen.")) else b.setItems(labels) { _, i -> showTemplate(a, list[i], key, done) }
        val d = b
            .setNegativeButton(tr("Schließen")) { _, _ -> done() }
            .setPositiveButton(tr("Neue Vorlage …")) { _, _ -> newTemplate(a, key, done) }
            .create()
        last = d
        d.show()
    }

    private fun showTemplate(a: android.app.Activity, t: Template, key: String, done: () -> Unit) {
        val b = MaterialAlertDialogBuilder(a).setTitle(t.name).setMessage(t.text.ifBlank { tr("(kein Text)") })
            .setPositiveButton(tr("Zurück")) { _, _ -> manage(a, key, done) }
        if (!t.builtIn) b.setNegativeButton(tr("Löschen")) { _, _ -> deleteTemplate(a, t.name, key); manage(a, key, done) }
        val d = b.create(); last = d; d.show()
    }

    private fun newTemplate(a: android.app.Activity, key: String, done: () -> Unit) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 5; maxLines = 12; gravity = Gravity.TOP or Gravity.START; hint = tr("Text der Vorlage")
        }
        val box = LinearLayout(a).apply { setPadding(Xo.dp(a, 20f), Xo.dp(a, 8f), Xo.dp(a, 20f), 0); addView(input, LinearLayout.LayoutParams(-1, -2)) }
        val d = MaterialAlertDialogBuilder(a).setTitle(tr("Neue Vorlage")).setView(box)
            .setNegativeButton(tr("Abbrechen")) { _, _ -> manage(a, key, done) }
            .setPositiveButton(tr("Weiter …")) { _, _ -> askTemplateName(a, input.text.toString(), key) { manage(a, key, done) } }
            .create()
        last = d
        d.show()
    }
}
