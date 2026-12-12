package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.PathParser
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlin.math.cos
import kotlin.math.sin

/**
 * V5: Gestaltung nach der Designvorlage (dunkles Thema, Cyan als Akzent, schlichte Liniensymbole).
 * Farben aus der Vorlage gemessen.
 */
object Xo {
    const val BG = 0xFF121116.toInt()
    const val SURFACE = 0xFF323136.toInt()
    const val SEL = 0xFF414045.toInt()
    const val TEXT = 0xFFF3F3F3.toInt()
    const val TEXT2 = 0xFF979797.toInt()
    const val ACCENT = 0xFF00C8FC.toInt()
    const val DIM = 0xFF6A6B70.toInt()
    const val RED = 0xFFF2616B.toInt()
    const val BADGE = 0xFF7F7F7F.toInt()
    const val PAGE_BG = 0xFF1F1E23.toInt()

    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(ctx: Context, v: Float) = (v * ctx.resources.displayMetrics.density).toInt()

    fun ripple(ctx: Context, bg: Int = Color.TRANSPARENT, radiusDp: Float = 0f, borderless: Boolean = false): Drawable {
        val content = if (bg == Color.TRANSPARENT && radiusDp == 0f) null else GradientDrawable().apply { setColor(bg); cornerRadius = radiusDp * ctx.resources.displayMetrics.density }
        val mask = if (borderless) null else GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = radiusDp * ctx.resources.displayMetrics.density }
        return RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, mask)
    }

    fun text(ctx: Context, t: CharSequence, sizeSp: Float = 16f, color: Int = TEXT, medium: Boolean = true, lines: Int = 1) = TextView(ctx).apply {
        text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp); setTextColor(color)
        if (medium) typeface = MEDIUM
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
    }

    /** Symbolknopf (48 dp) mit Liniensymbol. */
    fun iconButton(ctx: Context, icon: Drawable, desc: String, sizeDp: Float = 48f, click: (View) -> Unit) = ImageView(ctx).apply {
        setImageDrawable(icon); contentDescription = desc; tooltipText = desc
        scaleType = ImageView.ScaleType.CENTER
        background = ripple(ctx, borderless = true)
        setOnClickListener { click(it) }
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp))
    }

    fun icon(ctx: Context, ic: Ic, color: Int = TEXT, sizeDp: Float = 24f) = LineIcon(ctx, ic, color, sizeDp)

    /** Kopfleiste wie in der Vorlage: Zurück, Titel, rechts Symbole. */
    class TopBar(val ctx: Context) : LinearLayout(ctx) {
        val nav: ImageView
        val title: TextView
        val actions: LinearLayout
        init {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(BG)
            minimumHeight = dp(ctx, 60f)
            setPadding(dp(ctx, 4f), 0, dp(ctx, 4f), 0)
            nav = iconButton(ctx, icon(ctx, Ic.BACK), tr("Zurück")) {}
            addView(nav)
            title = text(ctx, "", 21f).apply { setPadding(dp(ctx, 12f), 0, dp(ctx, 8f), 0) }
            addView(title, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            actions = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            addView(actions)
        }
        fun action(ic: Ic, desc: String, color: Int = TEXT, click: (View) -> Unit): ImageView =
            iconButton(ctx, icon(ctx, ic, color), desc, 48f, click).also { actions.addView(it) }
        fun textAction(t: String, color: Int = TEXT, click: (View) -> Unit): TextView =
            text(ctx, t, 15f, color).apply {
                isAllCaps = true; letterSpacing = 0.02f; gravity = Gravity.CENTER
                setPadding(dp(ctx, 12f), 0, dp(ctx, 12f), 0); minHeight = dp(ctx, 48f)
                background = ripple(ctx, radiusDp = 6f); setOnClickListener { click(it) }
            }.also { actions.addView(it) }
    }

    /** Abgerundetes Werkzeug-Kärtchen („Für Sie ausgewählt“). */
    fun card(ctx: Context, ic: Ic, label: String, wDp: Float = 104f, click: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        background = ripple(ctx, SURFACE, 8f)
        setPadding(dp(ctx, 6f), dp(ctx, 12f), dp(ctx, 6f), dp(ctx, 10f))
        addView(ImageView(ctx).apply { setImageDrawable(LineIcon(ctx, ic, TEXT, 30f, ACCENT)) }, LinearLayout.LayoutParams(dp(ctx, 34f), dp(ctx, 34f)))
        addView(text(ctx, label, 13.5f, TEXT, lines = 2).apply { gravity = Gravity.CENTER; setPadding(0, dp(ctx, 8f), 0, 0); setLineSpacing(0f, 0.95f) })
        setOnClickListener { click() }
        contentDescription = label
        layoutParams = LinearLayout.LayoutParams(dp(ctx, wDp), dp(ctx, 108f)).apply { marginEnd = dp(ctx, 8f) }
    }

    /** Listenzeile mit Symbol links (Menüblatt, Einstellungen). */
    fun row(ctx: Context, ic: Ic?, label: CharSequence, sub: CharSequence? = null, trailing: View? = null, enabled: Boolean = true, color: Int = TEXT, click: (() -> Unit)?) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(ctx, 56f)
        setPadding(dp(ctx, 20f), dp(ctx, 6f), dp(ctx, 16f), dp(ctx, 6f))
        if (ic != null) addView(ImageView(ctx).apply { setImageDrawable(LineIcon(ctx, ic, if (enabled) color else DIM, 24f)) }, LinearLayout.LayoutParams(dp(ctx, 26f), dp(ctx, 26f)).apply { marginEnd = dp(ctx, 22f) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(ctx, label, 17f, if (enabled) color else DIM, lines = 2))
        if (!sub.isNullOrBlank()) col.addView(text(ctx, sub, 14f, TEXT2, medium = true, lines = 3).apply { setPadding(0, dp(ctx, 2f), 0, 0) })
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing)
        if (click != null && enabled) { background = ripple(ctx); setOnClickListener { click() } }
        contentDescription = label
    }

    fun divider(ctx: Context, insetDp: Float = 20f) = View(ctx).apply {
        setBackgroundColor(SEL)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1f)).apply { marginStart = dp(ctx, insetDp); marginEnd = dp(ctx, insetDp); topMargin = dp(ctx, 4f); bottomMargin = dp(ctx, 4f) }
    }

    fun section(ctx: Context, t: String, color: Int = TEXT) = text(ctx, t, 16f, color).apply { setPadding(dp(ctx, 20f), dp(ctx, 18f), dp(ctx, 20f), dp(ctx, 8f)) }

    /** Dunkles Blatt von unten mit Griff (wie in der Vorlage). */
    fun sheet(ctx: Context, content: View, scroll: Boolean = true): BottomSheetDialog {
        val sh = BottomSheetDialog(ctx)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; background = GradientDrawable().apply { setColor(SURFACE); cornerRadii = FloatArray(8) { i -> if (i < 4) 18f * ctx.resources.displayMetrics.density else 0f } } }
        root.addView(View(ctx).apply { background = GradientDrawable().apply { setColor(0xFF5C5B60.toInt()); cornerRadius = 99f } },
            LinearLayout.LayoutParams(dp(ctx, 36f), dp(ctx, 4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(ctx, 10f); bottomMargin = dp(ctx, 6f) })
        if (scroll) root.addView(ScrollView(ctx).apply { addView(content); isVerticalScrollBarEnabled = false }) else root.addView(content)
        sh.setContentView(root)
        (root.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
        sh.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sh.behavior.skipCollapsed = true
        sh.show()
        return sh
    }

    /** Waagerechte Reihe von Kärtchen. */
    fun cardRow(ctx: Context, cards: List<View>) = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        setPadding(dp(ctx, 16f), 0, dp(ctx, 8f), 0)
        addView(LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; cards.forEach { addView(it) } })
    }

    /** Unterstrichene Symbol-Reiter (Lesezeichen / Gliederung / Anmerkungen). */
    class IconTabs(ctx: Context, icons: List<Pair<Ic, String>>, selected: Int, val onSelect: (Int) -> Unit) : LinearLayout(ctx) {
        private val cells = ArrayList<FrameLayout>()
        var current = selected; private set
        init {
            orientation = HORIZONTAL; setBackgroundColor(BG)
            icons.forEachIndexed { i, (ic, desc) ->
                val f = FrameLayout(ctx).apply { background = ripple(ctx); contentDescription = desc; setOnClickListener { select(i) } }
                f.addView(ImageView(ctx).apply { tag = ic }, FrameLayout.LayoutParams(dp(ctx, 28f), dp(ctx, 28f), Gravity.CENTER))
                f.addView(View(ctx).apply { setBackgroundColor(ACCENT) }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 3f), Gravity.BOTTOM))
                addView(f, LayoutParams(0, dp(ctx, 56f), 1f)); cells.add(f)
            }
            paint()
        }
        fun select(i: Int) { current = i; paint(); onSelect(i) }
        private fun paint() = cells.forEachIndexed { i, f ->
            val iv = f.getChildAt(0) as ImageView
            iv.setImageDrawable(LineIcon(context, iv.tag as Ic, if (i == current) ACCENT else TEXT, 26f))
            f.getChildAt(1).visibility = if (i == current) View.VISIBLE else View.INVISIBLE
        }
    }

    /** Runder bzw. quadratischer Cyan-Knopf „+“. */
    fun fab(ctx: Context, square: Boolean, ic: Ic = Ic.PLUS, desc: String = tr("Hinzufügen"), click: (View) -> Unit) = ImageView(ctx).apply {
        setImageDrawable(LineIcon(ctx, ic, Color.WHITE, 28f, stroke = 2.2f))
        scaleType = ImageView.ScaleType.CENTER
        background = RippleDrawable(ColorStateList.valueOf(0x44FFFFFF), GradientDrawable().apply {
            setColor(ACCENT); if (square) cornerRadius = 10f * ctx.resources.displayMetrics.density else shape = GradientDrawable.OVAL
        }, null)
        elevation = 6f * ctx.resources.displayMetrics.density
        contentDescription = desc; tooltipText = desc
        setOnClickListener { click(it) }
    }

    /** Schnellwahl über dem „+“-Knopf (Beschriftung links, runder Cyan-Knopf rechts). */
    fun speedDial(activityRoot: ViewGroup, anchorFab: ImageView, items: List<Triple<Ic, String, () -> Unit>>) {
        val ctx = activityRoot.context
        val overlay = FrameLayout(ctx).apply { setBackgroundColor(0xB3000000.toInt()); isClickable = true }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        fun close() { activityRoot.removeView(overlay); anchorFab.setImageDrawable(LineIcon(ctx, Ic.PLUS, Color.WHITE, 28f, stroke = 2.2f)); anchorFab.bringToFront() }
        for ((ic, label, run) in items) {
            col.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                addView(text(ctx, label, 17f).apply {
                    background = GradientDrawable().apply { setColor(0xFF1E1D22.toInt()); cornerRadius = 4f * ctx.resources.displayMetrics.density }
                    setPadding(dp(ctx, 12f), dp(ctx, 8f), dp(ctx, 12f), dp(ctx, 8f))
                })
                addView(ImageView(ctx).apply {
                    setImageDrawable(LineIcon(ctx, ic, Color.WHITE, 24f))
                    scaleType = ImageView.ScaleType.CENTER
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
                }, LinearLayout.LayoutParams(dp(ctx, 50f), dp(ctx, 50f)).apply { marginStart = dp(ctx, 10f) })
                setOnClickListener { close(); run() }
                contentDescription = label
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(ctx, 18f); marginEnd = dp(ctx, 7f) })
        }
        overlay.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = (activityRoot.height - anchorFab.let { val loc = IntArray(2); val rl = IntArray(2); it.getLocationInWindow(loc); activityRoot.getLocationInWindow(rl); loc[1] - rl[1] }).coerceAtLeast(dp(ctx, 90f)) + dp(ctx, 8f)
            marginEnd = dp(ctx, 16f)
        })
        overlay.setOnClickListener { close() }
        activityRoot.addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        anchorFab.bringToFront()
        anchorFab.setImageDrawable(LineIcon(ctx, Ic.CLOSE, Color.WHITE, 28f, stroke = 2.2f))
        anchorFab.setOnClickListener(null)
        anchorFab.setOnClickListener { close(); anchorFab.setOnClickListener { speedDial(activityRoot, anchorFab, items) } }
    }

    /** Menü als dunkles Blatt mit Symbolen; Untermenüs öffnen eine zweite Ebene mit „‹“. */
    fun menuSheet(a: Activity, menu: Menu, header: View?, iconOf: (Int) -> Ic?, groupBreaks: Set<Int>, onPick: (MenuItem) -> Unit): BottomSheetDialog {
        val ctx = a
        val host = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(ctx, 16f)) }
        lateinit var dlg: BottomSheetDialog
        fun fill(m: Menu, sub: MenuItem?) {
            host.removeAllViews()
            if (sub == null) header?.let { (it.parent as? ViewGroup)?.removeView(it); host.addView(it) }
            else host.addView(row(ctx, Ic.BACK, sub.title.toString().replace(" …", ""), click = { fill(menu, null) }).apply { (getChildAt(1) as ViewGroup).getChildAt(0).let { (it as TextView).setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f) } })
            var lastGroup = -1
            for (i in 0 until m.size()) {
                val it = m.getItem(i)
                if (!it.isVisible) continue
                if (sub == null && lastGroup != -1 && it.groupId != lastGroup && it.groupId in groupBreaks) host.addView(divider(ctx))
                lastGroup = it.groupId
                val trailing: View? = when {
                    it.hasSubMenu() -> ImageView(ctx).apply { setImageDrawable(LineIcon(ctx, Ic.CHEV_RIGHT, TEXT, 20f)) }
                    it.isCheckable -> com.google.android.material.materialswitch.MaterialSwitch(ctx).apply { isChecked = it.isChecked; isClickable = false; isFocusable = false }
                    else -> null
                }
                host.addView(row(ctx, iconOf(it.itemId) ?: Ic.DOT, it.title.toString(), trailing = trailing, enabled = it.isEnabled) {
                    if (it.hasSubMenu()) fill(it.subMenu!!, it) else { dlg.dismiss(); onPick(it) }
                })
            }
        }
        fill(menu, null)
        dlg = sheet(ctx, host)
        dlg.behavior.isDraggable = false
        return dlg
    }
}

