package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import open.pdfreader.ultimate.core.ShapeData

/**
 * V39 (Punkt 3): Farben der Text-Links – Website-Links im typischen Hyperlink-Blau, Verweise auf Seiten dieser PDF in
 * Lila. Unter Einstellungen › Anmerkungen › „Linkfarben“ änderbar (gilt für neue Text-Links). Außerdem die kurze
 * Vorschau beim Schweben mit dem S-Pen.
 */
object LinkColors {
    /** Browser-Standard für Links. */
    val WEB = 0xFF0000EE.toInt()
    /** Browser-Standard für besuchte Links (Lila). */
    val PAGE = 0xFF551A8B.toInt()
    private const val K_WEB = "link_color_web"
    private const val K_PAGE = "link_color_page"

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)
    fun web(ctx: Context) = sp(ctx).getInt(K_WEB, WEB)
    fun page(ctx: Context) = sp(ctx).getInt(K_PAGE, PAGE)
    fun set(ctx: Context, web: Int, page: Int) = sp(ctx).edit().putInt(K_WEB, web or 0xFF000000.toInt()).putInt(K_PAGE, page or 0xFF000000.toInt()).apply()

    /** Farbe für die Linkdaten (Website oder Seite). */
    fun forData(ctx: Context, data: String): Int = if (ShapeData.str(data, "url") != null) web(ctx) else page(ctx)

    /** Zusammenfassung für die Einstellungen. */
    fun summary(ctx: Context) = tr("Website: {1} · Seite im PDF: {2} (gilt für neue Text-Links)", hex(web(ctx)), hex(page(ctx)))
    fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    var last: AlertDialog? = null
        private set

    /** Einstellung: beide Farben mit Farbmuster, Antippen öffnet den Farbkreis; „Standard“ setzt Blau/Lila zurück. */
    fun edit(a: Activity, done: () -> Unit = {}) {
        val d = a.resources.displayMetrics.density
        var web = web(a); var page = page(a)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0) }
        fun row(label: String, get: () -> Int, setC: (Int) -> Unit): LinearLayout {
            val sw = View(a)
            val tv = TextView(a).apply { textSize = 16f; setTextColor(Xo.TEXT) }
            val r = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
                contentDescription = label
            }
            fun upd() {
                sw.background = GradientDrawable().apply { cornerRadius = 6 * d; setColor(get()); setStroke((1 * d).toInt(), Xo.DIM) }
                tv.text = "$label\n${hex(get())}"
            }
            r.addView(sw, LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt()).apply { marginEnd = (14 * d).toInt() })
            r.addView(tv)
            r.setOnClickListener { ColorWheelDialog.show(a, get(), label) { c -> setC(c); upd() } }
            upd()
            return r
        }
        col.addView(row(tr("Link zu einer Website"), { web }) { web = it })
        col.addView(row(tr("Link zu einer Seite im PDF"), { page }) { page = it })
        col.addView(TextView(a).apply {
            textSize = 13f; setTextColor(Xo.TEXT2)
            text = tr("Der markierte Text erscheint in dieser Farbe. Bereits gesetzte Text-Links behalten ihre Farbe (änderbar über ihr Schnellmenü › Farbe).")
        })
        val dlg = MaterialAlertDialogBuilder(a).setTitle(tr("Linkfarben")).setView(col)
            .setNeutralButton("Standard") { _, _ -> set(a, WEB, PAGE); done() }
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Übernehmen")) { _, _ -> set(a, web, page); done() }
            .create()
        last = dlg
        dlg.show()
    }

    /**
     * Vorschau beim Schweben (S-Pen): Adresse ohne „https://“ und „www.“, zu lange Adressen sinnvoll gekürzt
     * (Domain bleibt, Mitte des Pfads wird zu „…“, das Ende bleibt erkennbar).
     */
    fun preview(data: String, max: Int = 42): String? {
        ShapeData.int(data, "page", -1).takeIf { it >= 0 }?.let { return tr("→ Seite {1}", it + 1) }
        val u = ShapeData.str(data, "url") ?: return null
        return shorten(u, max)
    }

    fun shorten(url: String, max: Int = 42): String {
        var u = url.trim().replace(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://"), "").removePrefix("www.")
        if (u.endsWith("/")) u = u.dropLast(1)
        if (u.length <= max) return u
        val host = u.substringBefore('/')
        if (host.length >= max - 1) return host.take(max - 1) + "…"
        val rest = u.substring(host.length)
        val tailLen = (max - host.length - 2).coerceAtLeast(6)
        // Ende des Pfads (letzter Abschnitt) bevorzugt, Abfrage abschneiden
        val path = rest.substringBefore('?').substringBefore('#')
        val tail = path.takeLast(tailLen).let { t -> t.indexOf('/').takeIf { it in 1 until t.length - 3 }?.let { t.substring(it) } ?: t }
        return "$host/…$tail".let { if (it.length > max) it.take(max - 1) + "…" else it }
    }
}
