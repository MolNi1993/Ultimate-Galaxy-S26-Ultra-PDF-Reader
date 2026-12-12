package open.pdfreader.ultimate.ui

import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * V41 (Video 1): Liste auf Position [pos] öffnen, etwa mittig. Ein einfaches scrollToPosition vor dem Anzeigen ging
 * verloren, wenn die Liste ihre erste Anordnung noch ohne Höhe bekam (Vollbild-Dialog vor dem Fenster-Layout) –
 * dann begann die Übersicht bei Seite 1. Hier: vormerken und nach jeder Anordnung prüfen, bis die Seite sichtbar ist.
 * [itemH] = ungefähre Zeilenhöhe in px (für die Mitte).
 */
fun scrollWhenLaidOut(rv: RecyclerView, pos: Int, itemH: Int) {
    if (pos < 0) return
    rv.scrollToPosition(pos)
    var tries = 0
    val l = object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, orr: Int, ob: Int) {
            if (rv.height <= 0) return
            val lm = rv.layoutManager as? LinearLayoutManager ?: run { rv.removeOnLayoutChangeListener(this); return }
            val first = lm.findFirstCompletelyVisibleItemPosition(); val last = lm.findLastCompletelyVisibleItemPosition()
            if (first != RecyclerView.NO_POSITION && pos in first..last || ++tries > 4) { rv.removeOnLayoutChangeListener(this); return }
            rv.post { lm.scrollToPositionWithOffset(pos, ((rv.height - rv.paddingTop - rv.paddingBottom - itemH) / 2).coerceAtLeast(0)) }
        }
    }
    rv.addOnLayoutChangeListener(l)
}
