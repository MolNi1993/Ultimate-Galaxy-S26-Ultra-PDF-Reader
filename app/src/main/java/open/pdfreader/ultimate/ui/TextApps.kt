package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.io.DebugLog

/**
 * V45 (Punkt 11): markierten Text an andere Apps weitergeben – wie Xodo („Apps verwalten“).
 * Grundlage ist der Android-Mechanismus für Textaktionen (ACTION_PROCESS_TEXT): Apps wie ChatGPT („ChatGPT fragen“),
 * Claude („Claude fragen“), Gemini („Frag Gemini“), DeepL oder Copilot öffnen den übergebenen Text direkt.
 * Welche Apps im Menü „⋮“ des Auswahlmenüs stehen, wird unter Einstellungen › Einstellungen zum Teilen › „Apps verwalten“
 * gewählt. Standard: die KI-Apps ChatGPT, Claude und Gemini (sofern installiert).
 */
object TextApps {
    data class App(val pkg: String, val cls: String, val appName: String, val label: String) {
        val key get() = "$pkg/$cls"
    }

    private const val KEY = "text_apps"
    private val AI_PKGS = setOf("com.openai.chatgpt", "com.anthropic.claude", "com.google.android.apps.bard")

    /** Zum Testen: ersetzt die Abfrage des Paketmanagers. */
    var lister: ((Context) -> List<App>)? = null

    private fun query() = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")

    /** Alle Apps (Aktivitäten), die markierten Text annehmen – ohne diese App selbst. */
    fun all(ctx: Context): List<App> {
        lister?.let { return it(ctx) }
        val pm = ctx.packageManager
        return try {
            pm.queryIntentActivities(query(), 0).filter { it.activityInfo.packageName != ctx.packageName }.map { ri ->
                val ai = ri.activityInfo
                val appName = try { pm.getApplicationLabel(pm.getApplicationInfo(ai.packageName, 0)).toString() } catch (_: Exception) { ai.packageName }
                App(ai.packageName, ai.name, appName, ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: appName)
            }.distinctBy { it.key }.sortedBy { it.appName.lowercase() }
        } catch (e: Exception) { DebugLog.e("Textaktionen abfragen", e); emptyList() }
    }

    fun icon(ctx: Context, app: App): Drawable? = try {
        ctx.packageManager.getActivityIcon(android.content.ComponentName(app.pkg, app.cls))
    } catch (_: PackageManager.NameNotFoundException) { null } catch (_: Exception) { null }

    private fun isDefaultAi(a: App) = a.pkg in AI_PKGS || (a.pkg == "com.google.android.googlequicksearchbox" && a.label.contains("Gemini", true))

    /** Gewählte Schlüssel; null = noch nie eingestellt (dann Standard: KI-Apps). */
    private fun stored(ctx: Context): Set<String>? = PreferenceManager.getDefaultSharedPreferences(ctx).getStringSet(KEY, null)

    fun isEnabled(ctx: Context, a: App) = stored(ctx)?.contains(a.key) ?: isDefaultAi(a)

    fun setEnabled(ctx: Context, keys: Set<String>) {
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().putStringSet(KEY, HashSet(keys)).apply()
        DebugLog.i("Textaktionen: ${keys.size} App(s) im Auswahlmenü")
    }

    /** Apps, die im Menü „⋮“ des Auswahlmenüs erscheinen. */
    fun enabled(ctx: Context): List<App> = all(ctx).filter { isEnabled(ctx, it) }

    /** Zusammenfassung für die Einstellungen. */
    fun summary(ctx: Context): String {
        val all = all(ctx)
        if (all.isEmpty()) return tr("Keine App installiert, die markierten Text annimmt.")
        val on = all.filter { isEnabled(ctx, it) }
        return if (on.isEmpty()) tr("Keine App ausgewählt ({1} verfügbar)", all.size) else on.joinToString(", ") { it.label }
    }

    /** Letzter gesendeter Auftrag (für Tests). */
    var lastIntent: Intent? = null

    /** Markierten Text an die App übergeben; sie öffnet ihn direkt. */
    fun send(a: Activity, app: App, text: String) {
        val i = query().setClassName(app.pkg, app.cls)
            .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        lastIntent = i
        DebugLog.i("Text an ${app.appName} (${app.label}): ${text.length} Zeichen")
        try { a.startActivity(i) } catch (e: Exception) {
            DebugLog.e("Text an ${app.appName}", e)
            Toast.makeText(a, tr("{1} konnte den Text nicht öffnen.", app.appName), Toast.LENGTH_LONG).show()
        }
    }

    /** Zuletzt gezeigter Dialog „Apps verwalten“ (für Tests). */
    var lastDialog: androidx.appcompat.app.AlertDialog? = null

    /** „Apps verwalten“: Liste aller Apps mit Schalter, wie bei Xodo. */
    fun manage(a: Activity, done: () -> Unit = {}) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val apps = all(a)
        val on = apps.filter { isEnabled(a, it) }.map { it.key }.toMutableSet()
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(4f), dp(12f), dp(8f)) }
        col.addView(Xo.text(a, tr("Wähle Apps aus, die im Auswahlmenü (⋮) angezeigt werden. Der markierte Text wird an die App übergeben und dort geöffnet."), 14f, Xo.TEXT2, lines = 4)
            .apply { setPadding(0, 0, 0, dp(8f)) })
        if (apps.isEmpty()) col.addView(Xo.text(a, tr("Keine App installiert, die markierten Text annimmt."), 15f, Xo.TEXT, lines = 3))
        for (app in apps) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6f), 0, dp(6f)); contentDescription = app.label }
            icon(a, app)?.let { ic -> row.addView(ImageView(a).apply { setImageDrawable(ic) }, LinearLayout.LayoutParams(dp(32f), dp(32f)).apply { marginEnd = dp(14f) }) }
            val texts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(Xo.text(a, app.appName, 16f, Xo.TEXT))
            if (app.label != app.appName) texts.addView(Xo.text(a, app.label, 13f, Xo.TEXT2))
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val sw = SwitchCompat(a).apply { isChecked = app.key in on; contentDescription = "${app.appName}: ${app.label}"
                setOnCheckedChangeListener { _, c -> if (c) on.add(app.key) else on.remove(app.key) } }
            row.addView(sw)
            row.setOnClickListener { sw.toggle() }
            col.addView(row)
        }
        val dlg = MaterialAlertDialogBuilder(a).setTitle(tr("Apps verwalten")).setView(ScrollView(a).apply { addView(col) })
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton("OK") { _, _ -> setEnabled(a, on); done() }
            .show()
        lastDialog = dlg
    }
}