/** Liniensymbole im 24er-Raster (nach der Vorlage: dünne, runde Striche). */
enum class Ic(val stroke: String, val fill: String = "", val accent: String = "") {
    BACK("M15 5L8 12L15 19"),
    CLOSE("M6 6L18 18M18 6L6 18"),
    SEARCH(circ(10.5f, 10.5f, 6.5f) + "M15.3 15.3L20.5 20.5"),
    GEAR(""),
    SLIDERS("M3 7H7M11 7H21M3 12H13M17 12H21M3 17H5M9 17H21" + circ(9f, 7f, 2f) + circ(15f, 12f, 2f) + circ(7f, 17f, 2f)),
    /** V36: Text direkt auf der Seite schreiben (↙ im Kreis) bzw. zurück zur Eingabekarte (↖ im Kreis). */
    TO_PAGE(circ(12f, 12f, 9f) + "M15.5 8.5L8.5 15.5M8.5 10.5V15.5H13.5"),
    TO_CARD(circ(12f, 12f, 9f) + "M15.5 15.5L8.5 8.5M8.5 13.5V8.5H13.5"),
    GRID("M4 4H10.5V10.5H4ZM13.5 4H20V10.5H13.5ZM4 13.5H10.5V20H4ZM13.5 13.5H20V20H13.5Z"),
    GLASSES(circ(7f, 15f, 3.6f) + circ(17f, 15f, 3.6f) + "M10.6 15Q12 13.6 13.4 15M3.4 15V6.5M20.6 15V6.5"),
    BOOKMARK("M6.5 3.5H17.5V20.5L12 16.2L6.5 20.5Z"),
    BOOKMARK_ON("", "M6.5 3.5H17.5V20.5L12 16.2L6.5 20.5Z"),
    LIST("M9 6H20M9 12H20M9 18H20", circ(4.8f, 6f, 1.2f) + circ(4.8f, 12f, 1.2f) + circ(4.8f, 18f, 1.2f)),
    MORE("", circ(12f, 5f, 1.8f) + circ(12f, 12f, 1.8f) + circ(12f, 19f, 1.8f)),
    DOTS6("", circ(9f, 6f, 1.5f) + circ(15f, 6f, 1.5f) + circ(9f, 12f, 1.5f) + circ(15f, 12f, 1.5f) + circ(9f, 18f, 1.5f) + circ(15f, 18f, 1.5f)),
    DOT("", circ(12f, 12f, 1.6f)),
    UNDO("M8.5 14L4 9.5L8.5 5M4 9.5H14.5A5 5 0 0 1 14.5 19.5H11"),
    REDO("M15.5 14L20 9.5L15.5 5M20 9.5H9.5A5 5 0 0 0 9.5 19.5H13"),
    EYE("M2 12Q12 2.5 22 12Q12 21.5 2 12Z" + circ(12f, 12f, 3.2f)),
    CHEV_DOWN("M6 9L12 15L18 9"),
    CHEV_UP("M6 15L12 9L18 15"),
    CHEV_RIGHT("M9 5.5L15.5 12L9 18.5"),
    CHEV_LEFT("M15 5.5L8.5 12L15 18.5"),
    ALIGN_LEFT("M4 6H20M4 10H14M4 14H20M4 18H14"),
    ALIGN_CENTER("M4 6H20M7 10H17M4 14H20M7 18H17"),
    ALIGN_RIGHT("M4 6H20M10 10H20M4 14H20M10 18H20"),
    VALIGN_TOP("M4 4H20M12 20V8M8 12L12 8L16 12"),
    VALIGN_MIDDLE("M4 12H20M12 3V8M9 6L12 9L15 6M12 21V16M9 18L12 15L15 18"),
    VALIGN_BOTTOM("M4 20H20M12 4V16M8 12L12 16L16 12"),
    EDIT("M4 20H8L19 9L15 5L4 16ZM13.5 6.5L17.5 10.5"),
    NONE_COLOR("M12 3A9 9 0 1 0 12.01 3ZM5.6 18.4L18.4 5.6"),
    EXPAND_ALL("M5 12H19M8.5 7L12 3.5L15.5 7M8.5 17L12 20.5L15.5 17"),
    COLLAPSE_ALL("M5 12H19M8.5 4.5L12 8L15.5 4.5M8.5 19.5L12 16L15.5 19.5"),
    SENTENCE("M4 8H20M4 15H14", circ(18f, 15f, 1.35f)),
    PARAGRAPH("M13 5V20M17 5V20M20 5H10a4 4 0 0 0 0 8h3"),
    UNDERLINE("M7 4V11A5 5 0 0 0 17 11V4M4 20H20"),
    STRIKE("M7 7C7 3 17 3 17 7M7 17C7 21 17 21 17 17C17 14 14 13 12 12M4 12H20"),
    SQUIGGLE("M4 15Q6 10 8 15T12 15T16 15T20 15"),
    PLUS("M12 5V19M5 12H19"),
    SHARE("M4 4.5L20.5 12L4 19.5L6.8 12ZM6.8 12H12.5"),
    EXPORT("M12 3V14M8 7L12 3L16 7M7.5 10.5H5V21H19V10.5H16.5"),
    PRINT("M7 8.5V3.5H17V8.5M7 17H4V9H20V17H17M7 13.5H17V21H7Z"),
    PAGES_EDIT("M14 3H6V21H11M14 3L18.5 7.5V11M14 3V7.5H18.5M12.5 20.5L13 17.5L18.5 12L21 14.5L15.5 20Z"),
    VIEW_SET("M14 3H5V21H19V8ZM14 3V8H19" + circ(12f, 14.5f, 2.2f)),
    STAR("M12 3.2L14.6 9L20.8 9.5L16.1 13.6L17.5 19.8L12 16.5L6.5 19.8L7.9 13.6L3.2 9.5L9.4 9Z"),
    STAR_ON("", "M12 3.2L14.6 9L20.8 9.5L16.1 13.6L17.5 19.8L12 16.5L6.5 19.8L7.9 13.6L3.2 9.5L9.4 9Z"),
    FOLDER("M3 6H9L11 8.2H21V19H3Z"),
    FILE("M14 3H6V21H18V7ZM14 3V7H18"),
    FILES("M14 3H6V21H18V7ZM14 3V7H18M9 12H15M9 16H15"),
    SIGN_DOC("M14 3H6V21H18V7ZM14 3V7H18", accent = "M8.5 17C9.5 13 11.2 13 11 16C10.8 18.5 13 14.2 15.5 16"),
    CONVERT("M10 3H14.5L19 7.5V21H10M14.5 3V7.5H19", accent = "M3 13H11.5M8.5 10L11.5 13L8.5 16"),
    MERGE("M12 3V21", accent = "M3 12H9M6 9L9 12L6 15M21 12H15M18 9L15 12L18 15"),
    EXTRACT("M4 4H10V10H4ZM4 14H10V20H4Z", accent = "M13 12H20M17 9L20 12L17 15"),
    COMPRESS("M9 9H15V15H9Z", accent = "M12 2V6.5M10 4.5L12 6.5L14 4.5M12 22V17.5M10 19.5L12 17.5L14 19.5M2 12H6.5M4.5 10L6.5 12L4.5 14M22 12H17.5M19.5 10L17.5 12L19.5 14"),
    REDUCE("M3 13L12 9L21 13L12 17ZM3 17L12 21L21 17", accent = "M12 2V7.5M9.5 5L12 7.5L14.5 5"),
    ROTATE("M19.5 12A7.5 7.5 0 1 1 17 6.4M18 2.5V7H13.5"),
    ROTATE_L("M4.5 12A7.5 7.5 0 1 0 7 6.4M6 2.5V7H10.5"),
    TRASH("M4 6.5H20M9 6.5V4H15V6.5M6 6.5L7 21H17L18 6.5M10 10.5V17M14 10.5V17"),
    CROP("M6 2V18H22M2 6H18V22"),
    COPY("M8 8H20V20H8ZM16 8V4H4V16H8"),
    LAYERS("M12 3L21 8L12 13L3 8ZM3 12L12 17L21 12M3 16L12 21L21 16"),
    SPEAKER("M4 9H8L13 5V19L8 15H4ZM16 9Q18 12 16 15M18.5 6.5Q22.5 12 18.5 17.5"),
    FULLSCREEN("M4 9V4H9M15 4H20V9M20 15V20H15M9 20H4V15"),
    TOOLBOX("M4 4H10V10H4ZM14 14L20 20M20 14L14 20" + circ(17f, 7f, 3f), accent = "M4 14H10V20H4Z"),
    SIGN("M14.5 3.5L20.5 9.5L11 19H5V13ZM5 19L3 21M12 6L18 12" + circ(9.5f, 14.5f, 1.3f)),
    IMAGE("M3 5H21V19H3ZM3 16L8.5 10.5L13.5 15.5L16.5 12.5L21 17" + circ(16f, 8.5f, 1.6f)),
    CAMERA("M3 7.5H7.5L9.3 4.5H14.7L16.5 7.5H21V20H3Z" + circ(12f, 13.5f, 3.8f)),
    MARKS_EXPORT("M14 3H6V21H18V7ZM14 3V7H18", accent = "M8.5 11.5H15.5M8.5 15H15.5M8.5 18.5H12.5"),
    SAVE("M5 3H16L21 8V21H5ZM8 3V8H15V3M8 21V14H18V21"),
    /** V33: Anhänge */
    PAPERCLIP("M16.5 7V16.2Q16.5 20.5 12.2 20.5Q8 20.5 8 16.2V6Q8 3 11 3Q14 3 14 6V15.5Q14 17.5 12.2 17.5Q10.5 17.5 10.5 15.5V8"),
    MUSIC("M9.5 17.5V5.5L20 3.5V15.5", circ(7f, 17.5f, 2.5f) + circ(17.5f, 15.5f, 2.5f)),
    DOWNLOAD("M12 3V15M7 10L12 15L17 10M4 17V21H20V17"),
    INFO(circ(12f, 12f, 9f) + "M12 11V17", circ(12f, 7.6f, 1.2f)),
    KEYBOARD("M3 6H21V18H3ZM7 14.5H17", circ(7f, 9.5f, 0.9f) + circ(10.3f, 9.5f, 0.9f) + circ(13.6f, 9.5f, 0.9f) + circ(17f, 9.5f, 0.9f)),
    PALETTE("M12 3A9 9 0 1 0 12 21C13.6 21 13.6 19 12.6 18C11.6 17 12.4 15 14 15H16A5 5 0 0 0 21 10C21 6 17 3 12 3Z", circ(7.5f, 11f, 1.2f) + circ(10f, 7f, 1.2f) + circ(15f, 7.5f, 1.2f)),
    FORM("M5 3H19V21H5ZM8 8H16M8 12H16M8 16H12.5"),
    REDACT("M3 6.5H17M3 12H13M3 17.5H11M15.5 13.5L21 19M21 13.5L15.5 19"),
    STAMP("M9 12V9.5A3 3 0 1 1 15 9.5V12ZM4 12H20V16.5H4ZM6 20H18"),
    COMMENT("M4 4H20V16H11L6 20V16H4Z"),
    COMMENTS("M8 8.5H21V17.5H18V20.5L15 17.5H8ZM5.5 14H3V3H16V5.5"),
    TAG("M3 12V3H12L21 12L12 21Z" + circ(7.5f, 7.5f, 1.4f)),
    SPLIT("M3 4H10V20H3ZM14 4H21V20H14Z"),
    ADD_PAGE("M14 3H6V21H12M14 3L18.5 7.5V12.5M14 3V7.5H18.5", accent = "M17.5 15V21.5M14.3 18.2H20.7"),
    BUG("M8 9H16V17A4 4 0 0 1 8 17ZM9 9A3 3 0 0 1 15 9M4 12H8M16 12H20M4.5 17.5H8M16 17.5H19.5M12 11V20"),
    POWER("M12 3V12M7 6.5A7.5 7.5 0 1 0 17 6.5"),
    OPEN_WITH("M14 4H20V10M20 4L11 13M18 14V20H4V6H10"),
    CHECK("M5 12.5L10 17.5L19 7"),
    SORT("M7 4V20M3.5 16.5L7 20L10.5 16.5M17 20V4M13.5 7.5L17 4L20.5 7.5"),
    FILTER("M3 5H21L14 13V20L10 18V13Z"),
    PAGE_SINGLE("M14 4H7V20H17V7ZM14 4V7H17"),
    PAGE_DOUBLE("M2.5 5H10.5V19H2.5ZM13.5 5H21.5V19H13.5Z"),
    PAGE_COVER("M13.5 5H21.5V19H13.5Z", accent = ""),
    VSCROLL("M5 3V9H19V3M5 21V15H19V21M12 9V15"),
    VIEW_MODE("M4 4H10V9.5H4ZM4 14.5H10V20H4ZM14 6.75H20M14 17.25H20M17.2 4L20 6.75L17.2 9.5M17.2 14.5L20 17.25L17.2 20"),
    PEN("M4 20L5 15L16 4L20 8L9 19ZM14 6L18 10"),
    RULER("M3.5 15.5L15.5 3.5L20.5 8.5L8.5 20.5ZM7 12L9 14M9.5 9.5L12.5 12.5M12 7L14 9M14.5 4.5L17.5 7.5"),
    HOME_ADD("M3 11L12 3L21 11M5 9.5V21H19V9.5M12 11V17M9 14H15"),
    HIGHLIGHTER("M9 15L4 20H9.5L11 18.5M9 15L17 7L20 10L12 18L9 15", accent = "M13 20.5H20"),
    TEXT_A("M6.5 17L12 4L17.5 17M8.5 12.5H15.5", accent = "M4 20.5H20"),
    SHAPES("M4 4H11V11H4ZM4 20L7.5 14L11 20Z" + circ(17f, 7.5f, 3.5f) + "M14 14L20 20M20 14L14 20"),
    INSERT("M3 6.5H14M3 6.5V20H18V12M3 16.5L8 11.5L12 15.5L14 13.5L18 17.5", accent = "M19 3V9M16 6H22"),
    FILL_SIGN("M5 3H15L19 7V12M5 3V21H11M8 9H14M8 13H12", accent = "M13 21C14 17 15.5 17 15.4 19.5C15.3 21.5 17 18 19.5 19.5"),
    PASTE("M9 3.5H15V6.5H9ZM7 5H5V21H19V5H17"),
    MOVE("M12 3V21M3 12H21M9 6L12 3L15 6M9 18L12 21L15 18M6 9L3 12L6 15M18 9L21 12L18 15"),
    HAND(""),
    HISTORY("M3.5 12A8.5 8.5 0 1 0 6 6M3.5 3.5V8H8M12 7.5V12L15 14"),
    LOCK("M6 11H18V21H6ZM8.5 11V8A3.5 3.5 0 0 1 15.5 8V11"),
    FLATTEN("M3 14L12 18L21 14M3 18L12 22L21 18", accent = "M12 2.5V11M9 8L12 11L15 8"),
    TABS(""),
    SUN(circ(12f, 12f, 3.6f) + "M12 3V5M12 19V21M3 12H5M19 12H21M5.6 5.6L7 7M17 17L18.4 18.4M5.6 18.4L7 17M17 7L18.4 5.6"),
    MOON("M19.5 14.5A8 8 0 1 1 9.5 4.5A6.5 6.5 0 0 0 19.5 14.5Z"),
    HOME("M3 11L12 3L21 11M5 9.5V21H19V9.5"),
    PEN_SET("M4 20L5 15L16 4L20 8L9 19Z", accent = "M14 21H21"),
    // V23: Websuche (Globus), Übersetzen (文/A), GPT (Funken)
    WEB(circ(12f, 12f, 8.5f) + "M3.5 12H20.5M12 3.5C8.8 6.5 8.8 17.5 12 20.5M12 3.5C15.2 6.5 15.2 17.5 12 20.5"),
    TRANSLATE("M3 5.5H12M7.5 3.5V5.5M5 5.5C5.6 8.8 7.8 11.2 11 12.5M10 5.5C9.4 8.8 7.2 11.2 4 12.8", accent = "M12.5 21L16.5 11.5L20.5 21M14 17.5H19"),
    GPT("M12 3L13.9 9.1L20 11L13.9 12.9L12 19L10.1 12.9L4 11L10.1 9.1Z", accent = "M18.5 3.5V7M16.75 5.25H20.25"),
    // V45: Griff zum Verschieben (Zusammenführen sortieren)
    DRAG("M5 9.5H19M5 14.5H19"),
    // V46: KI-Assistent – Fragen (Sprechblase mit ?), Zusammenfassen (Zeilen mit Funken), Gliederung (Liste mit Funken), Senden
    KI_ASK("M3.5 4.5H20.5V16H11L6.5 20V16H3.5Z" + "M10 8.2C10 7.1 10.9 6.5 12 6.5C13.1 6.5 14 7.2 14 8.2C14 9.6 12 9.7 12 11.3", circ(12f, 13.4f, 0.9f)),
    KI_SUMMARY("M3.5 6H13M3.5 10.5H11M3.5 15H13M3.5 19.5H9.5", accent = "M18 9L19 12L22 13L19 14L18 17L17 14L14 13L17 12Z"),
    KI_OUTLINE("M8.5 6H14M8.5 12H13M11.5 18H14", circ(4.5f, 6f, 1.2f) + circ(4.5f, 12f, 1.2f) + circ(7.5f, 18f, 1.2f), accent = "M18.5 9L19.5 12L22.5 13L19.5 14L18.5 17L17.5 14L14.5 13L17.5 12Z"),
    SEND("M4 12L20 4L14 20L11.5 13.5Z" + "M11.5 13.5L20 4"),
    ;
}

