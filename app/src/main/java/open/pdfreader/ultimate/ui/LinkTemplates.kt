package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Activity
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject

/**
 * V38 (Punkt 6): abspeicherbare Vorlagen für Websites – im Link-Dialog (▾ Vorlagen) wählbar und unter
 * Einstellungen › Anmerkungen › „Website-Vorlagen für Links“ zu verwalten. Je Vorlage Name und Adresse.
 */
object LinkTemplates {
    private const val KEY = "link_templates"
    data class Template(val name: String, val url: String)

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun all(ctx: Context): List<Template> = try {
        val a = JSONArray(sp(ctx).getString(KEY, "[]"))
        List(a.length()) { a.getJSONObject(it) }.map { Template(it.optString("n"), it.optString("u")) }.filter { it.url.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    fun save(ctx: Context, list: List<Template>) {
        sp(ctx).edit().putString(KEY, JSONArray(list.distinctBy { it.url }.map { JSONObject().put("n", it.name).put("u", it.url) }).toString()).apply()
    }

    /** Neue Vorlage oder vorhandene (gleiche Adresse) umbenennen. */
    fun add(ctx: Context, name: String, url: String) {
        val u = normalize(url)
        save(ctx, all(ctx).filter { it.url != u } + Template(name.ifBlank { label(u) }, u))
    }

    fun delete(ctx: Context, url: String) = save(ctx, all(ctx).filter { it.url != url })

    /** „www.google.com“ → „https://www.google.com“; Mail- und Telefonadressen bleiben. */
    fun normalize(url: String): String {
        val u = url.trim()
        if (u.isEmpty()) return u
        return if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(u)) u else "https://$u"
    }

    /** Kurzname aus der Adresse („https://www.google.com/x“ → „google.com“). */
    fun label(url: String): String = url.substringAfter("://").substringBefore('/').removePrefix("www.").ifBlank { url }

    var last: AlertDialog? = null
        private set

    /** Verwaltung: Liste, Antippen = ändern/löschen, „Neue Vorlage …“. */
    fun manage(a: Activity, done: () -> Unit = {}) {
        val list = all(a)
        val b = MaterialAlertDialogBuilder(a).setTitle(tr("Website-Vorlagen für Links"))
        if (list.isEmpty()) b.setMessage(tr("Noch keine Vorlagen. Im Link-Dialog lässt sich die eingegebene Adresse mit ▾ Vorlagen › „Als Vorlage speichern“ ablegen."))
        else b.setItems(list.map { "${it.name}\n${it.url}" }.toTypedArray()) { _, i -> itemMenu(a, list[i], done) }
        val d = b.setNegativeButton(tr("Schließen")) { _, _ -> done() }
            .setPositiveButton(tr("Neue Vorlage …")) { _, _ -> edit(a, null, null, done) }
            .create()
        last = d; d.show()
    }

    private fun itemMenu(a: Activity, t: Template, done: () -> Unit) {
        val d = MaterialAlertDialogBuilder(a).setTitle(t.name)
            .setItems(arrayOf(tr("Ändern …"), tr("Löschen"))) { _, i -> if (i == 0) edit(a, t, null, done) else { delete(a, t.url); manage(a, done) } }
            .setNegativeButton(tr("Zurück")) { _, _ -> manage(a, done) }
            .create()
        last = d; d.show()
    }

    /** Vorlage anlegen/ändern; [prefillUrl] = Adresse aus dem Link-Dialog. [then] statt der Verwaltung danach. */
    fun edit(a: Activity, old: Template?, prefillUrl: String?, done: () -> Unit = {}, then: (() -> Unit)? = null) {
        val name = EditText(a).apply { hint = tr("Name (z. B. Schulwebsite)"); isSingleLine = true; setText(old?.name ?: prefillUrl?.let { label(normalize(it)) }.orEmpty()) }
        val url = EditText(a).apply { hint = "www.example.com"; isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; setText(old?.url ?: prefillUrl.orEmpty()) }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Xo.dp(a, 20f), Xo.dp(a, 8f), Xo.dp(a, 20f), 0)
            addView(name, LinearLayout.LayoutParams(-1, -2)); addView(url, LinearLayout.LayoutParams(-1, -2))
        }
        val d = MaterialAlertDialogBuilder(a).setTitle(if (old == null) tr("Neue Vorlage") else tr("Vorlage ändern")).setView(box)
            .setNegativeButton(tr("Abbrechen")) { _, _ -> then?.invoke() ?: manage(a, done) }
            .setPositiveButton(tr("Speichern")) { _, _ ->
                val u = url.text.toString()
                if (u.isNotBlank()) { old?.let { delete(a, it.url) }; add(a, name.text.toString().trim(), u) }
                then?.invoke() ?: manage(a, done)
            }
            .create()
        last = d; d.show()
    }
}
