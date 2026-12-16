package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.text.InputType
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.MimeTypeMap
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.PageOps
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.FileStore
import open.pdfreader.ultimate.io.FileStore.browserFilter
import open.pdfreader.ultimate.io.FileStore.browserGrid
import open.pdfreader.ultimate.io.FileStore.browserSort
import open.pdfreader.ultimate.io.FileStore.thumbSize
import open.pdfreader.ultimate.io.Recents
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Startseite = Dateibrowser: Zuletzt · Favoriten · Dateien (Ordnerbaum) · Verarbeitet. */
class MainActivity : AppCompatActivity() {

    private lateinit var tb: MaterialToolbar
    private lateinit var tabs: TabLayout
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var pathBar: TextView
    private lateinit var chips: ChipGroup
    private lateinit var searchBar: View
    private lateinit var searchText: EditText
    private lateinit var selBar: View
    private lateinit var selRow: LinearLayout
    private val ui by lazy { UiKit(this) }
    private val df = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY)

    /** Ein Listeneintrag: Datei im Baum (depth) oder gespeicherter Verweis (Zuletzt, Favoriten, Verarbeitet). */
    private data class Entry(val file: File?, val src: DocSource?, val depth: Int = 0, val meta: String = "") {
        val key get() = file?.path ?: src!!.uri.toString()
        val name get() = file?.name ?: src!!.name
        val isDir get() = file?.isDirectory == true
        val localFile get() = file ?: src?.path?.let { File(it) }?.takeIf { it.exists() }
    }

    private var entries: List<Entry> = emptyList()
    private val selected = LinkedHashSet<String>()
    private var dir: File? = null
    private val expanded = HashSet<String>()
    private var query = ""
    private var recentFilter = R.id.recent_filter_all
    private var favList = FileStore.DEFAULT_LIST
    private var searchJob: Job? = null

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            DocSource.persist(this, uri)
            startActivity(Intent(this, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }
    }
    /** V5: Werkzeug aus „Für Sie ausgewählt“ / Werkzeugkasten → PDF wählen → im Leser mit Aktion öffnen. */
    private var pendingAction: String? = null
    private val pickFor = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val act = pendingAction; pendingAction = null
        if (uri != null) {
            DocSource.persist(this, uri)
            startActivity(Intent(this, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .putExtra(ReaderActivity.EXTRA_ACTION, act).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        }
    }
    fun withPdf(action: String) { pendingAction = action; pickFor.launch(arrayOf("application/pdf")) }

    private val pickMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> val cb = manyPicked; manyPicked = null; if (l.isNotEmpty()) cb?.invoke(l) }
    private var manyPicked: ((List<Uri>) -> Unit)? = null

    private val create = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri -> val cb = created; created = null; if (uri != null) cb?.invoke(uri) }
    private var created: ((Uri) -> Unit)? = null
    /** V20: neue Datei am Standardspeicherort (Einstellungen › Allgemein) oder Ort abfragen. */
    private fun createDocument(name: String, besidePath: String? = null, cb: (Uri) -> Unit) {
        SaveTarget.direct(this, name, besidePath)?.let { cb(it); return }
        created = cb; create.launch(name)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // V48: erster Start der öffentlichen Ausführung – Sprachwahl und Einführung
        if (Onboarding.redirect(this)) return
        setContentView(R.layout.activity_main)
        I18n.apply(findViewById<android.view.View>(android.R.id.content))
        tb = findViewById(R.id.toolbar); tabs = findViewById(R.id.tabs); list = findViewById(R.id.list); empty = findViewById(R.id.empty)
        pathBar = findViewById(R.id.pathBar); chips = findViewById(R.id.chips); searchBar = findViewById(R.id.searchBar); searchText = findViewById(R.id.searchText)
        selBar = findViewById(R.id.selBar); selRow = findViewById(R.id.selRow)
        fullMenu = androidx.appcompat.widget.PopupMenu(this, tb).menu.also { menuInflater.inflate(R.menu.main, it); I18n.apply(it) }
        tb.inflateMenu(R.menu.main_top)
        I18n.apply(tb.menu)
        tb.menu.findItem(R.id.action_search).icon = LineIcon(this, Ic.SEARCH, Xo.TEXT, 26f)
        tb.menu.findItem(R.id.action_settings).icon = LineIcon(this, Ic.GEAR, Xo.TEXT, 26f)
        tb.navigationIcon = LineIcon(this, Ic.SLIDERS, Xo.TEXT, 26f)
        tb.navigationContentDescription = tr("Dateioptionen")
        tb.setNavigationOnClickListener { anchor ->
            if (nav == 0 && tabs.selectedTabPosition == 0) recentOptions(anchor).show()
            else if (nav == 0 && tabs.selectedTabPosition == 3) processedOptions(anchor)
            else optionsSheet()
        }
        tb.setOnMenuItemClickListener { onMenu(it.itemId); true }
        for (t in listOf(tr("Neueste"), tr("Favoriten"), tr("Alle Dateien"), tr("Verarbeitet"))) tabs.addTab(tabs.newTab().setText(t))
        setupForYou()
        setupNav()
        setupFab()
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) { selected.clear(); getSharedPreferences("files", MODE_PRIVATE).edit().putInt("tab", t.position).apply(); reload() }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) { if (t.position == 2) { dir = FileStore.root(); reload() } }
        })
        searchText.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEARCH) { query = searchText.text.toString(); reload(); true } else false }
        searchText.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { if (tabs.selectedTabPosition != 2) { query = s.toString(); reload() } }
        })
        findViewById<View>(R.id.searchClose).setOnClickListener { searchBar.visibility = View.GONE; query = ""; searchText.setText(""); reload() }
        pathBar.setOnClickListener { goUp() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    selected.isNotEmpty() -> { selected.clear(); render() }
                    searchBar.visibility == View.VISIBLE -> { searchBar.visibility = View.GONE; query = ""; reload() }
                    tabs.selectedTabPosition == 2 && browserGrid && dir != null && dir != FileStore.root() -> goUp()
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        dir = FileStore.root()
        tabs.getTabAt(getSharedPreferences("files", MODE_PRIVATE).getInt("tab", 0))?.select()
        checkCrash()
    }

    override fun onResume() { super.onResume(); updateTabBox(); reload() }

    /** V14: Kästchen mit der Zahl offener Registerkarten in der oberen Leiste (wie Xodo) – führt zurück zu den offenen PDFs. */
    private var tabItem: android.view.MenuItem? = null
    private fun updateTabBox() {
        // V18: auch nach „Zurück“ gemerkte Registerkarten zählen
        val n = maxOf(Sessions.size, open.pdfreader.ultimate.io.TabStore.count(this))
        val item = tabItem ?: tb.menu.add(0, View.generateViewId(), 0, tr("Offene Registerkarten")).apply {
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            setOnMenuItemClickListener { startActivity(Intent(this@MainActivity, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_ACTION, "tabs")
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)); true }
            tabItem = this
        }
        item.isVisible = n > 0
        if (n > 0) item.icon = TabCountIcon(this, n)
    }

    private fun goUp() {
        val d = dir ?: return
        val root = FileStore.root()
        if (d != root && d.parentFile != null && d.absolutePath.startsWith(root.absolutePath)) { dir = d.parentFile; reload() }
    }

    // ================================================================== Daten

    private fun reload() {
        searchJob?.cancel()
        val tab = tabs.selectedTabPosition
        chips.removeAllViews()
        pathBar.visibility = View.GONE
        empty.visibility = View.GONE
        when (tab) {
            0 -> {
                // V49 (Punkt 18): nicht mehr vorhandene Dateien erscheinen nicht mehr (still entfernen)
                val stored = Recents.list(this)
                val goneR = stored.filter { FileStore.exists(this, it.source, quick = true) == false }
                goneR.forEach { Recents.remove(this, it.source) }
                val recent = stored.filter { it !in goneR }
                verifyLater(0, recent.map { it.source })
                entries = recent.filter { entry ->
                    match(entry.source.name) && when (recentFilter) {
                        R.id.recent_filter_marked -> entry.marks > 0
                        R.id.recent_filter_unmarked -> entry.marks == 0
                        else -> true
                    }
                }.map { e -> Entry(null, e.source, meta = listOfNotNull(
                    // V14: wie Xodo – Ordnerpfad als Untertitel, dahinter Datum (und ggf. Anmerkungen)
                    e.source.path?.substringBeforeLast('/')?.let { p -> p.removePrefix(FileStore.root().absolutePath).let { r -> if (r != p) tr("Interner Speicher{1}", r) else p } },
                    df.format(Date(e.opened)),
                    e.marks.takeIf { it > 0 }?.let { tr("{1} Anmerkungen", it) }).joinToString(" · ")) }
                if (entries.isEmpty()) emptyText(if (recent.isEmpty()) tr("Keine zuletzt verwendeten Dokumente zum Anzeigen") else tr("Nichts gefunden."))
            }
            1 -> {
                val lists = FileStore.favoriteLists(this)
                if (favList !in lists) favList = FileStore.DEFAULT_LIST
                for (n in lists.keys) chips.addView(Chip(this).apply { text = "$n (${lists[n]?.size ?: 0})"; isCheckable = true; isChecked = n == favList
                    setOnClickListener { favList = n; reload() }; setOnLongClickListener { listMenu(n); true } })
                chips.addView(Chip(this).apply { text = tr("+ Liste"); setOnClickListener { newList() } })
                // V45 (Punkt 6): auch Ordner können Favoriten sein – sie erscheinen hier und öffnen sich unter „Alle Dateien“
                entries = (lists[favList] ?: emptyList()).filter { match(it.name) }.map { s ->
                    val dirFile = s.path?.let(::File)?.takeIf { it.isDirectory }
                    if (dirFile != null) Entry(dirFile, s, meta = meta(dirFile, false) + " · " + (dirFile.parent?.removePrefix(FileStore.root().absolutePath)?.let { tr("Interner Speicher{1}", it) } ?: ""))
                    else Entry(null, s, meta = s.path?.substringBeforeLast('/') ?: "")
                }
                if (entries.isEmpty()) emptyText(tr("Diese Liste ist leer. Dateien über ⋮ → „Zu Favoriten“ hinzufügen (lange auf eine Liste drücken = umbenennen/löschen)."))
            }
            2 -> {
                for (f in FileStore.Filter.entries) chips.addView(Chip(this).apply { text = f.label; isCheckable = true; isChecked = f == browserFilter; setOnClickListener { browserFilter = f; reload() } })
                if (!FileStore.canBrowse()) {
                    entries = emptyList()
                    emptyText(tr("Für den Dateibrowser braucht die App „Zugriff auf alle Dateien“.\n\nMenü ⋮ → „Zugriff auf alle Dateien …“ (oder unten „PDF öffnen“ für einzelne Dateien)."))
                } else {
                    val d = dir ?: FileStore.root()
                    pathBar.visibility = View.VISIBLE
                    pathBar.text = (if (d != FileStore.root()) "↑  " else "") + d.absolutePath.removePrefix(FileStore.root().absolutePath).ifEmpty { "/" }.let { tr("Interner Speicher{1}", it) }
                    if (query.isNotBlank()) {
                        pathBar.text = tr("Suche „{1}“ in {2} …", query, d.name.ifEmpty { tr("Interner Speicher") })
                        val q = query
                        val filter = browserFilter
                        entries = emptyList()   // V14: vor dem Start leeren – sonst kann ein schneller Treffer überschrieben werden
                        searchJob = lifecycleScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                val searchContext = coroutineContext
                                FileStore.search(d, q, filter) { !searchContext.isActive }
                            }
                            entries = FileStore.sortFiles(res, browserSort).map { Entry(it, null, meta = meta(it, true)) }
                            pathBar.text = tr("{1} Treffer für „{2}“", res.size, q)
                            if (entries.isEmpty()) emptyText(tr("Keine Datei gefunden."))
                            render()
                        }
                    } else entries = tree(d)
                    if (query.isBlank() && entries.isEmpty()) emptyText(tr("Dieser Ordner ist leer."))
                }
            }
            else -> {
                // V49 (Punkt 18): nicht mehr vorhandene Dateien erscheinen nicht mehr (still entfernen)
                val all = FileStore.processed(this)
                val gone = all.filter { FileStore.exists(this, it.source, quick = true) == false }.map { it.source }
                if (gone.isNotEmpty()) FileStore.removeProcessed(this, gone)
                val left = all.filter { p -> gone.none { it === p.source } }
                verifyLater(3, left.map { it.source })
                entries = left.filter { match(it.source.name) }.map { Entry(null, it.source, meta = "${it.label} · ${df.format(Date(it.time))}") }
                if (entries.isEmpty()) emptyText(tr("Hier erscheinen Dateien, die die App erstellt hat (Export, Zusammenführen, Aufteilen, Extrahieren, Kopien, neue PDFs)."))
            }
        }
        render()
    }

    /** V49 (Punkt 18): Inhalts-Adressen im Hintergrund prüfen; fehlende Dateien still aus der Liste nehmen. */
    private var verifyJob: kotlinx.coroutines.Job? = null
    private fun verifyLater(tab: Int, sources: List<DocSource>) {
        verifyJob?.cancel()
        val todo = sources.filter { FileStore.exists(this, it, quick = true) == null }
        if (todo.isEmpty()) return
        verifyJob = lifecycleScope.launch {
            val gone = withContext(Dispatchers.IO) { todo.filter { FileStore.exists(this@MainActivity, it) == false } }
            if (gone.isEmpty() || tabs.selectedTabPosition != tab) return@launch
            DebugLog.i("Nicht mehr vorhanden, aus der Liste entfernt: ${gone.size}")
            if (tab == 0) gone.forEach { Recents.remove(this@MainActivity, it) } else FileStore.removeProcessed(this@MainActivity, gone)
            reloadKeepingScroll()
        }
    }

    /** V49 (Punkt 2): Menü des Reiters „Verarbeitet“ – mehrere auswählen, Liste leeren, alle Dateien löschen. */
    private fun processedOptions(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, tr("Mehrere auswählen …"))
        pm.menu.add(0, 2, 1, tr("Liste leeren"))
        pm.menu.add(0, 3, 2, tr("Alle Dateien löschen …"))
        val empty = FileStore.processed(this).isEmpty()
        for (i in 0 until pm.menu.size()) pm.menu.getItem(i).isEnabled = !empty
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> { entries.firstOrNull()?.let { selected.add(it.key) }; list.adapter?.notifyDataSetChanged(); updateSelBar()
                    snack(tr("Einträge antippen, um sie auszuwählen")) }
                2 -> MaterialAlertDialogBuilder(this).setTitle(tr("Liste leeren?"))
                    .setMessage(tr("Alle Einträge verschwinden aus „Verarbeitet“. Die Dateien selbst bleiben erhalten."))
                    .setNegativeButton(tr("Abbrechen"), null)
                    .setPositiveButton(tr("Leeren")) { _, _ -> FileStore.clearProcessed(this); selected.clear(); reload() }.show()
                3 -> deleteProcessed(entries.toList())
            }
            true
        }
        pm.show()
    }

    /** V49 (Punkt 2): Dateien aus „Verarbeitet“ löschen (nach Rückfrage) und aus der Liste nehmen. */
    private fun deleteProcessed(es: List<Entry>) {
        if (es.isEmpty()) return
        MaterialAlertDialogBuilder(this).setTitle(if (es.size == 1) tr("1 Datei löschen?") else tr("{1} Dateien löschen?", es.size))
            .setMessage(es.take(6).joinToString("\n") { "• " + it.name } + (if (es.size > 6) "\n…" else "") + tr("\n\nDas lässt sich nicht rückgängig machen."))
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Löschen")) { _, _ ->
                lifecycleScope.launch {
                    val done = withContext(Dispatchers.IO) { es.filter { e -> deleteSource(e) } }
                    FileStore.removeProcessed(this@MainActivity, es.mapNotNull { it.src })
                    selected.clear(); reload()
                    snack(if (done.size == es.size) tr("{1} gelöscht", done.size) else tr("{1} von {2} gelöscht", done.size, es.size))
                }
            }.show()
    }

    /** Datei hinter einem Eintrag löschen (Pfad oder Inhalts-Adresse). */
    private fun deleteSource(e: Entry): Boolean {
        e.localFile?.let { if (FileStore.delete(it)) return true }
        val u = e.src?.uri ?: return false
        return try { android.provider.DocumentsContract.deleteDocument(contentResolver, u) } catch (_: Exception) {
            try { contentResolver.delete(u, null, null) > 0 } catch (ex: Exception) { DebugLog.w("Löschen ${e.name}: $ex"); false }
        }
    }

    /** V45 (Punkt 5): neu laden, ohne an den Anfang der Liste zu springen. */
    private fun reloadKeepingScroll() {
        val st = list.layoutManager?.onSaveInstanceState()
        reload()
        st?.let { list.layoutManager?.onRestoreInstanceState(it) }
    }

    private fun match(n: String) = query.isBlank() || n.lowercase(Locale.ROOT).contains(query.trim().lowercase(Locale.ROOT))

    private fun emptyText(t: String) { empty.text = t; empty.visibility = View.VISIBLE }

    /** Ordnerinhalt; im Listenmodus als aufklappbarer Baum. */
    private fun tree(d: File): List<Entry> {
        val out = ArrayList<Entry>()
        fun walk(x: File, depth: Int) {
            for (f in FileStore.list(x, browserFilter, browserSort)) {
                out.add(Entry(f, null, depth, meta(f, false)))
                if (!browserGrid && f.isDirectory && f.path in expanded && depth < 8) walk(f, depth + 1)
            }
        }
        walk(d, 0)
        return out
    }

    private fun meta(f: File, withDir: Boolean): String = if (f.isDirectory) (f.list()?.size ?: 0).let { if (it == 1) tr("1 Element") else tr("{1} Elemente", it) }
        else "${FileStore.sizeText(f.length())} · ${df.format(Date(f.lastModified()))}" + if (withDir) " · " + (f.parentFile?.name ?: "") else ""

    // ================================================================== Anzeige

    private val thumbPx get() = (when (thumbSize) { 0 -> 40; 2 -> 112; else -> 64 } * resources.displayMetrics.density).toInt()

    private fun render() {
        val grid = browserGrid
        val span = if (grid) when (thumbSize) { 0 -> 4; 2 -> 2; else -> 3 } else 1
        (list.layoutManager as? GridLayoutManager)?.spanCount = span
        if (list.layoutManager == null) list.layoutManager = GridLayoutManager(this, span)
        list.adapter = Adapter(grid)
        updateSelBar()
        fullMenu.findItem(R.id.action_view)?.title = if (grid) tr("Listenansicht") else tr("Rasteransicht")
    }

    private inner class Adapter(val grid: Boolean) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = entries.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val d = resources.displayMetrics.density
            val v: View = if (grid) LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding((6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt())
                // V45 (Punkt 7): Vorschau mit seitlichem Abstand – die drei Punkte liegen daneben, nicht auf dem Ordnersymbol
                val btn = ((if (thumbSize == 0) 28 else 36) * d).toInt()
                addView(FrameLayout(this@MainActivity).apply {
                    addView(ImageView(this@MainActivity).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.FIT_CENTER },
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (thumbPx * 1.35f).toInt()).apply { marginStart = btn; marginEnd = btn })
                    addView(ImageButton(this@MainActivity).apply { id = android.R.id.button1; setImageDrawable(LineIcon(this@MainActivity, Ic.MORE, Xo.TEXT)); background = Xo.ripple(this@MainActivity, borderless = true); contentDescription = tr("Optionen")
                        setPadding(0, 0, 0, 0) },
                        FrameLayout.LayoutParams(btn, btn, Gravity.TOP or Gravity.END))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(Xo.text(this@MainActivity, "", 14f, Xo.TEXT, lines = 2).apply { id = android.R.id.text1; gravity = Gravity.CENTER; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; setPadding(0, (6 * d).toInt(), 0, 0) })
                addView(Xo.text(this@MainActivity, "", 12f, Xo.TEXT2, lines = 1).apply { id = android.R.id.text2; gravity = Gravity.CENTER })
            } else LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding((8 * d).toInt(), (8 * d).toInt(), 0, (8 * d).toInt()); minimumHeight = (72 * d).toInt()
                addView(TextView(this@MainActivity).apply { id = android.R.id.toggle; textSize = 18f; gravity = Gravity.CENTER; setTextColor(Xo.TEXT2) }, LinearLayout.LayoutParams((14 * d).toInt(), (40 * d).toInt()))
                addView(ImageView(this@MainActivity).apply { id = android.R.id.icon; scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(thumbPx, (thumbPx * if (thumbSize == 0) 1f else 1.3f).toInt()).apply { marginEnd = (18 * d).toInt() })
                addView(LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL
                    addView(Xo.text(this@MainActivity, "", 18f, Xo.TEXT, lines = 1).apply { id = android.R.id.text1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
                    addView(Xo.text(this@MainActivity, "", 15.5f, Xo.TEXT2, lines = 1).apply { id = android.R.id.text2; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; setPadding(0, (2 * d).toInt(), 0, 0) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(ImageButton(this@MainActivity).apply { id = android.R.id.button1; setImageDrawable(LineIcon(this@MainActivity, Ic.MORE, Xo.TEXT)); background = Xo.ripple(this@MainActivity, borderless = true); contentDescription = tr("Optionen") }, LinearLayout.LayoutParams((52 * d).toInt(), (52 * d).toInt()))
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
            val e = entries[pos]
            val v = h.itemView
            val d = resources.displayMetrics.density
            if (!grid) {
                // V45 (Punkt 5): Ordnerzeilen halb so hoch (kleineres Symbol, weniger Rand)
                val pad = ((if (e.isDir) 3 else 8) * d).toInt()
                v.setPadding(((8 + e.depth * 18) * d).toInt(), pad, 0, pad)
                v.minimumHeight = ((if (e.isDir) 0 else 72) * d).toInt()
                v.findViewById<ImageView>(android.R.id.icon).layoutParams.height = if (e.isDir) (thumbPx * 0.62f).toInt().coerceAtLeast((30 * d).toInt())
                    else (thumbPx * if (thumbSize == 0) 1f else 1.3f).toInt()
                v.findViewById<View>(android.R.id.button1).layoutParams.height = ((if (e.isDir) 40 else 52) * d).toInt()
            }
            v.findViewById<TextView>(android.R.id.toggle)?.text = if (e.isDir) (if (e.key in expanded) "▾" else "▸") else ""
            v.findViewById<TextView>(android.R.id.text1).text = (if (e.src != null && FileStore.isFavorite(this@MainActivity, e.src)) "★ " else if (e.file != null && FileStore.isFavorite(this@MainActivity, srcOf(e))) "★ " else "") + e.name
            v.findViewById<TextView>(android.R.id.text2).text = e.meta
            val iv = v.findViewById<ImageView>(android.R.id.icon)
            iv.tag = e.key
            Thumbs.bind(this@MainActivity, iv, e.localFile, e.src?.uri, e.isDir, thumbPx * 2)
            v.background = if (e.key in selected) GradientDrawable().apply { setColor(Xo.SEL); cornerRadius = 8 * d } else Xo.ripple(this@MainActivity)
            v.setOnClickListener {
                if (selected.isNotEmpty()) { toggleSel(e); return@setOnClickListener }
                when {
                    // V45 (Punkt 6): Ordner aus den Favoriten unter „Alle Dateien“ öffnen
                    e.isDir && tabs.selectedTabPosition != 2 -> { dir = e.file; tabs.getTabAt(2)?.select(); reload() }
                    e.isDir && grid -> { dir = e.file; reload() }
                    // V45 (Punkt 5): Aufklappen behält die Scrollposition (bisher sprang die Liste an den Anfang)
                    e.isDir -> { if (!expanded.add(e.key)) expanded.remove(e.key); reloadKeepingScroll() }
                    else -> openEntry(e)
                }
            }
            v.setOnLongClickListener { toggleSel(e); true }
            v.findViewById<View>(android.R.id.button1).setOnClickListener { itemMenu(it, e) }
        }
    }

    private fun toggleSel(e: Entry) { if (!selected.add(e.key)) selected.remove(e.key); list.adapter?.notifyDataSetChanged(); updateSelBar() }

    private fun srcOf(e: Entry): DocSource = e.src ?: DocSource(Uri.fromFile(e.file!!), e.file.path, e.file.name)

    // ================================================================== Öffnen, Teilen, Drucken

    private fun openEntry(e: Entry) {
        val f = e.localFile
        // V32: DjVu-Dateien öffnet der Leser ebenfalls (über ihre PDF-Fassung)
        val isPdf = (f?.extension ?: e.name.substringAfterLast('.', "")).lowercase(Locale.ROOT) in setOf("pdf", "djvu", "djv") || e.src != null
        if (e.src != null) { startActivity(Intent(this, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_SOURCE, e.src.toJson().toString())); return }
        if (f == null) return
        if (isPdf) startActivity(Intent(this, ReaderActivity::class.java).setAction(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(f), "application/pdf"))
        else openWith(f)
    }

    private fun uriFor(e: Entry): Uri? = e.localFile?.let { FileProvider.getUriForFile(this, "$packageName.files", it) } ?: e.src?.uri

    private fun mimeOf(name: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.ROOT)) ?: "application/octet-stream"

    private fun openWith(f: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        try { startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeOf(f.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Öffnen mit"))) }
        catch (_: Exception) { Toast.makeText(this, tr("Keine passende App gefunden"), Toast.LENGTH_SHORT).show() }
    }

    private fun share(es: List<Entry>) {
        val uris = ArrayList(es.filter { !it.isDir }.mapNotNull { uriFor(it) })
        if (uris.isEmpty()) return
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).setType(mimeOf(es.first().name)).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        startActivity(Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Teilen")))
    }

    /** Lokale Kopie (für Inhalts-URIs). */
    private suspend fun localCopy(e: Entry): File? = e.localFile ?: withContext(Dispatchers.IO) {
        try {
            val f = File(File(cacheDir, "browser").apply { mkdirs() }, FileStore.safeName(e.name))
            contentResolver.openInputStream(e.src!!.uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }; f
        } catch (ex: Exception) { DebugLog.w("Kopie: $ex"); null }
    }

    private fun print(e: Entry) { lifecycleScope.launch { localCopy(e)?.let { V4Dialogs.printFile(this@MainActivity, it, e.name.substringBeforeLast('.')) } } }

    private fun saveCopyAs(e: Entry) {
        createDocument(e.name.substringBeforeLast('.') + tr("_Kopie.pdf"), e.localFile?.path) { uri ->
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        val inp = e.localFile?.inputStream() ?: contentResolver.openInputStream(e.src!!.uri)!!
                        inp.use { i -> contentResolver.openOutputStream(uri, "wt")!!.use { i.copyTo(it) } }; true
                    } catch (ex: Exception) { DebugLog.e("Kopie", ex); false }
                }
                if (ok) { FileStore.addProcessed(this@MainActivity, withContext(Dispatchers.IO) { DocSource.from(this@MainActivity, uri) }, tr("Kopie")); snack(tr("Kopie gespeichert")) }
                else snack(tr("Kopie fehlgeschlagen"))
            }
        }
    }

    private fun snack(t: String) = Snackbar.make(list, t, 3000).show()

    // ================================================================== Dateioperationen

    private fun itemMenu(anchor: View, e: Entry) {
        val pm = PopupMenu(this, anchor)
        val m = pm.menu
        val f = e.localFile
        val writable = f != null && FileStore.canBrowse()
        val pdf = e.name.lowercase(Locale.ROOT).endsWith(".pdf")
        if (!e.isDir) m.add(0, 1, 0, tr("Öffnen"))
        if (!e.isDir) m.add(0, 2, 1, tr("Öffnen mit …"))
        if (!e.isDir) m.add(0, 3, 2, tr("Teilen"))
        if (pdf) m.add(0, 4, 3, tr("Drucken …"))
        if (!e.isDir) m.add(0, 5, 4, tr("Kopie speichern unter …"))
        if (writable) { m.add(0, 6, 5, tr("Umbenennen …")); m.add(0, 7, 6, tr("Duplizieren")); m.add(0, 8, 7, tr("Verschieben …")); m.add(0, 9, 8, tr("Löschen …")) }
        if (e.isDir) m.add(0, 10, 9, tr("Neuer Ordner hier …"))
        m.add(0, 11, 10, if (FileStore.isFavorite(this, srcOf(e))) tr("Favoritenlisten …") else tr("Zu Favoriten"))   // V45: auch Ordner
        if (e.src != null && f != null && FileStore.canBrowse()) m.add(0, 12, 11, tr("Im Ordner anzeigen"))
        if (tabs.selectedTabPosition == 0) m.add(0, 13, 12, tr("Aus „Zuletzt“ entfernen"))
        if (tabs.selectedTabPosition == 1) m.add(0, 14, 12, tr("Aus dieser Liste entfernen"))
        if (tabs.selectedTabPosition == 3) m.add(0, 15, 12, tr("Aus „Verarbeitet“ entfernen"))
        if (!e.isDir) m.add(0, 16, 13, tr("Eigenschaften"))
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> openEntry(e)
                2 -> lifecycleScope.launch { localCopy(e)?.let { openWith(it) } }
                3 -> share(listOf(e))
                4 -> print(e)
                5 -> saveCopyAs(e)
                6 -> rename(f!!)
                7 -> { FileStore.duplicate(f!!)?.let { snack(tr("Dupliziert: {1}", it.name)) } ?: snack(tr("Duplizieren nicht möglich")); reload() }
                8 -> chooseFolder { t -> FileStore.move(f!!, t)?.let { FileStore.relink(this, f, it); snack(tr("Verschoben nach {1}", t.name)) } ?: snack(tr("Verschieben nicht möglich")); reload() }
                9 -> confirmDelete(listOf(e))
                10 -> newFolder(e.file!!)
                11 -> favorites(srcOf(e))
                12 -> { tabs.getTabAt(2)?.select(); dir = f!!.parentFile; browserGrid = true; reload() }
                13 -> { Recents.remove(this, e.src!!); reload() }
                14 -> { FileStore.setInList(this, favList, e.src!!, false); reload() }
                15 -> { FileStore.removeProcessed(this, e.src!!); reload() }
                16 -> properties(e)
            }
            true
        }
        pm.show()
    }

    private fun rename(f: File) {
        val et = ui.edit(f.name)
        MaterialAlertDialogBuilder(this).setTitle(tr("Umbenennen")).setView(FrameLayout(this).apply { setPadding(ui.dp(20f), 0, ui.dp(20f), 0); addView(et) })
            .setPositiveButton("OK") { _, _ -> FileStore.rename(f, et.text.toString())?.let { FileStore.relink(this, f, it); snack(tr("Umbenannt")) } ?: snack(tr("Umbenennen nicht möglich (Name vergeben?)")); reload() }
            .setNegativeButton(tr("Abbrechen"), null).show()
        et.requestFocus(); et.setSelection(0, f.nameWithoutExtension.length)
    }

    private fun newFolder(parent: File) {
        val et = ui.edit(tr("Neuer Ordner"))
        MaterialAlertDialogBuilder(this).setTitle(tr("Neuer Ordner in „{1}“", parent.name.ifEmpty { tr("Interner Speicher") })).setView(FrameLayout(this).apply { setPadding(ui.dp(20f), 0, ui.dp(20f), 0); addView(et) })
            .setPositiveButton(tr("Anlegen")) { _, _ -> FileStore.newFolder(parent, et.text.toString())?.let { expanded.add(parent.path); snack(tr("Ordner „{1}“ angelegt", it.name)) } ?: snack(tr("Ordner konnte nicht angelegt werden")); reload() }
            .setNegativeButton(tr("Abbrechen"), null).show()
        et.requestFocus(); et.selectAll()
    }

    private fun confirmDelete(es: List<Entry>) {
        val files = es.mapNotNull { it.localFile }
        if (files.isEmpty()) return
        MaterialAlertDialogBuilder(this).setTitle(tr("{1} Element(e) löschen?", files.size))
            .setMessage(files.take(6).joinToString("\n") { "• " + it.name } + (if (files.size > 6) "\n…" else "") + tr("\n\nOrdner werden mit Inhalt gelöscht. Das lässt sich nicht rückgängig machen."))
            .setPositiveButton(tr("Löschen")) { _, _ -> val n = files.count { FileStore.delete(it) }; selected.clear(); snack(tr("{1} gelöscht", n)); reload() }
            .setNegativeButton(tr("Abbrechen"), null).show()
    }

    /** Zielordner wählen (einfacher Ordnerdialog). */
    private fun chooseFolder(done: (File) -> Unit) {
        var cur = dir ?: FileStore.root()
        fun show() {
            val subs = FileStore.list(cur, FileStore.Filter.ALL, FileStore.Sort.NAME_ASC).filter { it.isDirectory }
            val names = (if (cur != FileStore.root()) listOf(tr("↑ Übergeordneter Ordner")) else emptyList()) + subs.map { "📁 " + it.name }
            MaterialAlertDialogBuilder(this).setTitle(cur.absolutePath.removePrefix(FileStore.root().absolutePath).ifEmpty { "/" })
                .setItems(names.toTypedArray()) { _, i ->
                    val up = cur != FileStore.root()
                    cur = if (up && i == 0) cur.parentFile!! else subs[i - if (up) 1 else 0]
                    show()
                }
                .setPositiveButton(tr("Hierher")) { _, _ -> done(cur) }
                .setNeutralButton(tr("Neuer Ordner")) { _, _ -> val et = ui.edit(tr("Neuer Ordner"))
                    MaterialAlertDialogBuilder(this).setView(FrameLayout(this).apply { setPadding(ui.dp(20f), 0, ui.dp(20f), 0); addView(et) })
                        .setPositiveButton(tr("Anlegen")) { _, _ -> FileStore.newFolder(cur, et.text.toString())?.let { cur = it }; show() }.show() }
                .setNegativeButton(tr("Abbrechen"), null).show()
        }
        show()
    }

    private fun favorites(s: DocSource) {
        val lists = FileStore.favoriteLists(this).keys.toList()
        if (lists.size == 1 && !FileStore.isFavorite(this, s)) { FileStore.setInList(this, lists[0], s, true); snack(tr("Zu „{1}“ hinzugefügt", lists[0])); reload(); return }
        val inLists = FileStore.listsOf(this, s)
        val checked = lists.map { it in inLists }.toBooleanArray()
        MaterialAlertDialogBuilder(this).setTitle(tr("Favoritenlisten")).setMultiChoiceItems(lists.toTypedArray(), checked) { _, i, c -> checked[i] = c }
            .setPositiveButton("OK") { _, _ -> lists.forEachIndexed { i, n -> FileStore.setInList(this, n, s, checked[i]) }; reload() }
            .setNeutralButton(tr("Neue Liste …")) { _, _ -> newList(s) }
            .setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun newList(add: DocSource? = null) {
        val et = ui.edit("", tr("Name der Liste"))
        MaterialAlertDialogBuilder(this).setTitle(tr("Neue Favoritenliste")).setView(FrameLayout(this).apply { setPadding(ui.dp(20f), 0, ui.dp(20f), 0); addView(et) })
            .setPositiveButton(tr("Anlegen")) { _, _ ->
                val n = et.text.toString().trim(); if (n.isEmpty()) return@setPositiveButton
                val m = FileStore.favoriteLists(this); m.getOrPut(n) { ArrayList() }; FileStore.saveFavoriteLists(this, m)
                add?.let { FileStore.setInList(this, n, it, true) }
                favList = n; reload()
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun listMenu(n: String) {
        val items = if (n == FileStore.DEFAULT_LIST) arrayOf(tr("Leeren")) else arrayOf(tr("Umbenennen"), tr("Löschen"))
        MaterialAlertDialogBuilder(this).setTitle(n).setItems(items) { _, i ->
            when (items[i]) {
                tr("Leeren") -> { val m = FileStore.favoriteLists(this); m[n]?.clear(); FileStore.saveFavoriteLists(this, m) }
                tr("Löschen") -> { FileStore.deleteList(this, n); favList = FileStore.DEFAULT_LIST }
                else -> { val et = ui.edit(n); MaterialAlertDialogBuilder(this).setTitle(tr("Umbenennen")).setView(FrameLayout(this).apply { setPadding(ui.dp(20f), 0, ui.dp(20f), 0); addView(et) })
                    .setPositiveButton("OK") { _, _ -> val nn = et.text.toString().trim(); if (nn.isNotEmpty()) { FileStore.renameList(this, n, nn); favList = nn; reload() } }.show() }
            }
            reload()
        }.show()
    }

    private fun properties(e: Entry) {
        val f = e.localFile
        lifecycleScope.launch {
            val pages = if (e.name.lowercase(Locale.ROOT).endsWith(".pdf")) withContext(Dispatchers.IO) {
                try { localCopy(e)?.let { com.tom_roush.pdfbox.pdmodel.PDDocument.load(it, com.tom_roush.pdfbox.io.MemoryUsageSetting.setupTempFileOnly()).use { d -> d.numberOfPages } } } catch (_: Exception) { null }
            } else null
            val txt = listOfNotNull(tr("Name: {1}", e.name), f?.let { tr("Ordner: {1}", it.parent) }, f?.let { tr("Größe: {1}", FileStore.sizeText(it.length())) }, f?.let { tr("Geändert: {1}", df.format(Date(it.lastModified()))) },
                pages?.let { tr("Seiten: {1}", it) }, e.src?.let { tr("Quelle: {1}", it.uri) }).joinToString("\n")
            MaterialAlertDialogBuilder(this@MainActivity).setTitle(tr("Eigenschaften")).setMessage(txt).setPositiveButton("OK", null).show()
        }
    }

    // ================================================================== Mehrfachauswahl

    private fun updateSelBar() {
        selBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        findViewById<View>(R.id.btnOpen).visibility = if (selected.isEmpty() && nav == 0) View.VISIBLE else View.GONE
        selRow.removeAllViews()
        if (selected.isEmpty()) return
        val sel = entries.filter { it.key in selected }
        fun b(t: String, f: () -> Unit) = selRow.addView(ui.button(t) { f() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(4f) })
        selRow.addView(TextView(this).apply { text = tr("{1} ausgewählt  ", sel.size); textSize = 14f })
        b(tr("Alle")) { entries.forEach { selected.add(it.key) }; list.adapter?.notifyDataSetChanged(); updateSelBar() }
        b(tr("Teilen")) { share(sel) }
        val pdfs = sel.filter { it.name.lowercase(Locale.ROOT).endsWith(".pdf") }
        if (pdfs.size >= 2) b(tr("Zusammenführen")) { merge(pdfs) }
        if (FileStore.canBrowse() && sel.all { it.localFile != null }) {
            b(tr("Verschieben")) { chooseFolder { t -> var n = 0; sel.forEach { e -> FileStore.move(e.localFile!!, t)?.let { FileStore.relink(this, e.localFile!!, it); n++ } }; selected.clear(); snack(tr("{1} verschoben", n)); reload() } }
            b(tr("Duplizieren")) { val n = sel.count { FileStore.duplicate(it.localFile!!) != null }; selected.clear(); snack(tr("{1} dupliziert", n)); reload() }
            b(tr("Löschen")) { confirmDelete(sel) }
        }
        // V49 (Punkt 2): im Reiter „Verarbeitet“ mehrere auf einmal aus der Liste nehmen bzw. löschen
        if (tabs.selectedTabPosition == 3) {
            b(tr("Aus Liste entfernen")) { FileStore.removeProcessed(this, sel.mapNotNull { it.src }); selected.clear(); reload() }
            if (!(FileStore.canBrowse() && sel.all { it.localFile != null })) b(tr("Löschen")) { deleteProcessed(sel) }
        }
        b(tr("★ Favorit")) { sel.forEach { FileStore.setInList(this, favList.takeIf { tabs.selectedTabPosition == 1 } ?: FileStore.DEFAULT_LIST, srcOf(it), true) }; selected.clear(); reload() }
        b("✕") { selected.clear(); render() }
    }

    /** V45 (Punkt 3): erst die Reihenfolge festlegen (Ziehen wie bei Xodo), dann zusammenführen. */
    private fun merge(es: List<Entry>) {
        val items = es.map { e -> MergeSorter.Item(e.name, e.localFile?.parent ?: e.src?.uri?.toString().orEmpty(), e.localFile, e.src?.uri, e) }
        MergeSorter(this, items) { sorted -> mergeNow(sorted.map { it.tag as Entry }) }.show()
    }

    private fun mergeNow(es: List<Entry>) {
        // V49 (Punkt 1): erst nach dem Dateinamen fragen (abschaltbar unter Einstellungen › Zusammenführen)
        MergeName.ask(this, tr("Zusammengefuehrt")) { base -> mergeTo(es, "$base.pdf") }
    }

    private fun mergeTo(es: List<Entry>, fileName: String) {
        createDocument(fileName) { uri ->
            lifecycleScope.launch {
                try {
                    val pairs = es.mapNotNull { e -> localCopy(e)?.let { it to e.name } }
                    val files = pairs.map { it.first }
                    val names = pairs.map { it.second }
                    val mode = open.pdfreader.ultimate.io.Prefs(this@MainActivity).mergeOutline
                    withContext(Dispatchers.IO) { contentResolver.openOutputStream(uri, "wt")!!.use { PageOps.merge(files, names, mode, it) { m -> DebugLog.i(m) } } }
                    val src = withContext(Dispatchers.IO) { DocSource.from(this@MainActivity, uri) }
                    FileStore.addProcessed(this@MainActivity, src, tr("Zusammengeführt"))
                    selected.clear(); reload()
                    Snackbar.make(list, tr("„{1}“ erstellt", src.name), 6000).setAction(tr("Öffnen")) {
                        startActivity(Intent(this@MainActivity, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_SOURCE, src.toJson().toString()))
                    }.show()
                } catch (e: Exception) { DebugLog.e("Zusammenführen", e); snack(tr("Zusammenführen fehlgeschlagen: {1}", e.message)) }
            }
        }
    }

    // ================================================================== V5: Startseite nach der Vorlage

    private lateinit var fullMenu: android.view.Menu
    /** 0 = Dateien, 1 = Werkzeugkasten. */
    private var nav = 0

    /** Menübefehl (Regler-Blatt, Tests). */
    fun menuAction(id: Int) = onMenu(id)

    private fun optionsSheet() = Xo.menuSheet(this, fullMenu, null, { id ->
        when (id) {
            R.id.action_view -> if (browserGrid) Ic.LIST else Ic.GRID; R.id.action_sort -> Ic.SORT; R.id.action_filter -> Ic.FILTER
            R.id.action_thumb -> Ic.IMAGE; R.id.action_new_folder -> Ic.FOLDER; R.id.action_new_pdf -> Ic.ADD_PAGE; R.id.action_images_pdf -> Ic.CONVERT
            R.id.action_merge -> Ic.MERGE; R.id.action_access -> Ic.LOCK; R.id.action_help -> Ic.INFO; R.id.action_settings -> Ic.GEAR; R.id.action_log -> Ic.BUG; R.id.action_exit -> Ic.POWER
            else -> null
        }
    }, setOf(R.id.gm_new, R.id.gm_app)) { onMenu(it.itemId) }

    internal fun recentOptions(anchor: View): PopupMenu = PopupMenu(this, anchor).apply {
        inflate(R.menu.main_recents)
        I18n.apply(menu)
        menu.findItem(R.id.recent_layout).title = if (browserGrid) tr("Raster") else tr("Liste")
        menu.findItem(if (browserGrid) R.id.recent_grid else R.id.recent_list).isChecked = true
        menu.findItem(recentFilter).isChecked = true
        menu.findItem(R.id.action_clear_recents).isEnabled = Recents.list(this@MainActivity).isNotEmpty()
        setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.recent_list, R.id.recent_grid -> {
                    browserGrid = it.itemId == R.id.recent_grid
                    reload()
                }
                R.id.recent_filter_all, R.id.recent_filter_marked, R.id.recent_filter_unmarked -> {
                    recentFilter = it.itemId
                    selected.clear()
                    reload()
                }
                R.id.action_clear_recents -> confirmClearRecents()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
    }

    private fun confirmClearRecents() {
        if (Recents.list(this).isEmpty()) return
        MaterialAlertDialogBuilder(this).setTitle(tr("Liste löschen"))
            .setMessage(tr("Alle Einträge aus der Liste der letzten Dokumente entfernen?"))
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Löschen")) { _, _ ->
                Recents.clear(this)
                selected.clear()
                reload()
            }.show()
    }

    /** Werkzeuge (Kärtchen „Für Sie ausgewählt“ und Werkzeugkasten). */
    private data class Tl(val ic: Ic, val label: String, val run: () -> Unit)

    private val tools: List<Tl> by lazy { listOf(
        Tl(Ic.MARKS_EXPORT, tr("Anzeigen & Kommentieren")) { pick.launch(arrayOf("application/pdf", *open.pdfreader.ultimate.io.DjVu.MIME)) },
        Tl(Ic.SIGN_DOC, tr("PDF unter-\nschreiben")) { withPdf("sign") },
        Tl(Ic.CONVERT, tr("In PDF umwandeln")) { imagesToPdf() },
        Tl(Ic.MERGE, tr("Seiten zusammen-\nführen")) { mergePicked() },
        Tl(Ic.EXTRACT, tr("Seiten extrahieren")) { withPdf("extract") },
        Tl(Ic.GRID, tr("Seiten bearbeiten")) { withPdf("organize") },
        Tl(Ic.SPLIT, tr("PDF aufteilen")) { withPdf("split") },
        Tl(Ic.FORM, tr("Formular ausfüllen")) { withPdf("form") },
        Tl(Ic.REDACT, tr("Schwärzen")) { withPdf("redact") },
        Tl(Ic.FLATTEN, tr("Anmerkungen einbetten")) { withPdf("flatten") },
        Tl(Ic.TAG, tr("Seiten nummerieren")) { withPdf("labels") },
        Tl(Ic.LIST, tr("Gliederung bearbeiten")) { withPdf("outline") },
        Tl(Ic.PAPERCLIP, tr("Anhänge exportieren")) { withPdf("attachments") },
        // V39 (Video 6)
        Tl(Ic.LOCK, tr("Sicheres PDF")) { withPdf("secure") },
        Tl(Ic.PRINT, tr("Drucken")) { withPdf("print") },
        // V45 (Punkt 1)
        Tl(Ic.INFO, tr("Metadaten")) { withPdf("metadata") },
        // V46: KI-Assistent (Mistral)
        Tl(Ic.KI_OUTLINE, tr("Gliederung automatisch")) { withPdf("autooutline") },
        Tl(Ic.KI_ASK, tr("Dokument fragen (KI)")) { withPdf("ask") },
        Tl(Ic.KI_SUMMARY, tr("Kapitel zusammen-\nfassen (KI)")) { withPdf("summary") },
        Tl(Ic.ADD_PAGE, tr("Neue leere PDF")) { newPdf() },
    ) }

    private fun setupForYou() {
        val row = findViewById<LinearLayout>(R.id.forYouRow)
        for (t in tools.take(6)) row.addView(Xo.card(this, t.ic, t.label.replace("\n", "\n"), 112f) { t.run() })
        val head = findViewById<TextView>(R.id.forYouHeader)
        val box = findViewById<View>(R.id.forYou)
        fun upd() {
            val open = getSharedPreferences("files", MODE_PRIVATE).getBoolean("for_you", true)
            box.visibility = if (open) View.VISIBLE else View.GONE
            head.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, LineIcon(this, if (open) Ic.CHEV_UP else Ic.CHEV_DOWN, Xo.TEXT, 20f), null)
            head.text = tr("Für Sie ausgewählt")
        }
        head.setOnClickListener { val sp = getSharedPreferences("files", MODE_PRIVATE); sp.edit().putBoolean("for_you", !sp.getBoolean("for_you", true)).apply(); upd() }
        head.setCompoundDrawablePadding(Xo.dp(this, 10f))
        // Pfeil direkt hinter den Text
        head.layoutParams = (head.layoutParams as LinearLayout.LayoutParams).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT }
        upd()
        // Werkzeugkasten
        val col = findViewById<LinearLayout>(R.id.toolsCol)
        col.addView(Xo.section(this, tr("Werkzeugkasten")).apply { textSize = 22f })
        col.addView(Xo.text(this, tr("Werkzeug antippen, dann die PDF wählen."), 15f, Xo.TEXT2, lines = 2).apply { setPadding(Xo.dp(this@MainActivity, 20f), 0, Xo.dp(this@MainActivity, 20f), Xo.dp(this@MainActivity, 12f)) })
        val cols = if (resources.configuration.screenWidthDp > 600) 5 else 3
        val w = (resources.configuration.screenWidthDp - 32 - 8 * (cols - 1)) / cols.toFloat()
        for (chunk in tools.chunked(cols)) col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(Xo.dp(this@MainActivity, 16f), 0, 0, Xo.dp(this@MainActivity, 8f))
            for (t in chunk) addView(Xo.card(this@MainActivity, t.ic, t.label.replace("\n", "\n"), w) { t.run() })
        })
    }

    private fun setupNav() {
        val bar = findViewById<LinearLayout>(R.id.bottomNav)
        val items = listOf(Ic.FILES to tr("Dateien"), Ic.TOOLBOX to tr("Werkzeugkasten"), Ic.SIGN to tr("Unterschreiben"), Ic.CONVERT to tr("Bild → PDF"))
        fun paint() {
            for (i in 0 until bar.childCount) {
                val v = bar.getChildAt(i) as LinearLayout
                val on = i == nav
                (v.getChildAt(0) as ImageView).setImageDrawable(LineIcon(this, items[i].first, if (on) Xo.ACCENT else Xo.TEXT, 26f))
                (v.getChildAt(1) as TextView).setTextColor(if (on) Xo.ACCENT else Xo.TEXT)
            }
            findViewById<View>(R.id.browser).visibility = if (nav == 0) View.VISIBLE else View.GONE
            findViewById<View>(R.id.toolsView).visibility = if (nav == 1) View.VISIBLE else View.GONE
            findViewById<View>(R.id.btnOpen).visibility = if (nav == 0 && selected.isEmpty()) View.VISIBLE else View.GONE
            tb.title = if (nav == 0) tr("Dateien") else tr("Werkzeugkasten")
        }
        items.forEachIndexed { i, (ic, label) ->
            bar.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = Xo.ripple(this@MainActivity, borderless = true)
                addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(Xo.dp(this@MainActivity, 28f), Xo.dp(this@MainActivity, 28f)))
                addView(Xo.text(this@MainActivity, label, 13f).apply { gravity = Gravity.CENTER; setPadding(Xo.dp(this@MainActivity, 2f), Xo.dp(this@MainActivity, 4f), Xo.dp(this@MainActivity, 2f), 0) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                contentDescription = label
                setOnClickListener {
                    when (i) {
                        0, 1 -> { nav = i; paint() }
                        2 -> withPdf("sign")
                        3 -> imagesToPdf()
                    }
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        paint()
    }

    private fun setupFab() {
        val fab = findViewById<ImageView>(R.id.btnOpen)
        val f = Xo.fab(this, square = true, desc = tr("PDF öffnen oder neu erstellen")) {}
        fab.setImageDrawable(f.drawable); fab.background = f.background; fab.elevation = f.elevation; fab.scaleType = ImageView.ScaleType.CENTER
        fun open() {
            Xo.speedDial(findViewById(R.id.mainRoot), fab, listOf(
                Triple(Ic.FILE, tr("PDF öffnen")) { pick.launch(arrayOf("application/pdf", *open.pdfreader.ultimate.io.DjVu.MIME)) },
                Triple(Ic.ADD_PAGE, tr("Neue leere PDF")) { newPdf() },
                Triple(Ic.IMAGE, tr("Aus Bildern (In PDF umwandeln)")) { imagesToPdf() },
                Triple(Ic.MERGE, tr("PDFs zusammenführen")) { mergePicked() },
                Triple(Ic.FOLDER, tr("Neuer Ordner")) { if (FileStore.canBrowse()) newFolder(dir ?: FileStore.root()) else access() },
            ))
            fab.setOnClickListener { open() }
        }
        fab.setOnClickListener { open() }
    }

    /** Mehrere PDFs wählen und zusammenführen. */
    private fun mergePicked() {
        manyPicked = { uris -> lifecycleScope.launch {
            val es = withContext(Dispatchers.IO) { uris.map { u -> DocSource.persist(this@MainActivity, u); Entry(null, DocSource.from(this@MainActivity, u)) } }
            if (es.size < 2) snack(tr("Bitte mindestens zwei PDFs wählen.")) else merge(es)
        } }
        pickMany.launch(arrayOf("application/pdf"))
    }

    /** Bilder (Fotos, Scans) als neue PDF speichern – eine Seite je Bild. */
    private fun imagesToPdf() {
        manyPicked = { uris ->
            createDocument(tr("Bilder.pdf")) { out -> lifecycleScope.launch {
                try {
                    val n = withContext(Dispatchers.IO) {
                        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
                            var k = 0
                            for (u in uris) {
                                val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                contentResolver.openInputStream(u)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
                                var smp = 1; while (o.outWidth / smp > 2400 || o.outHeight / smp > 2400) smp *= 2
                                val bmp = contentResolver.openInputStream(u)?.use { android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = smp }) } ?: continue
                                doc.addPage(PageOps.imagePage(doc, bmp)); bmp.recycle(); k++
                            }
                            contentResolver.openOutputStream(out, "wt")!!.use { doc.save(it) }
                            k
                        }
                    }
                    DocSource.persist(this@MainActivity, out)
                    val src = withContext(Dispatchers.IO) { DocSource.from(this@MainActivity, out) }
                    FileStore.addProcessed(this@MainActivity, src, tr("Aus {1} Bild(ern)", n))
                    reload()
                    Snackbar.make(list, tr("„{1}“ mit {2} Seite(n) erstellt", src.name, n), 6000).setAction(tr("Öffnen")) {
                        startActivity(Intent(this@MainActivity, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_SOURCE, src.toJson().toString()))
                    }.show()
                } catch (e: Exception) { DebugLog.e("Bilder → PDF", e); snack(tr("Umwandeln fehlgeschlagen: {1}", e.message)) }
            } }
        }
        pickMany.launch(arrayOf("image/*"))
    }

    // ================================================================== Menü

    private fun onMenu(id: Int) {
        when (id) {
            R.id.action_search -> { searchBar.visibility = View.VISIBLE; searchText.requestFocus()
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(searchText, 0) }
            R.id.action_view -> { browserGrid = !browserGrid; reload() }
            R.id.action_sort -> { val v = FileStore.Sort.entries
                MaterialAlertDialogBuilder(this).setTitle(tr("Sortieren")).setSingleChoiceItems(v.map { it.label }.toTypedArray(), v.indexOf(browserSort)) { d, i -> browserSort = v[i]; d.dismiss(); reload() }.show() }
            R.id.action_filter -> { val v = FileStore.Filter.entries
                MaterialAlertDialogBuilder(this).setTitle(tr("Dateityp")).setSingleChoiceItems(v.map { it.label }.toTypedArray(), v.indexOf(browserFilter)) { d, i -> browserFilter = v[i]; d.dismiss(); reload() }.show() }
            R.id.action_thumb -> MaterialAlertDialogBuilder(this).setTitle(tr("Vorschaugröße")).setSingleChoiceItems(arrayOf(tr("Klein"), tr("Mittel"), tr("Groß")), thumbSize) { d, i -> thumbSize = i; d.dismiss(); list.layoutManager = null; render() }.show()
            R.id.action_new_folder -> if (FileStore.canBrowse()) newFolder(dir ?: FileStore.root()) else access()
            R.id.action_new_pdf -> newPdf()
            R.id.action_merge -> mergePicked()
            R.id.action_images_pdf -> imagesToPdf()
            R.id.action_access -> access()
            R.id.action_help -> startActivity(Intent(this, HelpActivity::class.java))
            R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            R.id.action_log -> startActivity(Intent(this, LogActivity::class.java))
            R.id.action_exit -> finishAffinity()
        }
    }

    private fun access() {
        try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
        catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Exception) {} }
    }

    private fun newPdf() {
        val sizes = listOf("A4" to (595.28f to 841.89f), "A5" to (419.53f to 595.28f), "Letter" to (612f to 792f))
        var size = 0; var land = false
        val col = ui.column()
        col.addView(ChipGroup(this).apply { isSingleSelection = true; sizes.forEachIndexed { i, (n, _) -> addView(ui.chip(n, i == 0) { size = i }) } })
        col.addView(ChipGroup(this).apply { isSingleSelection = true; addView(ui.chip(tr("Hochformat"), true) { land = false }); addView(ui.chip(tr("Querformat")) { land = true }) })
        val cnt = ui.edit("1", tr("Seiten"), InputType.TYPE_CLASS_NUMBER); col.addView(cnt)
        MaterialAlertDialogBuilder(this).setTitle(tr("Neue leere PDF")).setView(col).setPositiveButton(tr("Erstellen …")) { _, _ ->
            val (w0, h0) = sizes[size].second; val (w, h) = if (land) h0 to w0 else w0 to h0
            val n = cnt.text.toString().toIntOrNull()?.coerceIn(1, 500) ?: 1
            createDocument(tr("Neu.pdf")) { uri ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { PageOps.newDocument(w, h, n).use { d -> contentResolver.openOutputStream(uri, "wt")!!.use { d.save(it) } } }
                    DocSource.persist(this@MainActivity, uri)
                    val src = withContext(Dispatchers.IO) { DocSource.from(this@MainActivity, uri) }
                    FileStore.addProcessed(this@MainActivity, src, tr("Neu erstellt"))
                    startActivity(Intent(this@MainActivity, ReaderActivity::class.java).putExtra(ReaderActivity.EXTRA_SOURCE, src.toJson().toString()))
                }
            }
        }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun checkCrash() {
        val sp = getSharedPreferences("crash", Context.MODE_PRIVATE)
        val path = sp.getString("pending", null) ?: return
        sp.edit().remove("pending").apply()
        val f = File(path)
        if (!f.exists()) return
        DebugLog.i("Absturzbericht vom letzten Mal gefunden: ${f.name}")
        MaterialAlertDialogBuilder(this).setTitle(tr("Die App ist beim letzten Mal abgestürzt"))
            .setMessage(tr("Ein Absturzbericht wurde gespeichert. Zum Weiterleiten auf „Teilen“ tippen."))
            .setPositiveButton(tr("Teilen")) { _, _ ->
                val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Absturzbericht teilen")))
            }
            .setNeutralButton(tr("In Download speichern")) { _, _ -> DebugLog.saveToDownloads(this, f) }
            .setNegativeButton(tr("Schließen"), null).show()
    }
}