/** Kreis als SVG-Pfad. */
fun circ(cx: Float, cy: Float, r: Float) = "M${cx - r} ${cy}A$r $r 0 1 0 ${cx + r} ${cy}A$r $r 0 1 0 ${cx - r} ${cy}Z"

/** Zeichnet ein [Ic]-Symbol; [accent] färbt Akzentlinien (Kärtchen der Vorlage: Cyan-Details). */
class LineIcon(private val ctx: Context, private val ic: Ic, private val color: Int, sizeDp: Float = 24f, private val accent: Int = color, private val stroke: Float = 1.7f) : Drawable() {
    private val size = (sizeDp * ctx.resources.displayMetrics.density).toInt()
    private val ps = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val pf = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size

    override fun draw(c: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        c.save()
        c.translate(b.left + (b.width() - 24f * s) / 2f, b.top + (b.height() - 24f * s) / 2f)
        c.scale(s, s)
        ps.strokeWidth = stroke; ps.color = color; pf.color = color
        when (ic) {
            Ic.GEAR -> drawGear(c)
            Ic.HAND -> drawHand(c)
            Ic.PAGE_COVER -> {
                ps.pathEffect = DashPathEffect(floatArrayOf(2f, 1.6f), 0f); c.drawRect(2.5f, 5f, 10.5f, 19f, ps); ps.pathEffect = null
                c.drawPath(path(ic.stroke), ps)
            }
            else -> {
                if (ic.stroke.isNotEmpty()) c.drawPath(path(ic.stroke), ps)
                if (ic.fill.isNotEmpty()) c.drawPath(path(ic.fill), pf)
                if (ic.accent.isNotEmpty()) { ps.color = accent; c.drawPath(path(ic.accent), ps) }
            }
        }
        c.restore()
    }

