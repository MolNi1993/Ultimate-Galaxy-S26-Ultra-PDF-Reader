package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.StampLook
import open.pdfreader.ultimate.io.Fonts
import open.pdfreader.ultimate.io.Library
import open.pdfreader.ultimate.io.SignatureSpec
import open.pdfreader.ultimate.io.StampSpec
import org.json.JSONObject
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * V17: „Ausfüllen und Unterschreiben“ wie Xodo – Unterschriftenblatt (Karten, „Zusätzliche Signatur“, Verwalten/Erstellen),
 * „Meine Unterschriften“, „Signatur erstellen“ (weiße Fläche mit LÖSCHEN, Farbpunkte, Tippen/Bild, „Signatur speichern“),
 * Stempelseite mit Reitern STANDARD/BENUTZERDEFINIERT und „Neuer benutzerdefinierter Stempel“.
 */
class FillSignUi(private val a: ReaderActivity) {
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()

    private fun pill(text: String, filled: Boolean, click: () -> Unit) = TextView(a).apply {
        this.text = text; textSize = 17f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.04f
        setTextColor(if (filled) Color.BLACK else Xo.ACCENT)
        background = GradientDrawable().apply { cornerRadius = 100f * d; if (filled) setColor(Xo.ACCENT) else { setColor(Color.TRANSPARENT); setStroke(dp(1.5f), Xo.ACCENT) } }
        setPadding(dp(22f), dp(10f), dp(22f), dp(10f)); contentDescription = text
        setOnClickListener { click() }
    }

