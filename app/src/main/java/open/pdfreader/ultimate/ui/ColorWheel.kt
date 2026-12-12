package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Farbkreis: Winkel = Farbton, Abstand zur Mitte = Sättigung. */
class ColorWheelView(ctx: Context) : View(ctx) {
    var hue = 0f; var sat = 1f
    var value = 1f
        set(v) { field = v; invalidate() }
    var onChange: (() -> Unit)? = null
    private var wheel: Bitmap? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    override fun onMeasure(w: Int, h: Int) {
        val s = min(MeasureSpec.getSize(w), (280 * d).toInt())
        setMeasuredDimension(MeasureSpec.getSize(w), s)
    }

    private val r get() = min(width, height) / 2f - 10 * d
    private val cx get() = width / 2f
    private val cy get() = height / 2f

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { wheel = null }

    private fun buildWheel(): Bitmap {
        val size = (r * 2).toInt().coerceAtLeast(2)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val colors = IntArray(13) { Color.HSVToColor(floatArrayOf((it * 30f) % 360f, 1f, 1f)) }
        val sweep = SweepGradient(size / 2f, size / 2f, colors, null)
        val radial = RadialGradient(size / 2f, size / 2f, size / 2f, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
        val pp = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = ComposeShader(sweep, radial, PorterDuff.Mode.SRC_OVER) }
        c.drawCircle(size / 2f, size / 2f, size / 2f, pp)
        return bmp
    }

    override fun onDraw(c: Canvas) {
        val w = wheel ?: buildWheel().also { wheel = it }
        c.drawBitmap(w, cx - r, cy - r, p)
        // Helligkeit als Abdunklung
        dim.color = Color.argb(((1f - value) * 255).toInt().coerceIn(0, 255), 0, 0, 0)
        c.drawCircle(cx, cy, r, dim)
        val a = Math.toRadians(hue.toDouble())
        // SweepGradient beginnt bei 3 Uhr im Uhrzeigersinn
        val x = cx + (cos(a) * sat * r).toFloat(); val y = cy + (sin(a) * sat * r).toFloat()
        ring.color = Color.WHITE; ring.strokeWidth = 4 * d; c.drawCircle(x, y, 11 * d, ring)
        ring.color = Color.BLACK; ring.strokeWidth = 1.5f * d; c.drawCircle(x, y, 13 * d, ring)
        p.color = Color.HSVToColor(floatArrayOf(hue, sat, value)); c.drawCircle(x, y, 9 * d, p)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val dx = e.x - cx; val dy = e.y - cy
        var h = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        if (h < 0) h += 360f
        hue = h; sat = (hypot(dx, dy) / r).coerceIn(0f, 1f)
        parent?.requestDisallowInterceptTouchEvent(true)
        invalidate(); onChange?.invoke()
        return true
    }

    val color get() = Color.HSVToColor(floatArrayOf(hue, sat, value))
    fun set(c: Int) { val hsv = FloatArray(3); Color.colorToHSV(c, hsv); hue = hsv[0]; sat = hsv[1]; value = hsv[2]; invalidate() }
}

/** Helligkeitsbalken unter dem Farbkreis. */
class ValueBar(ctx: Context, private val wheel: ColorWheelView) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * resources.displayMetrics.density }
    var onChange: (() -> Unit)? = null
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (40 * d).toInt())
    override fun onDraw(c: Canvas) {
        val pad = 14 * d
        val full = Color.HSVToColor(floatArrayOf(wheel.hue, wheel.sat, 1f))
        p.shader = LinearGradient(pad, 0f, width - pad, 0f, Color.BLACK, full, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(pad, 10 * d, width - pad, height - 10 * d), 8 * d, 8 * d, p)
        p.shader = null
        val x = pad + (width - 2 * pad) * wheel.value
        knob.color = Color.WHITE; c.drawCircle(x, height / 2f, 12 * d, knob)
        knob.color = Color.BLACK; knob.strokeWidth = 1.2f * d; c.drawCircle(x, height / 2f, 14 * d, knob); knob.strokeWidth = 3f * d
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val pad = 14 * d
        wheel.value = ((e.x - pad) / (width - 2 * pad)).coerceIn(0f, 1f)
        parent?.requestDisallowInterceptTouchEvent(true)
        invalidate(); onChange?.invoke()
        return true
    }
}

object ColorWheelDialog {
    /** Eigene Farbe im Farbkreis wählen (Farbton/Sättigung im Kreis, Helligkeit im Balken, Hex-Eingabe). */
    fun show(ctx: Context, initial: Int, title: String = tr("Eigene Farbe"), onPick: (Int) -> Unit) {
        val d = ctx.resources.displayMetrics.density
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        val wheel = ColorWheelView(ctx)
        val bar = ValueBar(ctx, wheel)
        val preview = View(ctx)
        val hex = EditText(ctx).apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; minEms = 6; gravity = Gravity.CENTER }
        val before = View(ctx)
        var internal = false
        fun upd(fromHex: Boolean = false) {
            preview.background = GradientDrawable().apply { cornerRadius = 8 * d; setColor(wheel.color) }
            bar.invalidate()
            if (!fromHex) { internal = true; hex.setText(String.format("#%06X", wheel.color and 0xFFFFFF)); internal = false }
        }
        wheel.set(initial)
        wheel.onChange = { upd() }; bar.onChange = { upd() }
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (internal) return
                val t = s?.toString()?.trim() ?: return
                if (Regex("#?[0-9A-Fa-f]{6}").matches(t)) try { wheel.set(Color.parseColor(if (t.startsWith("#")) t else "#$t")); upd(true) } catch (_: Exception) {}
            }
        })
        col.addView(wheel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(TextView(ctx).apply { text = tr("Helligkeit"); setPadding(0, (8 * d).toInt(), 0, 0) })
        col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt()) }
        before.background = GradientDrawable().apply { cornerRadius = 8 * d; setColor(initial) }
        row.addView(TextView(ctx).apply { text = tr("Vorher ") })
        row.addView(before, LinearLayout.LayoutParams((40 * d).toInt(), (32 * d).toInt()))
        row.addView(TextView(ctx).apply { text = tr("   Neu ") })
        row.addView(preview, LinearLayout.LayoutParams((40 * d).toInt(), (32 * d).toInt()))
        row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(hex)
        col.addView(row)
        upd()
        MaterialAlertDialogBuilder(ctx).setTitle(title).setView(col)
            .setPositiveButton(tr("Übernehmen")) { _, _ -> onPick(wheel.color or 0xFF000000.toInt()) }
            .setNegativeButton(tr("Abbrechen"), null).show()
    }
}
