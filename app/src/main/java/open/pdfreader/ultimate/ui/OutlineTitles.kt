package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Activity
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.core.ParaKind
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.io.DocSession
import org.json.JSONArray

/**
 * V32 (Punkte 1, 2): Standardtext für neue Gliederungspunkte. Standard: kein Text. Mitgelieferte Vorlagen und eigene
 * Vorlagen mit Platzhaltern {seite} (Seitenzahl), {nr} (laufende Nummer), {nr2} (zweistellig), {ueberschrift}
 * (größte Überschrift der Seite laut Textebene).
 */
object OutlineTitles {
    const val KEY = "outline_title_template"
    private const val CUSTOM = "outline_title_templates"
    val PLACEHOLDERS: String get() = tr("Platzhalter: {seite} = Seitenzahl, {nr} = laufende Nummer, {nr2} = zweistellig (05), {ueberschrift} = Überschrift der Seite")

    data class Template(val id: String, val label: String, val pattern: String, val builtIn: Boolean)

    val BUILT_IN = listOf(
        Template("none", tr("Kein Text"), "", true),
        Template("page", tr("Seite + Nummer (wie bisher, z. B. „Seite 13“)"), tr("Seite {seite}"), true),
        Template("number", tr("Laufende Nummer (z. B. „05. “)"), "{nr2}. ", true),
        Template("chapter", tr("Kapitel + Nummer (z. B. „Kapitel 5“)"), tr("Kapitel {nr}"), true),
        Template("heading", tr("Überschrift der Seite"), "{ueberschrift}", true),
    )

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun custom(ctx: Context): List<Template> = try {
        val a = JSONArray(sp(ctx).getString(CUSTOM, "[]"))
        List(a.length()) { a.getString(it) }.filter { it.isNotBlank() }.map { Template("u:$it", it, it, false) }
    } catch (_: Exception) { emptyList() }

    private fun setCustom(ctx: Context, patterns: List<String>) {
        sp(ctx).edit().putString(CUSTOM, JSONArray(patterns.distinct()).toString()).apply()
    }

    fun all(ctx: Context) = BUILT_IN + custom(ctx)

    fun selected(ctx: Context): Template {
        val id = sp(ctx).getString(KEY, "none") ?: "none"
        return all(ctx).firstOrNull { it.id == id } ?: BUILT_IN[0]
    }

    fun apply(pattern: String, pageLabel: String, nr: Int, heading: String): String = pattern
        .replace("{seite}", pageLabel).replace("{nr2}", "%02d".format(nr)).replace("{nr}", "$nr").replace("{ueberschrift}", heading)

    /** Größte Überschrift der Seite (Textebene), erste Zeile, höchstens 80 Zeichen; leer, wenn die Seite keinen Text hat. */
    fun heading(rd: ReflowDoc, page: Int): String {
        val paras = rd.paras.filter { it.page == page && it.end > it.start }
        val p = paras.filter { it.kind == ParaKind.HEADING }.maxByOrNull { it.sizeRatio }
            ?: paras.maxByOrNull { it.sizeRatio } ?: return ""
        return rd.text.substring(p.start, p.end).trim().lineSequence().firstOrNull().orEmpty().replace(Regex("\\s+"), " ").take(80).trim()
    }

    fun titleFor(ctx: Context, s: DocSession, page: Int, nr: Int): String {
        val t = selected(ctx).pattern
        if (t.isEmpty()) return ""
        val heading = if ("{ueberschrift}" in t) heading(s.rd, page) else ""
        return apply(t, if (page >= 0) s.pageLabel(page) else "", nr, heading)
    }

    // ------------------------------------------------------------------ eigene Vorlagen verwalten

    /** zuletzt geöffneter Dialog (für Tests) */
    var last: androidx.appcompat.app.AlertDialog? = null

    fun manage(a: Activity, done: () -> Unit = {}) {
        val list = custom(a)
        val b = MaterialAlertDialogBuilder(a).setTitle(tr("Eigene Vorlagen für Gliederungspunkte"))
        if (list.isEmpty()) b.setMessage(tr("Noch keine eigenen Vorlagen.\n\n{1}", PLACEHOLDERS))
        else b.setItems(list.map { it.pattern }.toTypedArray()) { _, i -> itemMenu(a, list[i].pattern, done) }
        val d = b.setNegativeButton(tr("Schließen")) { _, _ -> done() }
            .setPositiveButton(tr("Neue Vorlage …")) { _, _ -> edit(a, null, done) }
            .create()
        last = d; d.show()
    }

    private fun itemMenu(a: Activity, pattern: String, done: () -> Unit) {
        val d = MaterialAlertDialogBuilder(a).setTitle(pattern)
            .setItems(arrayOf(tr("Ändern …"), tr("Löschen"))) { _, i ->
                if (i == 0) edit(a, pattern, done) else { delete(a, pattern); manage(a, done) }
            }
            .setNegativeButton(tr("Zurück")) { _, _ -> manage(a, done) }
            .create()
        last = d; d.show()
    }

    private fun edit(a: Activity, old: String?, done: () -> Unit) {
        val input = EditText(a).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            isSingleLine = true; hint = tr("z. B. Lektion {nr} – {ueberschrift}")
            setText(old.orEmpty()); setSelection(text.length)
        }
        val info = Xo.text(a, PLACEHOLDERS, 13f, Xo.TEXT2, lines = 4)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Xo.dp(a, 20f), Xo.dp(a, 8f), Xo.dp(a, 20f), 0)
            addView(input, LinearLayout.LayoutParams(-1, -2)); addView(info, LinearLayout.LayoutParams(-1, -2))
        }
        val d = MaterialAlertDialogBuilder(a).setTitle(if (old == null) tr("Neue Vorlage") else tr("Vorlage ändern")).setView(box)
            .setNegativeButton(tr("Abbrechen")) { _, _ -> manage(a, done) }
            .setPositiveButton(tr("Speichern")) { _, _ ->
                val p = input.text.toString()
                if (p.isNotBlank()) save(a, old, p)
                manage(a, done)
            }
            .create()
        last = d; d.show()
    }

    /** Vorlage anlegen bzw. ändern; war die geänderte Vorlage gewählt, bleibt sie gewählt. */
    fun save(ctx: Context, old: String?, pattern: String) {
        val l = custom(ctx).map { it.pattern }.toMutableList()
        val i = old?.let { l.indexOf(it) } ?: -1
        if (i >= 0) l[i] = pattern else l.add(pattern)
        setCustom(ctx, l)
        if (old != null && sp(ctx).getString(KEY, "none") == "u:$old") sp(ctx).edit().putString(KEY, "u:$pattern").apply()
    }

    /** Vorlage löschen; war sie gewählt, gilt wieder „Kein Text“. */
    fun delete(ctx: Context, pattern: String) {
        setCustom(ctx, custom(ctx).map { it.pattern }.filter { it != pattern })
        if (sp(ctx).getString(KEY, "none") == "u:$pattern") sp(ctx).edit().putString(KEY, "none").apply()
    }
}
