package open.pdfreader.ultimate.ui

import android.content.Context
import android.view.View
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.min

/**
 * V49 (Punkte 8 und 12): Einstellungen kompakter (weniger Leerraum) und ohne Beschreibungstexte.
 * Die Erklärungen lassen sich unter Allgemein › „Erklärungen in den Einstellungen anzeigen“ wieder einschalten;
 * Werte (gewählte Einträge, Ordner, Zustände) bleiben immer sichtbar. Die Suche findet weiterhin auch Erklärungstexte.
 */
object SettingsLook {
    const val KEY = "settings_descriptions"
    /** Zustandszeilen ohne Titel, die auch ohne Erklärungen stehen bleiben. */
    private val KEEP = setOf("debug_log_state")

    fun descriptions(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx).getBoolean(KEY, false)

    /** Beschreibungstexte entfernen; reine Hinweiszeilen (ohne Titel) ausblenden. */
    fun hideDescriptions(g: PreferenceGroup) {
        for (i in 0 until g.preferenceCount) {
            val p = g.getPreference(i)
            if (p is PreferenceScreen) { p.summary = null; continue }
            if (p is PreferenceGroup) { hideDescriptions(p); continue }
            if (p.key in KEEP || p.summaryProvider != null) continue
            if (!p.isSelectable && p.title.isNullOrEmpty()) { p.isVisible = false; continue }
            if (p is TwoStatePreference) { p.summaryOn = null; p.summaryOff = null }
            p.summary = null
        }
    }

    /** Zeilen der Einstellungsliste mit weniger Innenabstand. */
    fun compact(rv: RecyclerView) {
        val d = rv.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        rv.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(v: View) {
                if (v.minimumHeight > dp(42f)) v.minimumHeight = dp(42f)
                if (v.paddingTop > dp(6f) || v.paddingBottom > dp(6f)) v.setPaddingRelative(v.paddingStart, min(v.paddingTop, dp(6f)), v.paddingEnd, min(v.paddingBottom, dp(4f)))
                val title = v.findViewById<View>(android.R.id.title) ?: return
                (title.parent as? View)?.takeIf { it !== v }?.let { p ->
                    if (p.paddingTop > dp(7f) || p.paddingBottom > dp(7f)) p.setPaddingRelative(p.paddingStart, min(p.paddingTop, dp(7f)), p.paddingEnd, min(p.paddingBottom, dp(7f)))
                }
                if (title.paddingTop > dp(6f)) title.setPaddingRelative(title.paddingStart, dp(6f), title.paddingEnd, min(title.paddingBottom, dp(2f)))
            }
            override fun onChildViewDetachedFromWindow(v: View) {}
        })
    }
}
