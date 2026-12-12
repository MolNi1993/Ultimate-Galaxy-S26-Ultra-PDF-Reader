package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.io.Prefs

/** Werkzeug-Symbol der Leiste: Stift + Balken in der aktuellen Farbe (Art: Fläche, Linie, Durchstreichung). */
class ToolIconDrawable(ctx: Context, private val color: Int, private val type: MarkType, tint: Int) : Drawable() {
    private val pen = ContextCompat.getDrawable(ctx, R.drawable.ic_pen)!!.mutate().apply { setTint(tint) }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = this@ToolIconDrawable.color }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.resources.displayMetrics.density; this.color = Color.argb(120, 0, 0, 0) }
    private val size = (24 * ctx.resources.displayMetrics.density).toInt()

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = b.width() / 24f
        pen.setBounds(b.left, b.top - (2 * s).toInt(), b.right, b.bottom - (2 * s).toInt())
        pen.draw(canvas)
        val r = when (type) {
            MarkType.HIGHLIGHT -> RectF(b.left + 2 * s, b.top + 19.5f * s, b.right - 2 * s, b.top + 23.5f * s)
            MarkType.STRIKEOUT -> RectF(b.left + 2 * s, b.top + 20.5f * s, b.right - 2 * s, b.top + 22.5f * s)
            else -> RectF(b.left + 2 * s, b.top + 21.5f * s, b.right - 2 * s, b.top + 23.5f * s)
        }
        canvas.drawRoundRect(r, s, s, paint)
        canvas.drawRoundRect(r, s, s, outline)
    }

    override fun setAlpha(alpha: Int) { pen.alpha = alpha; paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Farbauswahl als Reihe runder Felder. */
object ColorRow {
    fun fill(row: LinearLayout, selected: Int, onPick: (Int) -> Unit) {
        row.removeAllViews()
        val ctx = row.context
        val d = ctx.resources.displayMetrics.density
        val ring = ContextCompat.getColor(ctx, R.color.brand)
        for ((i, c) in Prefs.PALETTE.withIndex()) {
            val cell = FrameLayout(ctx)
            cell.layoutParams = LinearLayout.LayoutParams(0, (48 * d).toInt(), 1f)
            val dot = View(ctx)
            val sel = (c and 0xFFFFFF) == (selected and 0xFFFFFF)
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(c)
                setStroke(((if (sel) 3.5f else 1f) * d).toInt(), if (sel) ring else Color.argb(90, 0, 0, 0))
            }
            val sz = ((if (sel) 38 else 32) * d).toInt()
            dot.layoutParams = FrameLayout.LayoutParams(sz, sz, Gravity.CENTER)
            dot.contentDescription = Prefs.PALETTE_NAMES[i]
            cell.addView(dot)
            cell.setOnClickListener { onPick(c); fill(row, c, onPick) }
            row.addView(cell)
        }
    }
}

fun MarkType.label() = when (this) {
    MarkType.HIGHLIGHT -> tr("Textmarker")
    MarkType.UNDERLINE -> tr("Unterstreichung")
    MarkType.STRIKEOUT -> tr("Durchstreichung")
    MarkType.SQUIGGLY -> tr("Wellenlinie")
}
