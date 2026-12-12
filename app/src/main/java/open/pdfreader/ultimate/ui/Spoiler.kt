package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import open.pdfreader.ultimate.core.Shape
import kotlin.math.max
import kotlin.math.min

/**
 * V34 (Punkt 3): Spoiler aufdecken. Ein Antippen zeigt die Lösung in einer Karte direkt am Kästchen – dort, wo bei
 * anderen Formen das Schnellmenü erscheint –, ohne Bildschirmtastatur, ohne eigenes Fenster und ohne „OK“/„Schließen“:
 * Antippen einer anderen Stelle, Blättern oder die Zurück-Taste schließt sie. Der Stift rechts oben öffnet die
 * gewohnte Bearbeitung (Lösung ändern, Farbe, verschieben, löschen).
 */
internal class SpoilerPopup(private val a: ReaderActivity) {
    private val anchor: View get() = a.pages
    private val d = a.resources.displayMetrics.density
    private val text = TextView(a).apply {
        setTextColor(Xo.TEXT); textSize = 18f
        setLineSpacing(0f, 1.15f)
        setPadding((16 * d).toInt(), (12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt())
        contentDescription = tr("Lösung")
    }
    private val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = true; addView(text) }
    private val edit = Xo.iconButton(a, Xo.icon(a, Ic.EDIT, Xo.TEXT2, 18f), tr("Spoiler bearbeiten"), 40f) { _ -> editShown() }
    private val row = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.TOP })
    }
    private val card = MaterialCardView(a).apply {
        radius = 14 * d; cardElevation = 8 * d; strokeWidth = 0
        setCardBackgroundColor(ActionPopup.QUICK_BG)
        addView(row)
    }
    // nicht fokussierbar: Antippen daneben erreicht die Seite (und schließt dort die Karte)
    private val popup = PopupWindow(card, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
        isOutsideTouchable = false; elevation = 10 * d; setBackgroundDrawable(null)
    }

    /** Kennung des gerade aufgedeckten Spoilers. */
    var shownId: String? = null
        private set
    val isShowing get() = popup.isShowing
    /** angezeigter Text (für Tests). */
    val shownText: String get() = text.text.toString()

    fun show(sh: Shape, rect: RectF) {
        shownId = sh.id
        if (sh.text.isBlank()) {
            text.text = tr("(keine Lösung hinterlegt)"); text.setTypeface(null, Typeface.ITALIC); text.setTextColor(Xo.TEXT2)
        } else {
            text.text = sh.text; text.setTypeface(null, Typeface.NORMAL); text.setTextColor(Xo.TEXT)
        }
        val maxW = (anchor.width - 16 * d).toInt().coerceAtLeast((160 * d).toInt())
        val maxH = (anchor.height * 0.45f).toInt().coerceAtLeast((120 * d).toInt())
        // Breite nach Text (höchstens Bildschirmbreite), Höhe begrenzt – längere Lösungen lassen sich scrollen
        scroll.layoutParams = (scroll.layoutParams as LinearLayout.LayoutParams).apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        card.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        if (card.measuredHeight > maxH) {
            scroll.layoutParams = (scroll.layoutParams as LinearLayout.LayoutParams).apply { height = maxH }
            card.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        }
        popup.width = min(max(card.measuredWidth, (120 * d).toInt()), maxW)
        popup.height = card.measuredHeight
        scroll.scrollTo(0, 0)
        position(rect)
    }

    /** Beim Zoomen mitwandern. */
    fun move(rect: RectF) { if (popup.isShowing) position(rect) }

    private fun position(rect: RectF) {
        val pw = popup.width; val ph = popup.height
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val gap = 10 * d
        // wie das Schnellmenü: über dem Kästchen, sonst darunter
        var y = rect.top - ph - gap
        if (y < 0) y = rect.bottom + gap
        if (y + ph > anchor.height) y = max(0f, anchor.height - ph - gap)
        val x = (rect.centerX() - pw / 2f).coerceIn(8 * d, max(8 * d, anchor.width - pw - 8 * d))
        val wx = loc[0] + x.toInt(); val wy = loc[1] + y.toInt()
        try { if (popup.isShowing) popup.update(wx, wy, pw, ph) else popup.showAtLocation(anchor, Gravity.NO_GRAVITY, wx, wy) } catch (_: Exception) {}
    }

    private fun editShown() {
        val id = shownId ?: return
        dismiss()
        a.session?.shape(id)?.let { a.selectShape(it) }
    }

    fun dismiss() {
        shownId = null
        try { popup.dismiss() } catch (_: Exception) {}
    }

    /** für Tests */
    val view: View get() = card
}