    private fun fullScreen(title: String, actionText: String?, onAction: ((AppCompatDialog) -> Unit)?, body: View, bottom: View? = null): AppCompatDialog {
        val dialog = AppCompatDialog(a, R.style.Theme_PdfReader)
        val top = Xo.TopBar(a).apply {
            nav.setImageDrawable(LineIcon(a, Ic.CLOSE, Xo.TEXT)); nav.contentDescription = tr("Schließen")
            nav.setOnClickListener { dialog.dismiss() }
            this.title.text = title
        }
        if (actionText != null && onAction != null) top.textAction(actionText) { onAction(dialog) }
        dialog.setContentView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Xo.BG)
            addView(top)
            addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            if (bottom != null) addView(bottom)
        })
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dialog.show()
        return dialog
    }

    // ================================================================== Unterschriften

    /** Weiße Karte mit Unterschrift (Xodo). */
    @SuppressLint("ViewConstructor")
    class SignatureCard(ctx: Context, val spec: SignatureSpec) : View(ctx) {
        private val draw = ShapeDraw(ctx)
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        var editing = false
        private val x = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 40, 40); style = Paint.Style.STROKE; strokeWidth = 2.5f * ctx.resources.displayMetrics.density; strokeCap = Paint.Cap.ROUND }
        override fun onDraw(c: Canvas) {
            val dd = resources.displayMetrics.density
            c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 8 * dd, 8 * dd, bg)
            val asp = spec.aspect.coerceIn(0.3f, 12f)
            val h = height * 0.78f; val w = min(width * 0.86f, h * asp); val hh = w / asp
            draw.drawSignature(c, RectF((width - w) / 2, (height - hh) / 2, (width + w) / 2, (height + hh) / 2), spec.json(), spec.color, spec.width * 2.5f)
            if (editing) { val r = 9 * dd; val cx = width - 16 * dd; val cy = 16 * dd; c.drawLine(cx - r, cy - r, cx + r, cy + r, x); c.drawLine(cx + r, cy - r, cx - r, cy + r, x) }
        }
    }

    /** Xodo: unteres Blatt mit gespeicherten Unterschriften, „Zusätzliche Signatur“, „Verwalten“ und „Erstellen“. */
    fun signatureSheet(onPick: (SignatureSpec) -> Unit) {
        val sh = BottomSheetDialog(a)
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(SHEET_BG); setPadding(dp(16f), dp(8f), dp(16f), dp(20f)) }
        root.addView(FrameLayout(a).apply {
            addView(Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 22f), tr("Schließen"), 44f) { sh.dismiss() }, FrameLayout.LayoutParams(dp(44f), dp(44f), Gravity.START))
        })
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        for (spec in Library.signatures(a)) list.addView(SignatureCard(a, spec).apply {
            contentDescription = tr("Gespeicherte Unterschrift")
            setOnClickListener { sh.dismiss(); onPick(spec) }
        }, LinearLayout.LayoutParams(dp(240f), dp(58f)).apply { bottomMargin = dp(14f) })
        // gestrichelter Platz „Zusätzliche Signatur“
        list.addView(object : TextView(a) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Xo.TEXT2; strokeWidth = 1.2f * d; pathEffect = DashPathEffect(floatArrayOf(5 * d, 4 * d), 0f) }
            override fun onDraw(c: Canvas) { c.drawRoundRect(RectF(p.strokeWidth, p.strokeWidth, width - p.strokeWidth, height - p.strokeWidth), 6 * d, 6 * d, p); super.onDraw(c) }
        }.apply {
            text = tr("Zusätzliche Signatur"); gravity = Gravity.CENTER; setTextColor(Xo.TEXT2); textSize = 15f; contentDescription = tr("Zusätzliche Signatur")
            setOnClickListener { sh.dismiss(); createSignature { spec -> onPick(spec) } }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56f)).apply { bottomMargin = dp(18f) })
        root.addView(list)
        root.addView(LinearLayout(a).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(pill(tr("Verwalten"), false) { sh.dismiss(); manageSignatures() })
            addView(View(a), LinearLayout.LayoutParams(dp(10f), 1))
            addView(pill(tr("Erstellen"), true) { sh.dismiss(); createSignature { spec -> onPick(spec) } })
        })
        sh.setContentView(root)
        sh.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        sh.behavior.state = BottomSheetBehavior.STATE_EXPANDED; sh.behavior.skipCollapsed = true
        sh.show()
    }

    /** Xodo „Meine Unterschriften“ mit „BEARBEITEN“ (Löschen) und „Signatur erstellen“. */
    fun manageSignatures() {
        val list = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(16f), 0, dp(16f)) }
        var editing = false
        fun fill() {
            list.removeAllViews()
            val sigs = Library.signatures(a)
            if (sigs.isEmpty()) list.addView(Xo.text(a, tr("Noch keine Unterschriften gespeichert."), 15f, Xo.TEXT2, medium = false).apply { gravity = Gravity.CENTER })
            for (spec in sigs) list.addView(SignatureCard(a, spec).apply {
                this.editing = editing; contentDescription = if (editing) tr("Unterschrift löschen") else tr("Gespeicherte Unterschrift")
                setOnClickListener {
                    if (editing) MaterialAlertDialogBuilder(a).setTitle(tr("Unterschrift löschen?")).setNegativeButton(tr("Abbrechen"), null)
                        .setPositiveButton(tr("Löschen")) { _, _ -> Library.deleteSignature(a, spec.id); a.v4.forgetSignature(spec.id); fill() }.show()
                }
            }, LinearLayout.LayoutParams(dp(240f), dp(66f)).apply { bottomMargin = dp(16f) })
        }
        fill()
        var editBtn: TextView? = null
        val bottom = FrameLayout(a).apply {
            setPadding(0, dp(12f), 0, dp(24f))
            addView(pill(tr("Signatur erstellen"), false) { createSignature { fill() } }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        fullScreen(tr("Meine Unterschriften"), tr("Bearbeiten"), { _ ->
            editing = !editing; editBtn?.text = if (editing) tr("Fertig") else tr("Bearbeiten"); fill()
        }, ScrollView(a).apply { addView(list) }, bottom)
        editBtn = null
    }

    /** Xodo „Signatur erstellen“: zeichnen (Finger/S-Pen), tippen oder Bild; „Signatur speichern“ legt sie in der Liste ab. */
    fun createSignature(done: (SignatureSpec) -> Unit) {
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(20f), dp(56f), dp(20f), dp(16f)) }
        val pad = Pad(a)
        var mode = 0  // 0 zeichnen, 1 tippen, 2 Bild
        var font = "Serif kursiv"
        var imageName: String? = null
        val typed = EditText(a).apply {
            setText(a.prefs.author); hint = tr("Name eingeben"); setTextColor(Color.BLACK); setHintTextColor(Color.GRAY); textSize = 26f
            typeface = Fonts.typeface(a, font); gravity = Gravity.CENTER; background = null; visibility = View.GONE
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        val image = ImageView(a).apply { scaleType = ImageView.ScaleType.FIT_CENTER; visibility = View.GONE; contentDescription = tr("Vorschau der importierten Unterschrift") }
        val box = FrameLayout(a).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 4 * d }
            addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(typed, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply { setMargins(dp(12f), dp(40f), dp(12f), dp(12f)) })
            addView(TextView(a).apply {
                text = tr("LÖSCHEN"); setTextColor(Color.rgb(60, 60, 60)); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                contentDescription = tr("Löschen")
                setOnClickListener { pad.strokes.clear(); pad.invalidate(); typed.text?.clear(); imageName = null; image.setImageDrawable(null) }
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP))
        }
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230f)))
        // Farbpunkte (Schwarz, Blau, Grün) und rechts „Tippen“ / „Bild“
        val colors = listOf(Color.BLACK, Color.rgb(48, 79, 254), Color.rgb(46, 125, 50))
        val dots = LinearLayout(a).apply { gravity = Gravity.CENTER_VERTICAL }
        fun paintDots() { for (i in 0 until dots.childCount) (dots.getChildAt(i) as View).background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(colors[i]); if (colors[i] == pad.color) setStroke(dp(2.5f), Xo.ACCENT) else setStroke(dp(1f), 0x55FFFFFF) } }
        val names = listOf(tr("Schwarz"), tr("Blau"), tr("Grün"))
        colors.forEachIndexed { i, c -> dots.addView(View(a).apply {
            contentDescription = tr("Farbe {1}", names[i])
            setOnClickListener { pad.color = c; typed.setTextColor(c); pad.invalidate(); paintDots() }
        }, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { marginEnd = dp(14f) }) }
        pad.color = Color.BLACK; paintDots()
        val tools = LinearLayout(a).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        fun setMode(m: Int) {
            mode = m
            pad.visibility = if (m == 0) View.VISIBLE else View.GONE
            typed.visibility = if (m == 1) View.VISIBLE else View.GONE
            image.visibility = if (m == 2) View.VISIBLE else View.GONE
            pad.showLine = m == 0
        }
        tools.addView(Xo.iconButton(a, LineIcon(a, Ic.TEXT_A, Xo.TEXT, 24f), tr("Unterschrift tippen"), 44f) {
            if (mode == 1) setMode(0) else {
                setMode(1)
                val fonts = listOf("Serif kursiv", "Sans kursiv", "Serif") + Fonts.names(a).filter { it !in Fonts.BUILTIN }
                MaterialAlertDialogBuilder(a).setTitle(tr("Schrift")).setItems(fonts.map { it.removeSuffix(".ttf").removeSuffix(".otf") }.toTypedArray()) { _, i ->
                    font = fonts[i]; typed.typeface = Fonts.typeface(a, font)
                }.show()
                typed.requestFocus()
            }
        })
        tools.addView(Xo.iconButton(a, LineIcon(a, Ic.IMAGE, Xo.TEXT, 24f), tr("Bild als Unterschrift"), 44f) {
            a.imagePicked = { uri ->
                a.lifecycleScope.launch {
                    val name = withContext(Dispatchers.IO) { runCatching { Library.importImage(a, uri) }.getOrNull() }
                    if (name == null) Toast.makeText(a, tr("Bild konnte nicht gelesen werden."), Toast.LENGTH_SHORT).show()
                    else { imageName = name; image.setImageBitmap(Library.image(a, name)); setMode(2) }
                }
            }
            a.pickImage.launch(arrayOf("image/*"))
        })
        col.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(14f), 0, 0)
            addView(dots, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); addView(tools)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val keep = MaterialSwitch(a).apply { isChecked = true; contentDescription = tr("Signatur speichern") }
        val bottom = LinearLayout(a).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(8f), 0, dp(28f))
            addView(Xo.text(a, tr("Signatur speichern"), 17f, Xo.TEXT)); addView(View(a), LinearLayout.LayoutParams(dp(14f), 1)); addView(keep)
        }
        fullScreen(tr("Signatur erstellen"), tr("Fertig"), { dialog ->
            val spec = when (mode) {
                0 -> pad.spec(1.6f)
                1 -> typed.text.toString().trim().takeIf { it.isNotEmpty() }?.let { text ->
                    val paint = android.text.TextPaint().apply { textSize = 100f; typeface = Fonts.typeface(a, font) }
                    SignatureSpec(UUID.randomUUID().toString(), emptyList(), paint.measureText(text) * 1.05f, 120f, text, font, pad.color)
                }
                else -> imageName?.let { name -> Library.image(a, name)?.let { b -> SignatureSpec(UUID.randomUUID().toString(), emptyList(), b.width.toFloat(), b.height.toFloat(), image = name) } }
            }
            if (spec == null) Toast.makeText(a, tr("Bitte zuerst unterschreiben, tippen oder ein Bild wählen."), Toast.LENGTH_SHORT).show()
            else { if (keep.isChecked) Library.addSignature(a, spec); dialog.dismiss(); done(spec) }
        }, ScrollView(a).apply { addView(col) }, bottom)
    }

    /** Weiße Zeichenfläche mit „X“ und Grundlinie (Xodo). */
    @SuppressLint("ViewConstructor")
    class Pad(ctx: Context) : View(ctx) {
        val strokes = ArrayList<ArrayList<Float>>()
        var color = Color.BLACK
        var showLine = true
        private val dd = ctx.resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(150, 150, 150); strokeWidth = 1.2f * dd }
        private val xp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(110, 110, 110); textSize = 17f * dd; typeface = Typeface.DEFAULT_BOLD }
        private val path = android.graphics.Path()
        override fun onDraw(c: Canvas) {
            if (showLine) {
                val y = height * 0.74f
                c.drawLine(width * 0.07f, y, width * 0.93f, y, line)
                c.drawText("X", width * 0.07f, y - 8 * dd, xp)
            }
            p.color = color; p.strokeWidth = 3f * dd
            for (st in strokes) {
                if (st.size < 2) continue
                path.reset(); path.moveTo(st[0], st[1]); if (st.size == 2) path.lineTo(st[0] + 0.5f, st[1])
                var k = 2; while (k + 1 < st.size) { path.lineTo(st[k], st[k + 1]); k += 2 }
                c.drawPath(path, p)
            }
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            parent?.requestDisallowInterceptTouchEvent(true)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> strokes.add(arrayListOf(e.x, e.y))
                MotionEvent.ACTION_MOVE -> strokes.lastOrNull()?.let { s -> for (h in 0 until e.historySize) { s.add(e.getHistoricalX(h)); s.add(e.getHistoricalY(h)) }; s.add(e.x); s.add(e.y) }
            }
            invalidate(); return true
        }
        fun spec(width: Float): SignatureSpec? {
            if (strokes.isEmpty()) return null
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (s in strokes) for (k in 0 until s.size - 1 step 2) { x0 = min(x0, s[k]); x1 = max(x1, s[k]); y0 = min(y0, s[k + 1]); y1 = max(y1, s[k + 1]) }
            val padPx = 6f; x0 -= padPx; y0 -= padPx; x1 += padPx; y1 += padPx
            val w = max(1f, x1 - x0); val h = max(1f, y1 - y0)
            val norm = strokes.map { s -> FloatArray(s.size) { i -> if (i % 2 == 0) (s[i] - x0) / w else (s[i] - y0) / h } }
            return SignatureSpec(UUID.randomUUID().toString(), norm, w, h, color = color, width = width)
        }
    }

    // ================================================================== Stempel

    /** Xodo „Stempel“: Reiter STANDARD / BENUTZERDEFINIERT, „+“ für neue Stempel, BEARBEITEN zum Löschen eigener Stempel. */
    fun stampPage(onPick: (StampSpec) -> Unit) {
        var tab = if (Library.customStamps(a).isNotEmpty() && lastTab == 1) 1 else 0
        var editing = false
        val tabs = LinearLayout(a).apply { setBackgroundColor(Xo.BG) }
        val grid = GridLayout(a).apply { columnCount = 2; setPadding(dp(8f), dp(12f), dp(8f), dp(96f)) }
        lateinit var dialog: AppCompatDialog
        fun fill() {
            grid.removeAllViews()
            val list = if (tab == 0) Library.BUILTIN_STAMPS else Library.customStamps(a)
            val cw = (a.resources.displayMetrics.widthPixels - dp(16f)) / 2
            if (list.isEmpty()) grid.addView(Xo.text(a, tr("Noch keine eigenen Stempel – „+“ tippen."), 15f, Xo.TEXT2, medium = false).apply { setPadding(dp(16f), dp(24f), dp(16f), 0) },
                GridLayout.LayoutParams().apply { columnSpec = GridLayout.spec(0, 2); width = cw * 2 })
            for (st in list) grid.addView(FrameLayout(a).apply {
                contentDescription = st.title.ifBlank { st.glyphLabel() }
                background = Xo.ripple(a, radiusDp = 8f)
                addView(StampView(a, st, a.prefs.author), FrameLayout.LayoutParams(st.previewWidth(dp(150f)), dp(if (st.glyph.isNotEmpty()) 44f else 50f), Gravity.CENTER))
                if (editing && !st.builtin) addView(ImageView(a).apply { setImageDrawable(LineIcon(a, Ic.CLOSE, Color.rgb(230, 80, 80), 20f)) }, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.END or Gravity.TOP))
                setOnClickListener {
                    if (editing && !st.builtin) MaterialAlertDialogBuilder(a).setTitle(tr("Stempel löschen?")).setNegativeButton(tr("Abbrechen"), null)
                        .setPositiveButton(tr("Löschen")) { _, _ -> Library.deleteStamp(a, st.id); fill() }.show()
                    else { lastTab = tab; dialog.dismiss(); onPick(st) }
                }
                setOnLongClickListener { if (!st.builtin) { customStampEditor(st) { fill() }; true } else false }
            }, GridLayout.LayoutParams().apply { width = cw; height = dp(74f) })
        }
        val names = listOf(tr("STANDARD"), tr("BENUTZERDEFINIERT"))
        fun paintTabs() { for (i in 0 until tabs.childCount) (tabs.getChildAt(i) as TextView).apply {
            setTextColor(if (i == tab) Xo.ACCENT else Xo.TEXT)
            background = android.graphics.drawable.LayerDrawable(arrayOf(GradientDrawable().apply { setColor(Xo.BG) },
                GradientDrawable().apply { setColor(if (i == tab) Xo.ACCENT else Color.TRANSPARENT) })).apply { setLayerInset(1, 0, dp(45f), 0, 0) }
        } }
        names.forEachIndexed { i, n -> tabs.addView(Xo.text(a, n, 16f).apply {
            gravity = Gravity.CENTER; contentDescription = n
            setOnClickListener { tab = i; editing = false; paintTabs(); fill() }
        }, LinearLayout.LayoutParams(0, dp(48f), 1f)) }
        paintTabs(); fill()
        val body = FrameLayout(a).apply {
            addView(LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                addView(tabs)
                addView(ScrollView(a).apply { addView(grid) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            })
            addView(TextView(a).apply {
                text = "+"; textSize = 30f; gravity = Gravity.CENTER; setTextColor(Color.BLACK); contentDescription = tr("Neuer Stempel")
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Xo.ACCENT) }; elevation = 6 * d
                setOnClickListener { customStampEditor(null) { tab = 1; paintTabs(); fill() } }
            }, FrameLayout.LayoutParams(dp(60f), dp(60f), Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(20f), dp(28f)) })
        }
        dialog = fullScreen(tr("Stempel"), tr("Bearbeiten"), { _ -> if (tab == 1) { editing = !editing; fill() } else Toast.makeText(a, tr("Eigene Stempel unter „Benutzerdefiniert“ bearbeiten."), Toast.LENGTH_SHORT).show() }, body)
    }

    /** Xodo „Neuer benutzerdefinierter Stempel“: Text, Datum, Zeit, Form, Farbe. */
    fun customStampEditor(st0: StampSpec?, done: () -> Unit) {
        var st = st0 ?: StampSpec(UUID.randomUUID().toString(), "", "", StampLook.CUSTOM_COLORS[0].second, form = 0, bg = StampLook.CUSTOM_COLORS[0].first)
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20f), dp(16f), dp(20f), dp(24f)) }
        val preview = StampView(a, st, a.prefs.author)
        val pv = FrameLayout(a).apply { addView(preview, FrameLayout.LayoutParams(dp(240f), dp(52f), Gravity.CENTER)) }
        col.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(84f)))
        fun upd() { preview.spec = st.copy(title = st.title.ifBlank { tr("Stempeltext eingeben") }); preview.invalidate() }
        val textField = EditText(a).apply {
            setText(st.title); hint = tr("Stempeltext eingeben"); setTextColor(Xo.TEXT); setHintTextColor(Xo.TEXT); textSize = 18f
            backgroundTintList = android.content.res.ColorStateList.valueOf(Xo.ACCENT)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a1: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a1: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { st = st.copy(title = e.toString()); upd() }
            })
        }
        col.addView(textField)
        fun switchRow(label: String, on: Boolean, set: (Boolean) -> Unit) = LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56f)
            addView(Xo.text(a, label, 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(MaterialSwitch(a).apply { isChecked = on; contentDescription = label; setOnCheckedChangeListener { _, v -> set(v); upd() } })
        }
        col.addView(switchRow(tr("Datum"), st.date) { st = st.copy(date = it) })
        col.addView(switchRow(tr("Zeit"), st.time) { st = st.copy(time = it) })
        val forms = LinearLayout(a).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val formNames = listOf(tr("Rechteck"), tr("Pfeil links"), tr("Pfeil rechts"))
        fun paintForms() { for (i in 0 until forms.childCount) forms.getChildAt(i).background = if (i == st.form) Xo.ripple(a, Xo.SEL, 6f) else Xo.ripple(a, radiusDp = 6f) }
        for (i in 0..2) forms.addView(ImageView(a).apply {
            contentDescription = formNames[i]; setImageDrawable(FormIcon(i)); scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { st = st.copy(form = i); paintForms(); upd() }
        }, LinearLayout.LayoutParams(dp(44f), dp(40f)).apply { marginStart = dp(8f) })
        paintForms()
        col.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(60f)
            addView(Xo.text(a, "Form", 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); addView(forms)
        })
        val colors = GridLayout(a).apply { columnCount = 3 }
        val colorNames = listOf(tr("Grün"), tr("Rot hell"), tr("Blau"), tr("Gelb"), tr("Violett"), tr("Rot"))
        fun paintColors() { for (i in 0 until colors.childCount) (colors.getChildAt(i) as TextView).apply {
            val (bg, fg) = StampLook.CUSTOM_COLORS[i]
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg); if (bg == st.bg) setStroke(dp(2.5f), Xo.ACCENT) }
            setTextColor(fg)
        } }
        StampLook.CUSTOM_COLORS.forEachIndexed { i, (bg, fg) -> colors.addView(TextView(a).apply {
            this.text = "A"; textSize = 20f; gravity = Gravity.CENTER; typeface = Typeface.SERIF; contentDescription = tr("Farbe {1}", colorNames[i])
            setOnClickListener { st = st.copy(bg = bg, color = fg); paintColors(); upd() }
        }, GridLayout.LayoutParams().apply { width = dp(40f); height = dp(40f); setMargins(dp(4f), dp(4f), dp(4f), dp(4f)) }) }
        paintColors()
        col.addView(LinearLayout(a).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(100f)
            addView(Xo.text(a, tr("Farbe"), 17f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); addView(colors)
        })
        upd()
        fullScreen(if (st0 == null) tr("Neuer benutzerdefinierter Stempel") else tr("Stempel bearbeiten"), tr("Speichern"), { dialog ->
            if (st.title.isBlank()) Toast.makeText(a, tr("Bitte einen Stempeltext eingeben."), Toast.LENGTH_SHORT).show()
            else { Library.putStamp(a, st.copy(title = st.title.trim())); dialog.dismiss(); done() }
        }, ScrollView(a).apply { addView(col) })
    }

    /** Form-Symbol (Kasten, Spitze links, Spitze rechts). */
    private inner class FormIcon(private val form: Int) : android.graphics.drawable.Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Xo.TEXT; strokeWidth = 1.6f * d; strokeJoin = Paint.Join.ROUND }
        override fun getIntrinsicWidth() = dp(26f)
        override fun getIntrinsicHeight() = dp(18f)
        override fun draw(c: Canvas) {
            val b = bounds
            val o = StampLook.outline(b.left + 2 * d, b.top + 3 * d, b.right - 2 * d, b.bottom - 3 * d, form)
            val path = android.graphics.Path(); path.moveTo(o[0], o[1]); for (k in 2 until o.size - 1 step 2) path.lineTo(o[k], o[k + 1]); path.close()
            c.drawPath(path, p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** Stempelvorschau (gleiche Zeichnung wie auf der Seite). */
    @SuppressLint("ViewConstructor")
    class StampView(ctx: Context, var spec: StampSpec, private val author: String) : View(ctx) {
        private val draw = ShapeDraw(ctx)
        override fun onDraw(c: Canvas) {
            val r = RectF(1f, 1f, width - 1f, height - 1f)
            if (spec.glyph.isNotEmpty()) {
                val s = min(r.width(), r.height())
                draw.drawFillMark(c, RectF(r.centerX() - s / 2, r.centerY() - s / 2, r.centerX() + s / 2, r.centerY() + s / 2), spec.glyph, spec.color)
            } else draw.drawStamp(c, r, spec.title, spec.subResolved(author), spec.color, spec.form, spec.bg)
        }
    }

    companion object {
        const val SHEET_BG = 0xFF1E1D22.toInt()
        private var lastTab = 0
        /** Vorschau einer Unterschrift aus Formdaten (für die untere Leiste). */
        fun sigJson(spec: SignatureSpec): JSONObject = spec.json()
    }
}
