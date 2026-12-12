package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import open.pdfreader.ultimate.core.ReflowDoc
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.io.DebugLog
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Schwebende Aktionsleiste über einer Auswahl (Text, Markierung oder Form). */
class ActionPopup(private val anchor: View, private val iconActions: Boolean = false) {
    class Item(val label: String, val icon: Ic? = null, val action: () -> Unit)

    private val ctx: Context = anchor.context
    private val d = ctx.resources.displayMetrics.density
    private val card = MaterialCardView(ctx).apply { radius = 14 * d; cardElevation = 8 * d; strokeWidth = 0 }
    private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding((4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt()) }
    private val colorRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val btnRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val popup: PopupWindow
    private val defaultBg = card.cardBackgroundColor
    companion object { const val QUICK_BG = 0xFF2E2D32.toInt() }

    init {
        col.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(colorRow) })
        col.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(btnRow) })
        card.addView(col)
        popup = PopupWindow(card, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
            isOutsideTouchable = false; elevation = 10 * d; setBackgroundDrawable(null)
        }
    }

    val isShowing get() = popup.isShowing

    fun show(items: List<Item>, rect: RectF, colors: List<Int>? = null, selected: Int? = null, onColor: ((Int) -> Unit)? = null) {
        card.setCardBackgroundColor(defaultBg)
        colorRow.removeAllViews()
        colorRow.visibility = if (colors == null) View.GONE else View.VISIBLE
        colors?.forEach { c ->
            val v = View(ctx)
            val sel = selected != null && (c and 0xFFFFFF) == (selected and 0xFFFFFF)
            v.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c or 0xFF000000.toInt()); setStroke(((if (sel) 3f else 1f) * d).toInt(), if (sel) Selection.HANDLE_COLOR else Color.argb(90, 0, 0, 0)) }
            val sz = (30 * d).toInt()
            v.layoutParams = LinearLayout.LayoutParams(sz, sz).apply { setMargins((5 * d).toInt(), (6 * d).toInt(), (5 * d).toInt(), (4 * d).toInt()) }
            v.setOnClickListener { onColor?.invoke(c) }
            colorRow.addView(v)
        }
        btnRow.removeAllViews()
        for (it in items) {
            val icon = it.icon
            if (iconActions && icon != null) {
                val tint = if (icon == Ic.TRASH) Xo.RED else Xo.TEXT
                btnRow.addView(Xo.iconButton(ctx, Xo.icon(ctx, icon, tint, 21f), it.label, 46f) { _ -> it.action() })
                continue
            }
            val b = MaterialButton(ctx, null, com.google.android.material.R.attr.borderlessButtonStyle)
            b.text = it.label; b.textSize = 13f; b.isAllCaps = false
            b.minWidth = 0; b.minimumWidth = 0; b.setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
            b.insetTop = 0; b.insetBottom = 0
            b.setOnClickListener { _ -> it.action() }
            btnRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (44 * d).toInt()))
        }
        val maxW = (anchor.width - 16 * d).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        popup.width = min(card.measuredWidth, maxW)
        position(rect)
    }

    /**
     * V16: Schnellmenü wie Xodo – dunkle Karte mit Symbolen in bis zu zwei Reihen à vier; „⋮“ öffnet weitere Befehle.
     * Bis 4 Hauptbefehle: eine Reihe (+ ⋮). Mehr: erste Reihe 3 + ⋮, zweite Reihe die übrigen (max. 4).
     */
    /** Befehle hinter „⋮“ des zuletzt gezeigten Schnellmenüs (für Tests). */
    var moreItems: List<Item> = emptyList()
        private set

    fun showQuick(primary: List<Item>, more: List<Item>, rect: RectF, scale: Float = 1f, drawables: Map<Item, android.graphics.drawable.Drawable> = emptyMap(), firstRow: Int = 3) {
        moreItems = more
        colorRow.removeAllViews(); colorRow.visibility = View.GONE
        btnRow.removeAllViews()
        card.setCardBackgroundColor(QUICK_BG)
        val rows = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        // V23: Größe einstellbar (Seitenansicht 125 %), eigene Symbole (Werkzeuge) möglich, beliebig viele Reihen à vier
        val iconDp = 22f * scale; val btnDp = 50f * scale
        fun iconOf(it: Item): View {
            val ic = it.icon ?: Ic.DOT
            return Xo.iconButton(ctx, drawables[it] ?: Xo.icon(ctx, ic, Xo.TEXT, iconDp), it.label, btnDp) { _ -> it.action() }
        }
        val moreBtn: View? = if (more.isEmpty()) null else Xo.iconButton(ctx, Xo.icon(ctx, Ic.MORE, Xo.TEXT, iconDp), tr("Weitere"), btnDp) { v ->
            val pm = androidx.appcompat.widget.PopupMenu(ctx, v)
            more.forEachIndexed { i, m -> pm.menu.add(0, i, i, m.label) }
            pm.setOnMenuItemClickListener { mi -> more[mi.itemId].action(); true }
            pm.show()
        }
        val r1 = LinearLayout(ctx)
        if (primary.size <= 4) { primary.forEach { r1.addView(iconOf(it)) }; moreBtn?.let { r1.addView(it) }; rows.addView(r1) }
        else {
            // V43 (E): [firstRow] Befehle in der ersten Reihe vor „⋮“ (Markierungsmenü: 4 inkl. „Übersetzen“)
            primary.take(firstRow).forEach { r1.addView(iconOf(it)) }; moreBtn?.let { r1.addView(it) }; rows.addView(r1)
            for (chunk in primary.drop(firstRow).chunked(4)) rows.addView(LinearLayout(ctx).apply { chunk.forEach { addView(iconOf(it)) } })
        }
        btnRow.addView(rows)
        val maxW = (anchor.width - 16 * d).toInt()
        card.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        popup.width = min(card.measuredWidth, maxW)
        position(rect)
    }

    fun move(rect: RectF) {
        if (popup.isShowing) position(rect)
    }

    private fun position(rect: RectF) {
        val pw = popup.width; val ph = card.measuredHeight
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val gap = 12 * d
        var y = rect.top - ph - gap
        if (y < 0) y = rect.bottom + gap + 22 * d
        if (y + ph > anchor.height) y = max(0f, anchor.height - ph - gap)
        val x = (rect.centerX() - pw / 2f).coerceIn(8 * d, max(8 * d, anchor.width - pw - 8 * d))
        val wx = loc[0] + x.toInt(); val wy = loc[1] + y.toInt()
        try { if (popup.isShowing) popup.update(wx, wy, pw, -1) else popup.showAtLocation(anchor, Gravity.NO_GRAVITY, wx, wy) } catch (_: Exception) {}
    }

    fun dismiss() { try { popup.dismiss() } catch (_: Exception) {} }

    /** Für Tests/Bildschirmfotos. */
    val content: View get() = card
}