    private fun drawGear(c: Canvas) {
        val p = Path()
        val teeth = 8
        for (i in 0 until teeth * 4) {
            val ang = Math.toRadians(i * 360.0 / (teeth * 4) - 90.0)
            val r = if ((i / 2) % 2 == 0) 9.3f else 7.1f
            val x = 12f + (r * cos(ang)).toFloat(); val y = 12f + (r * sin(ang)).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        c.drawPath(p, ps)
        c.drawCircle(12f, 12f, 3f, ps)
    }

    private fun drawHand(c: Canvas) {
        c.drawPath(path("M8 13V5.5A1.5 1.5 0 0 1 11 5.5V11M11 10V3.8A1.5 1.5 0 0 1 14 3.8V10.5M14 10V5A1.5 1.5 0 0 1 17 5V12M17 9A1.5 1.5 0 0 1 20 9V14.5C20 18.5 17.5 21 13.5 21H12.5C10 21 8.6 19.8 7.3 17.8L4.3 13.2A1.4 1.4 0 0 1 6.6 11.6L8 13.2"), ps)
    }

    override fun setAlpha(alpha: Int) { ps.alpha = alpha; pf.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { ps.colorFilter = cf; pf.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        private val cache = HashMap<String, Path>()
        fun path(d: String): Path = cache.getOrPut(d) { PathParser.createPathFromPathData(d) }
    }
}

/** Kästchen mit Zahl (offene Registerkarten), wie in der Vorlage. */
class TabCountIcon(ctx: Context, private val n: Int, tint: Int = Xo.TEXT) : Drawable() {
    private val size = (24 * ctx.resources.displayMetrics.density).toInt()
    private val ps = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.7f; color = tint }
    private val pt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint; textAlign = Paint.Align.CENTER; typeface = Xo.MEDIUM; textSize = 13f }
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun draw(c: Canvas) {
        val b = bounds; val s = minOf(b.width(), b.height()) / 24f
        c.save(); c.translate(b.left.toFloat(), b.top.toFloat()); c.scale(s, s)
        c.drawRoundRect(RectF(3.5f, 3.5f, 20.5f, 20.5f), 2.5f, 2.5f, ps)
        val t = if (n > 99) "∞" else n.toString()
        c.drawText(t, 12f, 12f - (pt.descent() + pt.ascent()) / 2f, pt)
        c.restore()
    }
    override fun setAlpha(alpha: Int) { ps.alpha = alpha; pt.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { ps.colorFilter = cf; pt.colorFilter = cf }
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

@Suppress("unused") private val keepColorDrawable = ColorDrawable::class
