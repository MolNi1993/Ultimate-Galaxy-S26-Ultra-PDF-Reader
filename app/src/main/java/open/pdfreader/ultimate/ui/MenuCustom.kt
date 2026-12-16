package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * V49 (Punkt 20): Menüs „⋮“ der Seitenübersicht frei zusammenstellen (Einstellungen › Individuelle Anpassung):
 * Befehle ein- und ausblenden und per Halten und Ziehen sortieren.
 */
object MenuCustom {
    data class Item(val id: String, val label: String)

    /** „⋮“ der Seitenübersicht (Seiten, nicht im Bearbeitungsmodus). */
    const val PAGES = "menu_pages"
    /** „⋮“ beim Bearbeiten der Seiten (Auswahl). */
    const val EDIT = "menu_pages_edit"

    fun all(which: String): List<Item> = if (which == PAGES) listOf(
        Item("labels", tr("Seitenbeschriftungen ändern …")),
        Item("extract", tr("Seiten extrahieren …")),
        Item("split", tr("PDF aufteilen …")),
        Item("chapter_delete", tr("Seiten aus Kapitel löschen …")),
    ) else listOf(
        Item("dup", tr("Duplizieren")),
        Item("rot_ccw", tr("Gegen den Uhrzeigersinn drehen")),
        Item("rot_180", tr("Um 180° drehen")),
        Item("front", tr("Nach vorn verschieben")),
        Item("back", tr("Nach hinten verschieben")),
        Item("crop", tr("Zuschneiden …")),
        // V49 (Punkt 19)
        Item("extract", tr("Extrahieren")),
        Item("extract_delete", tr("Extrahieren & löschen")),
        Item("labels", tr("Seitenbeschriftungen ändern …")),
        Item("select_all", tr("Alle auswählen")),
        Item("select_none", tr("Auswahl aufheben")),
    )

    fun title(which: String) = if (which == PAGES) tr("Menü „⋮“ der Seitenübersicht") else tr("Menü „⋮“ beim Bearbeiten der Seiten")

    private fun sp(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    /** Reihenfolge aller Befehle (neue Befehle späterer Versionen am Ende). */
    fun order(ctx: Context, which: String): List<Item> {
        val all = all(which)
        val stored = sp(ctx).getString("${which}_order", null)?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        return stored.mapNotNull { id -> all.firstOrNull { it.id == id } } + all.filter { a -> a.id !in stored }
    }

    fun hidden(ctx: Context, which: String): Set<String> = sp(ctx).getString("${which}_hidden", "")!!.split(',').filter { it.isNotBlank() }.toSet()

    /** Sichtbare Befehle in ihrer Reihenfolge. */
    fun load(ctx: Context, which: String): List<Item> = hidden(ctx, which).let { h -> order(ctx, which).filter { it.id !in h } }

    fun save(ctx: Context, which: String, order: List<String>, hidden: Set<String>) {
        sp(ctx).edit().putString("${which}_order", order.joinToString(",")).putString("${which}_hidden", hidden.joinToString(",")).apply()
    }

    fun reset(ctx: Context, which: String) = sp(ctx).edit().remove("${which}_order").remove("${which}_hidden").apply()

    fun summary(ctx: Context, which: String): String {
        val all = all(which).size; val vis = load(ctx, which).size
        return if (vis == all) tr("Alle {1} Befehle", all) else tr("{1} von {2} Befehlen", vis, all)
    }

    /** Bearbeiten: Häkchen = im Menü, am Griff ziehen = sortieren. */
    @SuppressLint("ClickableViewAccessibility")
    fun editor(a: Activity, which: String, done: () -> Unit = {}) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val items = order(a, which).toMutableList()
        val hidden = hidden(a, which).toMutableSet()
        lateinit var helper: ItemTouchHelper
        val rv = RecyclerView(a).apply { layoutManager = LinearLayoutManager(a); overScrollMode = RecyclerView.OVER_SCROLL_NEVER }
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = items.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16f), 0, dp(8f), 0); minimumHeight = dp(48f)
                    addView(CheckBox(a).apply { id = android.R.id.checkbox; setTextColor(Xo.TEXT); textSize = 16f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(ImageView(a).apply { id = android.R.id.icon; setImageDrawable(LineIcon(a, Ic.DRAG, Xo.TEXT2, 22f)); contentDescription = tr("Ziehen zum Sortieren"); scaleType = ImageView.ScaleType.CENTER },
                        LinearLayout.LayoutParams(dp(44f), dp(44f)))
                }
                return object : RecyclerView.ViewHolder(row) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val it = items[pos]
                h.itemView.findViewById<CheckBox>(android.R.id.checkbox).apply {
                    setOnCheckedChangeListener(null); text = it.label; isChecked = it.id !in hidden
                    setOnCheckedChangeListener { _, on -> if (on) hidden.remove(it.id) else hidden.add(it.id) }
                }
                h.itemView.findViewById<ImageView>(android.R.id.icon).setOnTouchListener { _, ev -> if (ev.actionMasked == MotionEvent.ACTION_DOWN) helper.startDrag(h); false }
            }
        }
        helper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(r: RecyclerView, s: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder): Boolean {
                val f = s.bindingAdapterPosition; val to = t.bindingAdapterPosition
                if (f < 0 || to < 0) return false
                items.add(to, items.removeAt(f)); adapter.notifyItemMoved(f, to); return true
            }
            override fun onSwiped(v: RecyclerView.ViewHolder, dir: Int) {}
            override fun isLongPressDragEnabled() = true
        })
        rv.adapter = adapter
        helper.attachToRecyclerView(rv)
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8f), 0, 0); addView(rv) }
        MaterialAlertDialogBuilder(a).setTitle(title(which)).setView(box)
            .setNeutralButton(tr("Zurücksetzen")) { _, _ -> reset(a, which); done() }
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton("OK") { _, _ -> save(a, which, items.map { it.id }, hidden); done() }
            .show()
    }
}
