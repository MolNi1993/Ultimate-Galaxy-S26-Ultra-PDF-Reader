package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.Geometry
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog

/** V39: Text-Link (Punkt 3) und Einstieg in die neuen Werkzeuge (Kamera, Konvertieren, Erkennen, Ausschnitt). */
class V39Dialogs(private val a: ReaderActivity) {

    // ================================================================== Text-Link (Punkt 3)

    /**
     * Markierten Text verlinken: je Seite eine Text-Link-Form aus den Zeilenrechtecken, dann Ziel wählen (Website oder
     * Seite). Die Farbe folgt dem Ziel (Einstellungen › Anmerkungen › Linkfarben).
     */
    fun createTextLink(sp: Span): List<Shape> {
        val s = a.session ?: return emptyList()
        val now = System.currentTimeMillis()
        val quads = Geometry.quads(s.rd, sp.start, sp.end)
        if (quads.isEmpty()) return emptyList()
        val grp = if (quads.size > 1) PageView.newId() else null
        val text = MarkText.of(s.rd, listOf(sp))
        val shapes = quads.map { (page, qs) ->
            val rects = qs.map { Geometry.bounds(listOf(it)) }
            Shape(PageView.newId(), ShapeKind.TEXT_LINK, page, rects, LinkColors.web(a), width = 0f, text = text,
                author = a.prefs.author, created = now, modified = now,
                data = if (grp != null) ShapeData.with("", "grp" to grp, "from" to "${sp.start}-${sp.end}") else ShapeData.with("", "from" to "${sp.start}-${sp.end}"))
        }
        if (shapes.size > 1) s.beginGroup()
        shapes.forEach(s::addShape)
        if (shapes.size > 1) s.endGroup()
        a.pages.textSel = null
        DebugLog.i("Text-Link: „${text.take(40)}“ (${shapes.size} Seite(n))")
        a.v4.linkDialog(shapes.first(), isNew = true)
        return shapes
    }

    /** Eigene Farbe eines Text-Links (Farbkreis). */
    fun textLinkColor(sh: Shape) {
        val s = a.session ?: return
        ColorWheelDialog.show(a, sh.color, tr("Linkfarbe")) { c ->
            val cur = s.shape(sh.id) ?: return@show
            val grp = ShapeData.str(cur.data, "grp")
            val parts = if (grp != null) s.shapes.filter { ShapeData.str(it.data, "grp") == grp } else listOf(cur)
            if (parts.size > 1) s.beginGroup()
            for (o in parts) s.updateShape(o, o.copy(color = c or 0xFF000000.toInt()))
            if (parts.size > 1) s.endGroup()
            s.shape(sh.id)?.let { a.selectShape(it) }
        }
    }

    internal fun snack(msg: String, ms: Int = 3500) = Snackbar.make(a.pages, msg, ms)

    @Suppress("unused") private fun launch(block: suspend () -> Unit) = a.lifecycleScope.launch { block() }
}
