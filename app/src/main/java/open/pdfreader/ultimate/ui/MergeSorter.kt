package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import open.pdfreader.ultimate.R
import java.io.File

/**
 * V45 (Punkt 3, nach Video 3 / Xodo „Seiten zusammenführen“): Vor dem Zusammenführen die Dateien in die spätere
 * Reihenfolge bringen – am Griff (═) halten und ziehen oder eine Zeile lange drücken und ziehen. „ZUSAMMENFÜHREN (n)“
 * übernimmt die angezeigte Reihenfolge.
 */
class MergeSorter(private val a: Activity, items: List<Item>, private val onMerge: (List<Item>) -> Unit) {
    data class Item(val name: String, val path: String, val file: File?, val uri: Uri?, val tag: Any? = null)

    val list = items.toMutableList()
    var dialog: AppCompatDialog? = null
        private set
    lateinit var recycler: RecyclerView
        private set
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()

    /** Für Tests: Eintrag [from] an Stelle [to] verschieben (wie Ziehen). */
    fun move(from: Int, to: Int) {
        if (from !in list.indices || to !in list.indices || from == to) return
        list.add(to, list.removeAt(from)); recycler.adapter?.notifyItemMoved(from, to)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show(): MergeSorter {
        val dlg = AppCompatDialog(a, R.style.Theme_PdfReader)
        dialog = dlg
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Xo.BG); fitsSystemWindows = true }
        val top = Xo.TopBar(a)
        top.title.text = tr("Dateien zusammenführen")
        top.nav.contentDescription = tr("Zurück")
        top.nav.setOnClickListener { dlg.dismiss() }
        col.addView(top)
        lateinit var helper: ItemTouchHelper
        recycler = RecyclerView(a).apply { layoutManager = LinearLayoutManager(a); clipToPadding = false; setPadding(0, dp(4f), 0, dp(8f)) }
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = list.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16f), dp(8f), dp(8f), dp(8f)); background = Xo.ripple(a)
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                row.addView(ImageView(a).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dp(44f), dp(56f)).apply { marginEnd = dp(14f) })
                val texts = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(Xo.text(a, "", 17f, Xo.TEXT).apply { id = android.R.id.text1 })
                texts.addView(Xo.text(a, "", 13f, Xo.TEXT2).apply { id = android.R.id.text2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(ImageView(a).apply { id = android.R.id.button1; setImageDrawable(LineIcon(a, Ic.DRAG, Xo.TEXT, 26f)); contentDescription = tr("Verschieben")
                    setPadding(dp(12f), dp(12f), dp(12f), dp(12f)) }, LinearLayout.LayoutParams(dp(52f), dp(52f)))
                return object : RecyclerView.ViewHolder(row) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val it = list[pos]
                h.itemView.findViewById<TextView>(android.R.id.text1).text = it.name
                h.itemView.findViewById<TextView>(android.R.id.text2).text = it.path
                h.itemView.contentDescription = "${pos + 1}. ${it.name}"
                val iv = h.itemView.findViewById<ImageView>(android.R.id.icon)
                iv.tag = it
                Thumbs.bind(a, iv, it.file, it.uri, false, dp(88f))
                h.itemView.findViewById<View>(android.R.id.button1).setOnTouchListener { _, ev ->
                    if (ev.actionMasked == MotionEvent.ACTION_DOWN) helper.startDrag(h); false
                }
            }
        }
        recycler.adapter = adapter
        helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = true
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition; val to = target.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                list.add(to, list.removeAt(from)); adapter.notifyItemMoved(from, to); return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == ItemTouchHelper.ACTION_STATE_DRAG) vh?.itemView?.setBackgroundColor(0xFF2A2930.toInt())
            }
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh); vh.itemView.background = Xo.ripple(a)
                adapter.notifyItemRangeChanged(0, list.size)
            }
        })
        helper.attachToRecyclerView(recycler)
        col.addView(recycler, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        col.addView(Xo.text(a, tr("Ziehen & ablegen, um Dateien zu sortieren"), 15f, Xo.TEXT).apply {
            gravity = Gravity.CENTER; setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            background = GradientDrawable().apply { setColor(0xFF2A2930.toInt()); cornerRadius = dp(4f).toFloat() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(16f), dp(4f), dp(16f), dp(10f)) })
        col.addView(TextView(a).apply {
            text = tr("ZUSAMMENFÜHREN ({1})", list.size); textSize = 16f; setTextColor(Color.BLACK); gravity = Gravity.CENTER
            paint.isFakeBoldText = true; isClickable = true; isFocusable = true
            background = GradientDrawable().apply { setColor(Xo.ACCENT); cornerRadius = dp(24f).toFloat() }
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            setOnClickListener { dlg.dismiss(); onMerge(list.toList()) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(16f), 0, dp(16f), dp(18f)) })
        dlg.setContentView(FrameLayout(a).apply { addView(col) })
        dlg.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        dlg.show()
        last = this
        return this
    }

    companion object { var last: MergeSorter? = null }
}