/** Vorschaubilder im Dateibrowser (erste PDF-Seite bzw. Bild), im Hintergrund mit Zwischenspeicher. */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val exec = Executors.newFixedThreadPool(2)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun bind(ctx: Context, iv: ImageView, file: File?, uri: Uri?, dir: Boolean, px: Int) {
        val tint = MaterialColors.getColor(iv, androidx.appcompat.R.attr.colorPrimary)
        iv.background = null
        if (dir) { iv.clearColorFilter(); iv.setImageDrawable(LineIcon(ctx, Ic.FOLDER, Xo.TEXT, 40f)); return }
        val key = (file?.let { "${it.path}|${it.lastModified()}|${it.length()}" } ?: uri.toString()) + "|$px"
        val tag = iv.tag
        cache.get(key)?.let { iv.clearColorFilter(); iv.setImageBitmap(it); iv.background = frame(); return }
        iv.setImageResource(R.drawable.ic_pdf); iv.setColorFilter(tint)
        val ext = (file?.extension ?: "pdf").lowercase(Locale.ROOT)
        if (ext !in setOf("pdf", "jpg", "jpeg", "png", "webp", "gif", "bmp")) return
        exec.execute {
            val bmp = try { if (ext == "pdf") pdfThumb(ctx, file, uri, px) else imageThumb(file!!, px) } catch (_: Throwable) { null }
            if (bmp != null) { cache.put(key, bmp); main.post { if (iv.tag == tag) { iv.clearColorFilter(); iv.setImageBitmap(bmp); iv.background = frame() } } }
        }
    }

    private fun frame() = GradientDrawable().apply { setColor(Color.WHITE); setStroke(1, Color.LTGRAY) }

    /** V14: erste Seite als Bild (z. B. für Startbildschirm-Verknüpfungen). */
    fun firstPage(ctx: Context, file: File?, uri: Uri?, px: Int): Bitmap? = pdfThumb(ctx, file, uri, px)

    private fun pdfThumb(ctx: Context, file: File?, uri: Uri?, px: Int): Bitmap? {
        val pfd = if (file != null) ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) else ctx.contentResolver.openFileDescriptor(uri!!, "r") ?: return null
        pfd.use { fd ->
            android.graphics.pdf.PdfRenderer(fd).use { r ->
                if (r.pageCount == 0) return null
                r.openPage(0).use { p ->
                    val w = px; val h = (px.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); bmp.eraseColor(Color.WHITE)
                    p.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bmp
                }
            }
        }
    }

    private fun imageThumb(f: File, px: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / s > px * 2) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }
}