/** Vorlesen (Text-to-Speech) mit lokaler Android-Sprachausgabe; meldet den gerade gesprochenen Satz. */
class Speaker(ctx: Context, private val onSpan: (Span?) -> Unit, private val onState: (Boolean) -> Unit,
              private val onUnavailable: () -> Unit) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var pending: Pair<ReflowDoc, Int>? = null
    private var generation = 0
    var speaking = false
        private set
    var rate = 1f
    private var lastStart = -1
    private var rd: ReflowDoc? = null
    var locale: Locale = Locale.GERMAN

    init {
        tts = try {
            TextToSpeech(ctx.applicationContext) { status ->
                main.post {
                    ready = status == TextToSpeech.SUCCESS
                    failed = !ready
                    DebugLog.i("Sprachausgabe: ${if (ready) "bereit" else "nicht verfügbar (Status $status)"}")
                    val request = pending
                    pending = null
                    if (request != null && (!ready || !speak(request.first, request.second))) onUnavailable()
                }
            }
        } catch (e: Exception) { failed = true; null }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { update(id) { span(id)?.let { lastStart = it.start; onSpan(it) } } }
            override fun onDone(id: String) { if (id.contains("_last_")) update(id) { speaking = false; onSpan(null); onState(false) } }
            override fun onError(id: String, errorCode: Int) { update(id) { stop(); onUnavailable() } }
            @Deprecated("Deprecated in Java") override fun onError(id: String) { onError(id, TextToSpeech.ERROR) }
        })
    }

    private fun update(id: String, action: () -> Unit) {
        main.post { if (id.substringBefore('_').toIntOrNull() == generation) action() }
    }

    private fun span(id: String): Span? = id.substringAfterLast('_').split('-').takeIf { it.size == 2 }?.let { Span(it[0].toInt(), it[1].toInt()) }

    /** Fehlt eine Sprachausgabe? */
    val unavailable get() = failed || (ready && (tts?.engines?.isEmpty() != false))

    fun speak(doc: ReflowDoc, from: Int): Boolean {
        if (failed) return false
        if (!ready) { pending = doc to from; return true }
        val t = tts ?: return false
        rd = doc
        pause()
        val voice = t.voices.orEmpty().filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language &&
            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .sortedWith(compareByDescending<android.speech.tts.Voice> { it.locale == locale }.thenByDescending { it.quality })
            .firstOrNull() ?: return false
        if (t.setVoice(voice) != TextToSpeech.SUCCESS) return false
        t.setSpeechRate(rate)
        val text = doc.text
        val start = from.coerceIn(0, text.length)
        val end = min(text.length, start + 30000)
        val it = BreakIterator.getSentenceInstance(locale)
        it.setText(text.substring(start, end))
        var s = it.first(); var e = it.next()
        val parts = ArrayList<Span>()
        while (e != BreakIterator.DONE) {
            val a = start + s; val b = start + e
            if (text.substring(a, b).isNotBlank()) parts.add(Span(a, b))
            s = e; e = it.next()
        }
        if (parts.isEmpty()) return false
        for ((i, p) in parts.withIndex()) {
            val id = "${generation}_${if (i == parts.size - 1) "last" else "u"}_${p.start}-${p.end}"
            if (t.speak(text.substring(p.start, p.end).replace('\n', ' '), if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) {
                stop()
                return false
            }
        }
        speaking = true; onState(true)
        DebugLog.i("Vorlesen ab Offset $from (${parts.size} Sätze, Tempo $rate)")
        return true
    }

    fun pause() { generation++; pending = null; tts?.stop(); speaking = false; onState(false) }
    fun resume() { val d = rd ?: return; if (lastStart >= 0 && !speak(d, lastStart)) onUnavailable() }
    fun stop() { pause(); rd = null; lastStart = -1; onSpan(null) }
    fun shutdown() { generation++; pending = null; try { tts?.shutdown() } catch (_: Exception) {} }
}

@Suppress("unused") private fun unusedTv(t: TextView) = t
