package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Spanned
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Mark
import open.pdfreader.ultimate.core.AnnotationFilter
import open.pdfreader.ultimate.core.MarkText
import open.pdfreader.ultimate.core.MarkType
import open.pdfreader.ultimate.core.Search
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.core.Span
import open.pdfreader.ultimate.core.TextUnits
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import open.pdfreader.ultimate.io.TabStore
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.Prefs
import open.pdfreader.ultimate.io.Recents
import android.view.ViewGroup
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Erzeugt den Seitenrenderer (in Tests ersetzbar). */
object RasterizerFactory {
    var create: (File) -> Rasterizer = { AndroidRasterizer(it) }
}

class ReaderActivity : AppCompatActivity(), ReaderView.Host, PageView.Host, DocSession.Listener {

    lateinit var prefs: Prefs
    lateinit var styles: Styles
    lateinit var toolbar: MaterialToolbar
    lateinit var reader: ReaderView
    lateinit var pages: PageView
    private lateinit var pageChip: TextView
    private lateinit var loading: View
    private lateinit var loadingText: TextView
    private lateinit var tabs: TabLayout
    private lateinit var toolBar: View
    private lateinit var toolRow: LinearLayout
    private lateinit var toolRow2: LinearLayout
    private lateinit var toolScroll2: View
    private lateinit var toolEnd: LinearLayout
    private lateinit var readerRoot: View
    private lateinit var dock: ReaderToolDock
    private var handSelected = false
    private var selectedRedactions: Set<String> = emptySet()
    lateinit var v4: V4Dialogs
    lateinit var chrome: ReaderChrome
    /** V33 (Punkte 2 und 3): Anhänge abspielen, öffnen, exportieren. */
    internal val attach by lazy { AttachmentsUi(this) }
    /** V34 (Punkt 3): Spoiler aufdecken. */
    internal val spoiler by lazy { SpoilerPopup(this) }
    /** V36: Text direkt auf der Seite schreiben (Xodo). */
    internal val inlineText by lazy { InlineText(this) }
    /** V38 (Video 2): Formular-Textfelder direkt im Feld ausfüllen. */
    internal val inlineField by lazy { InlineField(this) }
    /** V38: neue Werkzeuge und Dialoge. */
    internal val v38 by lazy { V38Dialogs(this) }
    internal val v39 by lazy { V39Dialogs(this) }
    internal val v40 by lazy { V40Ui(this) }
    /** V42: Bilder der PDF im Lesemodus. */
    internal val readerImages by lazy { ReaderImages(this) }
    internal val scan by lazy { ScanUi(this) }
    internal val fieldDetect by lazy { FieldDetectUi(this) }
    internal val convert by lazy { ConvertUi(this) }
    internal val snapshot by lazy { SnapshotUi(this) }
    internal val attachEdit by lazy { AttachmentsEditor(this) }
    internal val secure by lazy { SecurePdfUi(this) }
    /** V46: KI-Assistent (Mistral): Fragen an das Dokument, Zusammenfassen als Notiz, Gliederung automatisch. */
    internal val ki by lazy { KiAssist(this) }
    val adapter = ParaAdapter()
    lateinit var lm: LinearLayoutManager
    var session: DocSession? = null
    val docs = ArrayList<DocSession>()
    lateinit var selection: Selection
        private set
    lateinit var dialogs: Dialogs
    lateinit var barReflow: ActionPopup
    lateinit var barPage: ActionPopup
    var activeTool: Tool? = null
    /** V19: Seite, die nach dem nächsten erfolgreichen Seitenumbau angezeigt wird (nach dem Löschen: neue erste Seite). */
    var pageAfterReload: Int? = null
    var pageMode = false
        private set
    var fullscreen = false
        private set
    internal val isFullscreen get() = fullscreen
    private var readerForeground = false
    private val closingTabs = HashSet<DocSession>()
    private var speaker: Speaker? = null
    private val hideChip = Runnable { pageChip.animate().alpha(0f).setDuration(300).start() }
    private var lastPage = -1
    private val erasedThisStroke = HashSet<String>()
    private var erasing = false
    private var lastInk: Triple<String, Long, Tool>? = null
    // Suche
    var hits: List<Search.Hit> = emptyList()
    var hitIndex = -1

    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val cb = pendingCreate; pendingCreate = null
        if (uri != null) cb?.invoke(uri)
    }
    private var pendingCreate: ((Uri) -> Unit)? = null
    /** Neue Datei: am Standardspeicherort (Einstellungen › Allgemein) oder Ort abfragen. */
    fun createDocument(name: String, cb: (Uri) -> Unit) {
        SaveTarget.direct(this, name, session?.source?.path)?.let { cb(it); return }
        askDocument(name, cb)
    }
    /** Ort immer abfragen (Export der Markierungen hat seinen eigenen Speicherort). */
    fun askDocument(name: String, cb: (Uri) -> Unit) { pendingCreate = cb; createDoc.launch(name) }

    private val openPdf = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            DocSource.persist(this@ReaderActivity, uri)
            openDoc(withContext(Dispatchers.IO) { DocSource.from(this@ReaderActivity, uri) })
        }
    }

    /** V4: Bild, mehrere PDFs, Ordner wählen. */
    val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> val cb = imagePicked; imagePicked = null; if (uri != null) cb?.invoke(uri) }
    /** V38: beliebige Datei für das Anhang-Werkzeug. */
    var filePicked: ((android.net.Uri) -> Unit)? = null
    val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> val cb = filePicked; filePicked = null; if (uri != null) cb?.invoke(uri) }
    /** V39 (Punkt 5): Dokumentscanner (Play-Dienste) und Ersatz-Kamera. */
    val scanLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res -> scan.onScanResult(res) }
    val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok -> scan.onPhoto(ok) }
    /** V39 (Konvertieren): neue Datei mit beliebigem Typ ([createMime] vor dem Start setzen). */
    var createMime = "application/octet-stream"
    private val createAny = registerForActivityResult(object : ActivityResultContracts.CreateDocument("*/*") {
        override fun createIntent(context: android.content.Context, input: String) = super.createIntent(context, input).setType(createMime)
    }) { uri -> val cb = anyCreated; anyCreated = null; if (uri != null) cb?.invoke(uri) }
    private var anyCreated: ((Uri) -> Unit)? = null
    fun createAnyDocument(name: String, mime: String, cb: (Uri) -> Unit) { createMime = mime; anyCreated = cb; createAny.launch(name) }
    /** V38: Mikrofon-Berechtigung für „Audio aufnehmen“. */
    var micGranted: ((Boolean) -> Unit)? = null
    val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> val cb = micGranted; micGranted = null; cb?.invoke(ok) }
    /** V38: Audioaufnahme (Leiste unten). */
    internal val recorder by lazy { AudioRecorderUi(this) }
    /** V49 (Punkt 14): Text per Spracheingabe. */
    internal val voice by lazy { VoiceTextUi(this) }
    /** V49 (Punkte 16, 18): Video aufnehmen, Audio und Video einfügen. */
    internal val mediaInsert by lazy { MediaInsert(this) }
    /** V49 (Punkt 17): Bildschirmaufnahme. */
    internal val screenRec by lazy { ScreenRecordUi(this) }
    /** V49 (Punkt 6): frei platzierte Werkzeuge. */
    internal val floating by lazy { FloatingTools(this) }
    var imagePicked: ((Uri) -> Unit)? = null
    val pickImages = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> val cb = imagesPicked; imagesPicked = null; if (l.isNotEmpty()) cb?.invoke(l) }
    var imagesPicked: ((List<Uri>) -> Unit)? = null
    val pickPdfs = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> val cb = pdfsPicked; pdfsPicked = null; if (l.isNotEmpty()) cb?.invoke(l) }
    var pdfsPicked: ((List<Uri>) -> Unit)? = null
    val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> val cb = folderPicked; folderPicked = null; if (uri != null) cb?.invoke(uri) }
    // V49 (Punkt 16): Video mit der Kamera-App aufnehmen
    val captureVideo = registerForActivityResult(ActivityResultContracts.CaptureVideo()) { ok -> mediaInsert.onVideo(ok) }
    // V49 (Punkt 17): Bildschirmaufnahme – Abfrage des Systems und Benachrichtigungen
    val screenCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res -> screenRec.onPermission(res.resultCode, res.data) }
    val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> screenRec.afterNotifyAsk() }
    var folderPicked: ((Uri) -> Unit)? = null

    val pickFont = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { fontPicked?.invoke(it) }; fontPicked = null }
    var fontPicked: ((Uri) -> Unit)? = null
    /** V16: Stil-Blatt wie Xodo. */
    val xodo by lazy { XodoSheet(this) }
    /** V17: Unterschriften- und Stempelseiten wie Xodo. */
    val fillSign by lazy { FillSignUi(this) }

    private var grantTarget: DocSession? = null
    private val grantWrite = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val s = grantTarget.also { grantTarget = null } ?: return@registerForActivityResult
        val uri = res.data?.data ?: return@registerForActivityResult
        lifecycleScope.launch {
            val picked = withContext(Dispatchers.IO) {
                DocSource.from(this@ReaderActivity, uri).takeIf { s.source.isSameDocument(it) }
            }
            if (s !in docs) return@launch
            if (picked == null) {
                MaterialAlertDialogBuilder(this@ReaderActivity).setTitle(tr("Datei nicht eindeutig zugeordnet"))
                    .setMessage(tr("Öffne die gewünschte PDF über „PDF öffnen“ oder speichere eine Kopie. Die Bearbeitungen bleiben in dieser Sitzung erhalten."))
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            DocSource.persist(this@ReaderActivity, uri)
            val previousUri = s.source.uri
            Sessions.remove(previousUri.toString())
            s.source.uri = picked.uri
            s.source.path = picked.path ?: s.source.path
            Sessions.put(s.source.uri.toString(), s)
            Recents.update(this@ReaderActivity, s.source, s.annotationCount, previousUri)
            persistTabs()
            s.save(force = true)
        }
    }

    fun requestWriteGrant(s: DocSession, intent: Intent) {
        grantTarget = s
        grantWrite.launch(intent)
    }
    private val askedWriteAccess = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        prefs = Prefs(this)
        open.pdfreader.ultimate.io.KiClient.attach(prefs.sp)   // V47: gemerktes Modell, übersprungener Anbieter
        styles = Styles(this)
        setContentView(R.layout.activity_reader)
        I18n.apply(findViewById<android.view.View>(android.R.id.content))
        readerRoot = findViewById(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(readerRoot) { _, insets ->
            applyReaderInsets(insets)
            insets
        }
        toolbar = findViewById(R.id.toolbar)
        reader = findViewById(R.id.reader)
        pages = findViewById(R.id.pages)
        pageChip = findViewById(R.id.pageChip)
        // V40 (Video 9): Seitenanzeige antippen → „Gehe zu Seite“ (wie Xodo)
        pageChip.setOnClickListener { if (pageChip.alpha > 0.3f && session != null) v40.gotoPageDialog() }
        loading = findViewById(R.id.loading)
        loadingText = findViewById(R.id.loadingText)
        findViewById<View>(R.id.prepCancel).setOnClickListener { session?.cancelReflow(); syncPrepBar() }
        tabs = findViewById(R.id.tabs)
        // V49 (Punkt 10): Namen an die Breite der Tableiste anpassen
        tabs.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or0, _ -> if (r - l != or0 - ol) tabs.post { fitTabLabels() } }
        toolBar = findViewById(R.id.toolBar)
        toolRow = findViewById(R.id.toolRow)
        toolRow2 = findViewById(R.id.toolRow2)
        toolScroll2 = findViewById(R.id.toolScroll2)
        toolEnd = findViewById(R.id.toolEnd)
        dock = ReaderToolDock(this, toolBar)
        dialogs = Dialogs(this)
        v4 = V4Dialogs(this)
        barReflow = ActionPopup(reader)
        barPage = ActionPopup(pages, iconActions = true)
        chrome = ReaderChrome(this)
        attach.init()
        chrome.setup()
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { chrome.onTopMenu(it.itemId) || onMenu(it.itemId) }
        applyPageTheme()

        lm = LinearLayoutManager(this)
        reader.layoutManager = lm
        reader.itemAnimator = null
        reader.setHasFixedSize(true)
        reader.setItemViewCacheSize(12)
        reader.adapter = adapter
        // V42: Bilder im Lesemodus
        adapter.images = readerImages
        reader.imageHit = { x, y -> readerImages.tap(x, y) }
        reader.addItemDecoration(adapter.Spacing(resources.displayMetrics.density))
        selection = Selection(reader, adapter, prefs, { session }, { refreshTransient() }, { dialogs.markSheet(it) }, { m ->
            readerNotice(reader, tr("Markierung gelöscht"), 4000) { setAction(tr("Rückgängig")) { session?.undo() } }
            DebugLog.i("Auswahl gelöscht: ${m.id.take(8)}")
        }, textChanged = { sp -> if (sp == null) barReflow.dismiss() else showTextBar(sp, false) })
        reader.addItemDecoration(selection)
        reader.host = this
        reader.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) { if (dy != 0) { updatePage(true); selection.onScrolled() } }
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && selection.textSpan != null) {
                    selection.clear()
                }
            }
        })
        pages.host = this
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    inlineText.active -> inlineText.commit()
                    inlineField.active -> inlineField.commit()
                    recorder.showing -> recorder.discard()
                    spoiler.isShowing -> spoiler.dismiss()
                    fullscreen -> setFullscreen(false)
                    pages.polygonActive -> pages.cancelPolygon()
                    selection.active -> { selection.clear(); barReflow.dismiss() }
                    pages.selShapeId != null || pages.selMarkId != null || pages.textSel != null || pages.multiIds.isNotEmpty() -> clearPageSelection()
                    findViewById<View>(R.id.searchBar).visibility == View.VISIBLE -> closeSearch()
                    activeTool != null -> selectHand()
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        setupSearch()
        setupTts()
        findViewById<View>(R.id.polyDone).setOnClickListener { pages.finishPolygon(); updatePolyBar() }
        findViewById<View>(R.id.polyCancel).setOnClickListener { pages.cancelPolygon(); updatePolyBar() }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) { (t.tag as? DocSession)?.let { if (it !== session) activate(it) } }
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {}
        })
        applyStyle(keepPosition = false)
        dock.update(toolBarVisible, fullscreen)
        buildToolRow()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val srcJson = intent.getStringExtra(EXTRA_SOURCE)
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        }
        DebugLog.i("Leser: action=${intent.action}, uri=$uri")
        if (srcJson == null && uri == null) {
            // V14/V18: Registerkarten-Kästchen auf dem Startbildschirm – gemerkte Registerkarten wieder anzeigen
            if (docs.isEmpty()) {
                val active = restoreTabs()
                val target = active?.let { a -> docs.firstOrNull { it.source.isSameDocument(a) } } ?: docs.lastOrNull()
                if (target != null) activate(target)
                else { Toast.makeText(this, tr("Keine PDF angegeben."), Toast.LENGTH_LONG).show(); finish(); return }
            }
            // V18: Kästchen der Startseite öffnet wie Xodo die Übersicht „Registerkarten“
            if (intent.getStringExtra(EXTRA_ACTION) == "tabs") { intent.removeExtra(EXTRA_ACTION); reader.post { if (::chrome.isInitialized && docs.isNotEmpty()) chrome.tabSwitcher() } }
            return
        }
        lifecycleScope.launch {
            val src = withContext(Dispatchers.IO) {
                if (srcJson != null) DocSource.fromJson(JSONObject(srcJson)) else { DocSource.persist(this@ReaderActivity, uri!!); DocSource.from(this@ReaderActivity, uri) }
            }
            // V18: nach „Zurück“ bleiben die übrigen Registerkarten erhalten (wie Xodo)
            if (docs.isEmpty()) restoreTabs()
            openDoc(src)
            intent.getStringExtra(EXTRA_ACTION)?.let { act -> intent.removeExtra(EXTRA_ACTION); if (session != null) reader.postDelayed({ runStartAction(act) }, 300) }
        }
    }

    /** V5: Startaktion aus dem Werkzeugkasten. */
    fun runStartAction(act: String) {
        DebugLog.i("Startaktion: $act")
        when (act) {
            "sign" -> { if (!pageMode) setPageMode(true); showToolbar("Ausfüllen und Unterschreiben"); selectTool(Tool.SIGNATURE); v4.openSignatureTool() }
            "organize" -> v4.org.open(edit = true)
            "extract" -> v4.org.extractDialog()
            "split" -> v4.org.splitDialog()
            "form" -> { if (!pageMode) setPageMode(true); menuAction(R.id.action_form_next) }
            "redact" -> { if (!pageMode) setPageMode(true); showToolbar("Redigieren") }
            "flatten" -> dialogs.flattenDialog()
            "labels" -> v4.labelsDialog()
            "outline" -> v4.org.outlineEditor()
            "print" -> menuAction(R.id.action_print)
            "export" -> dialogs.exportDialog()
            "attachments" -> session?.let { attach.exportDialog(it) }   // V33 (Punkt 3)
            "secure" -> secure.menu()   // V39 (Video 6)
            "metadata" -> MetadataUi(this).show()   // V45 (Punkt 1)
            "autooutline" -> v4.org.outlineEditor(auto = true)   // V46
            "ask" -> ki.openPanel()   // V46
            "summary" -> ki.summarizeAllDialog()   // V46
        }
    }

    fun openPdfPicker() = openPdf.launch(arrayOf("application/pdf", *open.pdfreader.ultimate.io.DjVu.MIME))

    // ------------------------------------------------------------------ Dokumente / Tabs

    /** V19 (wie Xodo): Eine geöffnete PDF beginnt immer mit der Hand – kein Werkzeug bleibt vom vorigen Dokument aktiv. */
    fun startWithHand() {
        if (activeTool == null && !pages.polygonActive) return
        activeTool = null
        pages.cancelPolygon()
        if (::chrome.isInitialized) { buildToolRow(); updateUi(); updatePolyBar() }
    }

    /** V30: zuletzt angezeigter Lesemodus-Hinweis (für Tests). */
    var lastReflowNote: String? = null
        private set

    /** V32: Hinweis zur DjVu-Umwandlung (unlesbare Seiten), wird nach dem Öffnen angezeigt. */
    private var djvuNote: String? = null

    /**
     * V32: DjVu → PDF-Fassung im App-Speicher (einmalig umgewandelt, danach wiederverwendet). null = Fehler (gemeldet).
     */
    private suspend fun djvuSource(src: DocSource): DocSource? {
        loading.visibility = View.VISIBLE
        loadingText.text = tr("DjVu-Datei wird geöffnet …")
        return try {
            val r = withContext(Dispatchers.IO) {
                open.pdfreader.ultimate.io.DjVu.convert(this@ReaderActivity, src) { done, total ->
                    runOnUiThread { loadingText.text = tr("DjVu wird einmalig in PDF umgewandelt … Seite {1} von {2}", done, total) }
                }
            }
            djvuNote = if (r.failed.isEmpty()) null else
                tr("DjVu: {1} Seite(n) nicht lesbar ({2}{3}) – Hinweisseite eingefügt.", r.failed.size, r.failed.take(8).joinToString(", ") { "S. ${it + 1}" }, if (r.failed.size > 8) " …" else "")
            DocSource(Uri.fromFile(r.pdf), r.pdf.path, r.pdf.name)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            DebugLog.e("DjVu öffnen fehlgeschlagen", e)
            loading.visibility = View.GONE
            val msg = if (e is OutOfMemoryError) tr("Zu wenig Arbeitsspeicher für diese DjVu-Datei.") else e.message ?: e.toString()
            MaterialAlertDialogBuilder(this).setTitle(tr("DjVu-Datei kann nicht geöffnet werden")).setMessage(msg)
                .setPositiveButton("OK") { _, _ -> if (docs.isEmpty()) finish() else if (session == null) activate(docs.last()) }
                .setOnCancelListener { if (docs.isEmpty()) finish() else if (session == null) activate(docs.last()) }.show()
            null
        }
    }

    suspend fun openDoc(source: DocSource) {
        startWithHand()
        // V32: DjVu-Dateien werden über ihre PDF-Fassung geöffnet
        val src = if (withContext(Dispatchers.IO) { open.pdfreader.ultimate.io.DjVu.isDjvu(this@ReaderActivity, source) }) djvuSource(source) ?: return else source
        docs.firstOrNull { it.source.isSameDocument(src) }?.let {
            if (it.opened) Recents.touch(this, it.source, it.marks.size + it.shapes.size)
            activate(it)
            return
        }
        loading.visibility = View.VISIBLE
        loadingText.text = tr("Datei wird geöffnet …")
        val s = Sessions.get(src.uri.toString()) ?: DocSession(this, src)
        if (!s.opened) {
            try {
                s.open { msg -> runOnUiThread { loadingText.text = msg } }
            } catch (e: DocSession.NeedPassword) {
                // V39 (Video 6): geschützte PDF – Passwort abfragen und erneut öffnen
                loading.visibility = View.GONE
                secure.askOpenPassword(src.name, e.wrong) { pw ->
                    if (pw == null) { if (docs.isEmpty()) finish() else if (session == null) activate(docs.last()) }
                    else { DocSession.knownPasswords[src.uri.toString()] = pw; lifecycleScope.launch { openDoc(src) } }
                }
                return
            } catch (e: Throwable) {
                // V30: auch Speichermangel (OutOfMemoryError) führt zu einer Meldung statt zum Absturz
                if (e is kotlinx.coroutines.CancellationException) throw e
                DebugLog.e("Öffnen fehlgeschlagen", e)
                loading.visibility = View.GONE
                val msg = if (e is OutOfMemoryError) tr("Zu wenig Arbeitsspeicher, um diese PDF zu öffnen.") else e.message ?: e.toString()
                MaterialAlertDialogBuilder(this).setTitle(tr("PDF kann nicht geöffnet werden")).setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> if (docs.isEmpty()) finish() else if (session == null) activate(docs.last()) }
                    .setOnCancelListener { if (docs.isEmpty()) finish() else if (session == null) activate(docs.last()) }.show()
                return
            }
        }
        Sessions.put(src.uri.toString(), s)
        docs.add(s)
        val tab = tabs.newTab().setText(src.baseName).setTag(s)
        tabs.addTab(tab, false)
        updateTabBar()
        Recents.touch(this, s.source, s.annotationCount)
        activate(s)
        tab.select()
        djvuNote?.let { n -> s.reflowNote = listOfNotNull(n, s.reflowNote).joinToString("\n"); djvuNote = null }
        showReflowNote(s)
        // V18: kein Hinweis „Kein Text gefunden“ mehr – PDFs ohne Textebene öffnen still in der Seitenansicht
        if (s.rd.length > 0 && prefs.readerNotices && !prefs.sp.getBoolean("hint_v3", false)) {
            prefs.sp.edit().putBoolean("hint_v3", true).apply()
            readerNotice(reader, tr("Werkzeuge: oben auf „Ansicht ▾“ tippen und eine Werkzeugleiste wählen"), 7000)
        }
    }

    // ------------------------------------------------------------------ V18: Registerkarten bleiben erhalten

    private var tabsLoaded = false
    private val lazyOpening = HashSet<DocSession>()

    /** Gemerkte Registerkarten als (noch nicht geöffnete) Tabs anlegen; liefert die zuletzt aktive Quelle. */
    private fun restoreTabs(): DocSource? {
        if (tabsLoaded) return null
        tabsLoaded = true
        val st = TabStore.load(this)
        for (src in st.sources) {
            if (docs.any { it.source.isSameDocument(src) }) continue
            val s = Sessions.get(src.uri.toString()) ?: DocSession(this, src)
            docs.add(s)
            tabs.addTab(tabs.newTab().setText(src.baseName).setTag(s), false)
        }
        if (st.sources.isNotEmpty()) DebugLog.i("Registerkarten wiederhergestellt: ${st.sources.size}")
        updateTabBar()
        return st.sources.firstOrNull { it.uri.toString() == st.active } ?: st.sources.lastOrNull()
    }

    /** Reihenfolge und aktive Registerkarte dauerhaft merken. */
    fun persistTabs() {
        tabsLoaded = true
        TabStore.save(this, docs.map { it.source }, session?.source)
    }

    /** Wiederhergestellte Registerkarte erst beim Anzeigen öffnen. */
    private fun openLazily(s: DocSession) {
        if (!lazyOpening.add(s)) return
        loading.visibility = View.VISIBLE
        loadingText.text = tr("Datei wird geöffnet …")
        lifecycleScope.launch {
            val ok = try {
                s.open { msg -> runOnUiThread { loadingText.text = msg } }; true
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                DebugLog.e("Registerkarte nicht lesbar: ${s.source.name}", e)
                // V30: Speichermangel nicht still übergehen
                if (e is OutOfMemoryError) Toast.makeText(this@ReaderActivity, tr("Zu wenig Arbeitsspeicher, um „{1}“ zu öffnen.", s.source.baseName), Toast.LENGTH_LONG).show()
                false
            } finally { lazyOpening.remove(s) }
            if (s !in docs || isFinishing) return@launch
            if (!ok && !s.opened && DocSession.knownPasswords[s.source.uri.toString()] == null && s.needsPassword) {
                // V39: geschützte PDF in einer wiederhergestellten Registerkarte – Passwort abfragen
                loading.visibility = View.GONE
                secure.askOpenPassword(s.source.name, false) { pw ->
                    if (pw == null) removeTab(s) else { DocSession.knownPasswords[s.source.uri.toString()] = pw; openLazily(s) }
                }
                return@launch
            }
            if (!ok) {
                loading.visibility = View.GONE
                // V23 (PDF 6): keine Meldung mehr – nicht lesbare Registerkarten werden still geschlossen
                DebugLog.i("Registerkarte geschlossen (nicht mehr lesbar): ${s.source.name}")
                removeTab(s)
                return@launch
            }
            Sessions.put(s.source.uri.toString(), s)
            Recents.touch(this@ReaderActivity, s.source, s.annotationCount)
            startWithHand()
            activate(s)
            showReflowNote(s)
        }
    }

    /** V30: einmaliger Hinweis, wenn der Lesemodus wegen Speichermangels fehlt oder lückenhaft ist. */
    private fun showReflowNote(s: DocSession) {
        val note = s.reflowNote ?: return
        s.reflowNote = null
        lastReflowNote = note
        Snackbar.make(reader, note, 8000).show()
    }

    fun activate(s: DocSession) {
        if (inlineText.active) inlineText.commit()
        if (inlineField.active) inlineField.commit()
        if (!s.opened) { openLazily(s); return }
        session?.let { saveViewState(it); if (it !== s) it.listener = null }
        // V46: Fragen-Leiste gehört zum bisherigen Dokument
        if (session !== s) ki.panel?.close()
        clearAllSelections()
        closeSearch()
        speaker?.stop()
        session = s
        s.listener = this
        s.onRestyled = { type, color, op -> rememberMarkStyle(type, color, op) }
        s.vocabPending = { m -> vocabMark(m, auto = true) }   // V27
        toolbar.title = null
        adapter.rd = s.rd
        adapter.articleStarts = s.rd.outline.filter { it.offset >= 0 }.map { s.rd.paraIndexAt(it.offset) }.toSet()
        adapter.setMarks(visibleMarks(s))
        adapter.notifyDataSetChanged()
        if (prefs.rememberLastPage) s.savedPosition?.let { (p, off) -> if (p in 0 until adapter.itemCount) lm.scrollToPositionWithOffset(p, off) }
        reader.post { updatePage(true) }
        loading.visibility = View.GONE
        pages.setDocument(s.pageBoxes, null)
        // V45 (Punkt 15): Bild-PDF ohne Text öffnet in der Seitenansicht (der Lesemodus hätte nichts zu zeigen)
        val mode = s.viewState.optString("mode", if ((s.reflowReady && s.rd.length == 0) || s.imageOnly) "page" else prefs.defaultView)
        if (s.imageOnly && !s.viewState.has("mode") && prefs.defaultView != "page") DebugLog.i("Bild-PDF ohne Text: Seitenansicht")
        pageMode = false
        setPageMode(mode == "page", initial = true)
        // V45 (Punkt 16): Lesemodus kleiner PDFs still im Hintergrund vorbereiten – die Seitenansicht wartet nicht darauf
        if (s.backgroundReflowWanted && !s.preparingReflow) { DebugLog.i("Lesemodus: Vorbereitung im Hintergrund"); s.prepareReflow(silent = true) }
        syncPrepBar()
        attach.afterOpen(s)
        for (i in 0 until tabs.tabCount) if (tabs.getTabAt(i)?.tag === s) tabs.getTabAt(i)?.select()
        updateUi()
        reader.post { updatePage(false) }
        if (prefs.fullscreenStart && !fullscreenStartDone) { fullscreenStartDone = true; reader.post { setFullscreen(true) } }
        persistTabs()
    }
    private var fullscreenStartDone = false

    fun closeDoc(s: DocSession, onClosed: () -> Unit = {}) {
        if (s !in docs || !closingTabs.add(s)) return
        saveViewState(s)
        val save = DocSession.scope.async { s.saveBeforeLeaving() }
        lifecycleScope.launch {
            val saved = try {
                var ok = save.await()
                while (ok && s.hasPending && prefs.writePdf) ok = s.saveBeforeLeaving()
                ok
            } finally { closingTabs.remove(s) }
            if (!saved) {
                if (!isFinishing) showCloseSaveError(s) { closeDoc(s, onClosed) }
                return@launch
            }
            if (s !in docs || isFinishing) return@launch
            removeTab(s)
            onClosed()
        }
    }

    private fun showCloseSaveError(s: DocSession, retry: () -> Unit) {
        val denied = s.state == DocSession.SaveState.NO_ACCESS
        MaterialAlertDialogBuilder(this).setTitle(tr("Tab bleibt geöffnet"))
            .setMessage(if (denied) tr("„{1}“ benötigt eine Schreibfreigabe, um die Änderungen in der PDF zu speichern.", s.source.name)
                else tr("„{1}“ konnte nicht vollständig gespeichert werden.", s.source.name) + (s.stateDetail?.let { "\n\n$it" } ?: ""))
            .setNegativeButton(tr("Weiter bearbeiten"), null)
            .setPositiveButton(if (denied) tr("Schreibzugriff") else tr("Erneut versuchen")) { _, _ ->
                if (denied) dialogs.writeAccessDialog(s) else retry()
            }.show()
    }

    private fun removeTab(s: DocSession) {
        val wasActive = session === s
        if (wasActive && inlineText.active) inlineText.commit()
        if (wasActive && inlineField.active) inlineField.commit()
        attach.sessionClosed(s)
        if (wasActive) { session = null; ki.panel?.close() }
        s.listener = null
        if (s.opened) Recents.update(this, s.source, s.annotationCount)
        docs.remove(s)
        for (i in 0 until tabs.tabCount) if (tabs.getTabAt(i)?.tag === s) { tabs.removeTabAt(i); break }
        updateTabBar()
        Sessions.remove(s.source.uri.toString())
        s.close(flush = false)
        persistTabs()
        if (docs.isEmpty()) finish() else if (wasActive && session == null) activate(docs.last())
    }

    private fun saveViewState(s: DocSession) {
        if (s !== session) return
        val pos = lm.findFirstVisibleItemPosition()
        if (pos >= 0) s.savedPosition = pos to (lm.findViewByPosition(pos)?.let { lm.getDecoratedTop(it) } ?: 0)
        s.viewState.put("mode", if (pageMode) "page" else "reflow")
        if (pageMode) s.viewState.put("pv", JSONArray(pages.state().toList()))
        s.viewState.put("cfg", cfgJson(pages.cfg))
        s.persistSidecarAsync()
    }

    // ------------------------------------------------------------------ Ansicht: Lesemodus / Seiten

    fun cfgJson(c: PageView.Cfg) = JSONObject().put("spread", c.spread).put("cont", c.continuous).put("hor", c.horizontal).put("rtl", c.rtl).put("fit", c.fit).put("keep", c.keepZoom)

    fun cfgFrom(o: JSONObject?): PageView.Cfg {
        val sp = prefs.sp
        val d = PageView.Cfg(sp.getInt("pv_spread", 1), sp.getBoolean("pv_cont", true), sp.getBoolean("pv_hor", false), sp.getBoolean("pv_rtl", false), sp.getInt("pv_fit", 0), sp.getBoolean("pv_keep", false))
        if (o == null) return d
        return PageView.Cfg(o.optInt("spread", d.spread), o.optBoolean("cont", d.continuous), o.optBoolean("hor", d.horizontal), o.optBoolean("rtl", d.rtl), o.optInt("fit", d.fit), o.optBoolean("keep", d.keepZoom))
    }

    fun applyCfg(c: PageView.Cfg) {
        pages.cfg = c
        prefs.sp.edit().putInt("pv_spread", c.spread).putBoolean("pv_cont", c.continuous).putBoolean("pv_hor", c.horizontal)
            .putBoolean("pv_rtl", c.rtl).putInt("pv_fit", c.fit).putBoolean("pv_keep", c.keepZoom).apply()
        session?.viewState?.put("cfg", cfgJson(c))
        updatePage(false)
    }

    fun setPageMode(on: Boolean, initial: Boolean = false, targetOffset: Int? = null) {
        val s = session ?: return
        // V33: ausdrücklich Seitenansicht gewählt → nach der Vorbereitung nicht mehr in den Lesemodus wechseln
        if (on && !initial) readingWhenReady = null
        // V33 (Punkt 4): Lesemodus erst jetzt vorbereiten – solange in der Seitenansicht bleiben, danach umschalten
        if (!on && !s.reflowReady) {
            readingWhenReady = s
            needReflow { if (session === s && pageMode && readingWhenReady === s) { readingWhenReady = null; setPageMode(false, targetOffset = targetOffset) } }
            if (initial) setPageMode(true, initial = true)
            return
        }
        if (on == pageMode && !initial) return
        val offset = targetOffset ?: if (initial) null else {
            val id = if (pageMode) pages.selMarkId else selection.selectedId
            val mark = s.marks.firstOrNull { it.id == id }
            mark?.spans?.firstOrNull { s.rd.pageAt(it.start) == currentPage() }?.start ?: mark?.start
        }
        val page = offset?.let(s.rd::pageAt) ?: currentPage()
        fun positionPage(saved: IntArray?) {
            if (initial && saved != null) pages.restore(saved)
            else if (offset != null) scrollToOffset(offset)
            else pages.goToPage(page)
        }
        clearAllSelections()
        pageMode = on
        reader.visibility = if (on) View.GONE else View.VISIBLE
        pages.visibility = if (on) View.VISIBLE else View.GONE
        s.viewState.put("mode", if (on) "page" else "reflow")
        if (on) {
            pages.cfg = cfgFrom(s.viewState.optJSONObject("cfg"))
            pages.invalidateMarks()
            val st = if (initial && !prefs.rememberLastPage) null else s.viewState.optJSONArray("pv")?.let { a -> IntArray(a.length()) { a.getInt(it) } }
            if (s.renderFile == null || pages.queue.rasterizer == null) {
                loading.visibility = View.VISIBLE; loadingText.text = tr("Seiten werden vorbereitet …")
                lifecycleScope.launch {
                    val f = s.renderFile ?: s.buildRenderCopy()
                    loading.visibility = View.GONE
                    if (session !== s) return@launch
                    if (f == null) { Snackbar.make(pages, tr("Seitenansicht nicht verfügbar."), 4000).show(); return@launch }
                    val r = try { RasterizerFactory.create(f) } catch (e: Exception) { DebugLog.e("Renderer", e); null }
                    pages.setRasterizer(r)
                    if (pageMode) {
                        positionPage(st)
                        if (selectedRedactions.isNotEmpty()) showShapeBar()
                    }
                }
            } else positionPage(st)
        } else {
            if (offset != null) scrollToOffset(offset)
            else if (!initial) {
                val pi = s.rd.paras.indexOfFirst { it.page >= page }.coerceAtLeast(0)
                lm.scrollToPositionWithOffset(pi, 0)
            }
            if (activeTool?.pageOnly == true) activeTool = null
        }
        buildToolRow()
        updateUi()
        (if (on) pages else reader).postDelayed({ updatePage(true) }, 200)
        DebugLog.i("Ansicht: ${if (on) "Seiten" else "Lesemodus"}")
    }

    fun rebuildRenderCopy() {
        val s = session ?: return
        lifecycleScope.launch {
            val f = s.buildRenderCopy() ?: return@launch
            pages.setRasterizer(try { RasterizerFactory.create(f) } catch (_: Exception) { null })
        }
    }

    private fun visibleMarks(s: DocSession): List<Mark> {
        val filter = s.annotationFilter
        return s.marks.filter { filter.inDocument(it.type.label(), it.color) }
    }

    internal fun applyAnnotationFilter() {
        val s = session ?: return
        clearAllSelections()
        adapter.setMarks(visibleMarks(s))
        adapter.notifyDataSetChanged()
        pages.invalidateMarks()
        pages.invalidate()
    }

    fun applyStyle(keepPosition: Boolean) {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val d = resources.displayMetrics.density
        adapter.style = ReaderStyle.of(prefs.theme, night, prefs.textSizeSp, prefs.lineSpacing, prefs.fontFamily == "serif", (prefs.marginDp * d).toInt(), prefs.justify)
        readerImages.configure(prefs.readerImages, ReaderImages.Size.of(prefs.readerImageSize), prefs.readerImagePercent)
        reader.setBackgroundColor(adapter.style.background)
        ShapeDraw.smoothInk = prefs.inkSmoothing
        if (prefs.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        session?.let { adapter.setMarks(visibleMarks(it)) }
        if (keepPosition) {
            val pos = lm.findFirstVisibleItemPosition()
            val v = lm.findViewByPosition(pos)
            val off = v?.let { lm.getDecoratedTop(it) } ?: 0
            adapter.notifyDataSetChanged()
            reader.invalidateItemDecorations()
            if (pos >= 0) lm.scrollToPositionWithOffset(pos, off)
            reader.post { selection.onScrolled() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyStyle(keepPosition = true)
    }

    fun refreshTransient() {
        for (i in 0 until reader.childCount) {
            val tv = reader.getChildAt(i) as? MarkTextView ?: continue
            adapter.applyTransient(tv, tv.paraStart, tv.paraStart + tv.text.length)
        }
    }

    fun currentPage(): Int {
        val s = session ?: return 0
        return if (pageMode) pages.currentPage else s.rd.paras.getOrNull(lm.findFirstVisibleItemPosition())?.page ?: 0
    }

    private fun updatePage(showChip: Boolean) {
        val s = session ?: return
        val page = currentPage() + 1
        if (page != lastPage) { lastPage = page; updateSubtitle(); attach.onPage(s, page - 1) }
        chrome.updateScrollThumb(showChip)
        if (showChip) {
            pageChip.text = "$page / ${s.rd.pageCount}"
            pageChip.animate().cancel(); pageChip.alpha = 1f
        }
    }

    fun updateSubtitle() {
        val s = session ?: return
        val st = when (s.state) {
            DocSession.SaveState.SAVED -> " ✓"
            DocSession.SaveState.PENDING, DocSession.SaveState.SAVING -> " ●"
            DocSession.SaveState.APP_ONLY -> tr(" · nur App")
            DocSession.SaveState.NO_ACCESS -> tr(" · ⚠ kein Schreibrecht")
            DocSession.SaveState.FAILED -> tr(" · ⚠ nicht gespeichert")
        }
        val n = s.annotationCount
        status = tr("Seite {1} von {2} · {3} {4}{5}", max(lastPage, 1), s.rd.pageCount, n, if (n == 1) tr("Anmerkung") else tr("Anmerkungen"), st)
        if (::chrome.isInitialized) chrome.refresh()
    }

    /** V5: Status (Seite, Anmerkungen, Speicherstand) – steht im „⋮“-Blatt unter dem Dateinamen. */
    private var status = ""
    fun statusLine(): String { updateSubtitle(); return status }

    val toolBarVisible get() = prefs.sp.getBoolean("toolbar_visible", false)

    /** V5: Werkzeugleiste wählen (null = „Ansicht“, keine Werkzeugleiste). */
    fun showToolbar(name: String?) {
        if (name == null) { activeTool = null; handSelected = false }
        else prefs.toolbarName = name
        // V37: In der Leiste „Erklärung“ wird kein Werkzeug gewählt – ein aktives Werkzeug endet
        if (name == Toolbars.EXPLAIN) {
            if (inlineText.active) inlineText.commit()
        if (inlineField.active) inlineField.commit()
            if (activeTool != null) { activeTool = null; handSelected = true; pages.cancelPolygon(); clearAllSelections() }
            readerNotice(if (pageMode) pages else reader, tr("Erklärung: Symbol antippen – zeigt Funktion und Einstellungen des Werkzeugs"), 3500)
        }
        prefs.sp.edit().putBoolean("toolbar_visible", name != null).apply()
        buildToolRow(); updateUi()
        dock.update(toolBarVisible, fullscreen)
        // V35: Leiste nur mit Werkzeugen der Seitenansicht im Lesemodus – erklären statt leer wirken
        val bar = name?.let { Toolbars.byName(this, it) }
        if (bar != null && !pageMode && bar.tools.isNotEmpty() && bar.tools.all { it.pageOnly })
            Snackbar.make(reader, tr("„{1}“: Werkzeuge der Seitenansicht – Antippen wechselt dorthin.", tr(bar.name)), 3500).show()
    }

    /** V5: Menübefehl ausführen (aus dem „⋮“-Blatt, Tastatur oder Tests). */
    fun menuAction(id: Int): Boolean = chrome.onTopMenu(id) || onMenu(id)

    fun updateTabBar() {
        tabs.visibility = if (docs.size > 1 && prefs.sp.getBoolean("show_tab_bar", false)) View.VISIBLE else View.GONE
        if (::chrome.isInitialized) chrome.updateTabs()
        tabs.post { fitTabLabels() }
    }

    /**
     * V49 (Punkt 10): Dateinamen in der Tableiste nie mit Endung; reicht der Platz nicht, werden die Namen gekürzt –
     * bis auf die ersten 6 Zeichen, nicht weiter (dann lässt sich die Leiste wie bisher seitlich schieben).
     */
    fun fitTabLabels() {
        if (!::tabs.isInitialized || tabs.tabCount == 0) return
        val names = (0 until tabs.tabCount).map { i -> (tabs.getTabAt(i)?.tag as? DocSession)?.source?.name?.let { TabLabels.stem(it) } ?: tabs.getTabAt(i)?.text?.toString().orEmpty() }
        val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f * resources.displayMetrics.scaledDensity; typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        val n = TabLabels.fit(names, (tabs.width - 4 * resources.displayMetrics.density).toInt(), (20 * resources.displayMetrics.density).toInt()) { paint.measureText(it) }
        for ((i, nm) in names.withIndex()) tabs.getTabAt(i)?.let { t ->
            val lab = TabLabels.cut(nm, n)
            if (t.text?.toString() != lab) t.text = lab
            t.contentDescription = nm
        }
    }

    fun selectTab(s: DocSession) { for (i in 0 until tabs.tabCount) if (tabs.getTabAt(i)?.tag === s) tabs.getTabAt(i)?.select() }

    /** Reihenfolge der Tabs nach Umsortieren in der Übersicht. */
    fun rebuildTabs() {
        val cur = session
        tabs.removeAllTabs()
        for (d in docs) tabs.addTab(tabs.newTab().setText(d.source.baseName).setTag(d), false)
        cur?.let { selectTab(it) }
        persistTabs()
        tabs.post { fitTabLabels() }
    }

    /** V5: Farbmodus der Seitenansicht aus der Einstellung „Hintergrund“. */
    fun applyPageTheme() {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        pages.pageTheme = when (val t = prefs.theme) { "system" -> if (night && prefs.sp.getBoolean("page_dark_system", false)) "dark" else "light"; else -> t }
    }

    fun updateUi() {
        val s = session
        if (!::chrome.isInitialized) return
        chrome.updateScrollThumb()
        val m = chrome.menu
        m.findItem(R.id.action_redo)?.isEnabled = s?.canRedo == true
        m.findItem(R.id.action_pen)?.isChecked = prefs.penAuto
        // V48: Modul „PDF an KI-Apps senden“
        for (id in intArrayOf(R.id.action_share_gpt, R.id.action_share_gpt_plain, R.id.action_ai_copy)) m.findItem(id)?.isVisible = Modules.aiShare
        m.findItem(R.id.action_paste)?.isVisible = clipboardShape != null && pageMode
        m.findItem(R.id.action_layers)?.isVisible = (s?.layers?.isNotEmpty() == true)
        m.findItem(R.id.action_undo_struct)?.let { it.isVisible = s?.structUndoLabel != null; it.title = tr("Rückgängig: {1}", s?.structUndoLabel ?: "") }
        m.findItem(R.id.action_redact_apply)?.isEnabled = s?.shapes?.any { it.kind == ShapeKind.REDACT } == true
        m.findItem(R.id.action_flatten_forms)?.isEnabled = s?.fields?.isNotEmpty() == true
        m.findItem(R.id.action_form_next)?.isEnabled = s?.fields?.any { it.fillable } == true
        undoBtn?.setImageDrawable(LineIcon(this, Ic.UNDO, if (s?.canUndoAny == true) Xo.TEXT else Xo.DIM))
        undoBtn?.let { b -> val l = s?.undoAnyLabel; b.contentDescription = tr("Rückgängig"); b.tooltipText = if (l != null) tr("Rückgängig: {1}", l) else tr("Rückgängig") }
        updateSubtitle()
        updatePolyBar()
    }

    fun toolOrNull(n: String) = try { Tool.valueOf(n) } catch (_: Exception) { null }
    private fun textTool(t: MarkType) = when (t) { MarkType.UNDERLINE -> Tool.UNDERLINE; MarkType.STRIKEOUT -> Tool.STRIKEOUT; MarkType.SQUIGGLY -> Tool.SQUIGGLY
        else -> when (prefs.textToolKind) { "vocab" -> Tool.VOCAB; "original" -> Tool.ORIGINAL; "expression" -> Tool.EXPRESSION; else -> Tool.HIGHLIGHT } }

    /** V17 (Xodo): Beim Setzen von Polygon-, Wolken- und Polylinienpunkten ersetzt „FERTIG | ↶ ↷“ die Werkzeugleiste. */
    private var polyRow: LinearLayout? = null
    private var polyUndoBtn: android.widget.ImageView? = null
    private var polyRedoBtn: android.widget.ImageView? = null

    override fun onPolyChanged() = updatePolyBar()
    /** V33: Text in der Seitenansicht gebraucht (Auswahl, Textwerkzeug), Lesemodus aber noch nicht vorbereitet. */
    override fun onNeedText() {
        val s = session ?: return
        if (s.preparingReflow) return
        needReflow { if (session === s) Snackbar.make(pages, tr("Text erkannt – jetzt lässt er sich auswählen und markieren."), 3000).show() }
    }

    fun updatePolyBar() {
        val active = pageMode && (activeTool?.isPoly == true || pages.polygonActive)
        val bar = findViewById<LinearLayout>(R.id.toolBar)
        val xodoRow = active && pages.polyPoints > 0 && !dock.vertical && bar.visibility == View.VISIBLE
        findViewById<View>(R.id.polyBar).visibility = if (active && !xodoRow && dock.vertical) View.VISIBLE else View.GONE
        var row = polyRow
        if (row == null) {
            if (!xodoRow) return
            val d = resources.displayMetrics.density
            row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setBackgroundColor(Xo.BG)
                addView(Xo.text(this@ReaderActivity, tr("FERTIG"), 16f, Xo.TEXT).apply {
                    setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt()); background = Xo.ripple(this@ReaderActivity, radiusDp = 6f)
                    contentDescription = tr("Fertig"); setOnClickListener { pages.finishPolygon(); updatePolyBar() }
                })
                addView(View(this@ReaderActivity), LinearLayout.LayoutParams(0, 1, 1f))
                addView(View(this@ReaderActivity).apply { setBackgroundColor(Xo.SEL) }, LinearLayout.LayoutParams((1 * d).toInt(), (28 * d).toInt()))
                polyUndoBtn = Xo.iconButton(this@ReaderActivity, LineIcon(this@ReaderActivity, Ic.UNDO, Xo.TEXT), tr("Punkt zurücknehmen"), 44f) { pages.polyUndo() }
                polyRedoBtn = Xo.iconButton(this@ReaderActivity, LineIcon(this@ReaderActivity, Ic.REDO, Xo.TEXT), tr("Punkt wiederherstellen"), 44f) { pages.polyRedoPoint() }
                addView(polyUndoBtn); addView(polyRedoBtn)
            }
            polyRow = row
            bar.addView(row, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (44 * resources.displayMetrics.density).toInt()))
        }
        row.visibility = if (xodoRow) View.VISIBLE else View.GONE
        bar.getChildAt(1)?.visibility = if (xodoRow) View.GONE else View.VISIBLE
        polyUndoBtn?.setImageDrawable(LineIcon(this, Ic.UNDO, if (pages.polyPoints > 0) Xo.TEXT else Xo.DIM))
        polyRedoBtn?.setImageDrawable(LineIcon(this, Ic.REDO, if (pages.canPolyRedo) Xo.TEXT else Xo.DIM))
    }

    // ------------------------------------------------------------------ Werkzeugleiste

    fun buildToolRow() {
        toolRow.removeAllViews(); toolRow2.removeAllViews(); toolEnd.removeAllViews()
        dock.verticalRow.removeAllViews(); dock.verticalEnd.removeAllViews()
        val row1 = if (dock.vertical) dock.verticalRow else toolRow
        val endRow = if (dock.vertical) dock.verticalEnd else toolEnd
        val d = resources.displayMetrics.density
        val tint = Xo.TEXT
        val bar = Toolbars.byName(this, prefs.toolbarName)
        val available = if (pageMode && Tool.MULTI !in bar.tools && bar.name in listOf("Favoriten", "Annotieren"))
            bar.tools.toMutableList().apply { add(minOf(3, size), Tool.MULTI) } else bar.tools
        // V35: Werkzeuge der Seitenansicht im Lesemodus nicht mehr ausblenden (sonst wirkten Leisten wie „Einfügen“ oder
        // „Formular vorbereiten“ leer und neu hinzugefügte Werkzeuge schienen zu fehlen) – sie erscheinen abgeblendet,
        // Antippen wechselt in die Seitenansicht und wählt das Werkzeug
        // V49 (Punkt 6): frei platzierte Werkzeuge fehlen in der Leiste
        val tools = available.filter { it != Tool.SELECT && !floating.has(it) }
        val two = prefs.toolbarRows == 2 && !dock.vertical
        toolScroll2.visibility = if (two) View.VISIBLE else View.GONE
        val penTool = if (pageMode) toolOrNull(prefs.defaultPenTool) else textTool(prefs.toolType)
        // V36: Knöpfe erst sammeln, damit die Reihenfolge umgekehrt werden kann (Einstellung „Reihenfolge umkehren“)
        val rev = prefs.toolbarReversed
        val pending = LinkedHashMap<LinearLayout, MutableList<Pair<View, LinearLayout.LayoutParams?>>>()
        fun put(row: LinearLayout, v: View, lp: LinearLayout.LayoutParams?) { pending.getOrPut(row) { mutableListOf() }.add(v to lp) }
        fun add(row: LinearLayout, icon: android.graphics.drawable.Drawable, desc: String, active: Boolean, pen: Boolean, click: () -> Unit, long: (() -> Unit)? = null, dim: Boolean = false): ImageButton {
            val b = ImageButton(this)
            if (dim) b.alpha = 0.4f
            b.setImageDrawable(icon)
            b.contentDescription = desc
            // V5: aktives Werkzeug hellgrau hinterlegt, Werkzeug des Stifts mit Cyan-Strich darunter (Vorlage)
            b.background = android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.GradientDrawable().apply { cornerRadius = 8 * d; setColor(if (active) Xo.SEL else android.graphics.Color.TRANSPARENT) },
                android.graphics.drawable.GradientDrawable().apply { setColor(if (pen && !active) Xo.ACCENT else android.graphics.Color.TRANSPARENT); cornerRadius = 2 * d },
            )).apply { setLayerInset(1, (14 * d).toInt(), (35 * d).toInt(), (14 * d).toInt(), (2 * d).toInt()) }
            b.setOnClickListener { click() }
            b.setOnLongClickListener { long?.invoke(); long != null }
            b.tooltipText = desc
            put(row, b, LinearLayout.LayoutParams((42 * d).toInt(), (40 * d).toInt()).apply { marginEnd = (2 * d).toInt() })
            return b
        }
        add(row1, LineIcon(this, Ic.HAND, tint), tr("Blättern/Auswählen (kein Werkzeug)"), activeTool == null, false, ::selectHand)
        val split = if (two) (tools.size + 1) / 2 else tools.size
        // V37: Leiste „Erklärung“ – Symbole öffnen nur die Erklärung, kein Werkzeug, kein Bearbeiten
        val explain = bar.name == Toolbars.EXPLAIN
        if (explain) {
            add(row1, ToolHelp.infoIcon(this), tr("Alle Werkzeuge im Überblick"), false, false, { ToolHelp.overview(this) })
            for ((i, t) in tools.withIndex()) add(if (i < split) row1 else toolRow2, ToolGlyph(t, styles.get(t).color, tint, this),
                tr("{1} – Erklärung", t.label), false, false, { ToolHelp.show(this, t) }, { ToolHelp.show(this, t) })
        }
        else {
          // V38 (Videos 3 und 5): Leiste „Redigieren“ beginnt wie Xodo mit ANWENDEN (alle Vormerkungen endgültig schwärzen)
          if (bar.name == "Redigieren") {
            val ap = android.widget.TextView(this).apply {
                text = tr("ANWENDEN"); textSize = 13.5f; setTextColor(Xo.TEXT); typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER; setPadding((8 * d).toInt(), 0, (8 * d).toInt(), 0)
                background = Xo.ripple(this@ReaderActivity, radiusDp = 6f); contentDescription = tr("Schwärzungen anwenden"); tooltipText = tr("Alle vorgemerkten Schwärzungen anwenden")
                alpha = if (session?.shapes?.any { it.kind == ShapeKind.REDACT } == true) 1f else 0.5f
                setOnClickListener { v4.redactApplyDialog() }
            }
            put(row1, ap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (40 * d).toInt()).apply { marginEnd = (2 * d).toInt() })
          }
          for ((i, t) in tools.withIndex()) {
            val row = if (i < split) row1 else toolRow2
            val pageOnlyHere = !pageMode && t.pageOnly
            add(row, ToolGlyph(t, styles.get(t).color, tint, this), if (pageOnlyHere) tr("{1} (Seitenansicht)", t.label) else t.label, activeTool == t, t == penTool, {
                // V49 (Punkt 6): dreimal schnell antippen löst das Werkzeug heraus (frei platzieren)
                if (floating.countTap(t)) floating.detach(t)
                else if (t.isAction) floating.delayedAction { runAction(t) } else if (activeTool == t) selectHand() else selectTool(t, announce = true)
            }, if (dialogs.hasToolStyle(t)) ({ dialogs.styleSheet(t) }) else null, dim = pageOnlyHere)
          }
        }
        // V18 (Xodo): am Ende der Werkzeuge „Werkzeugleiste bearbeiten“ (Reihenfolge; Favoriten: Werkzeuge hinzufügen)
        // V35: immer – auch bei einer leeren Leiste muss man Werkzeuge hinzufügen können
        if (!explain) add(if (two && tools.isNotEmpty()) toolRow2 else row1, LineIcon(this, Ic.SLIDERS, Xo.ACCENT), tr("Werkzeugleiste bearbeiten"), false, false,
            { v4.editToolbar(Toolbars.byName(this, prefs.toolbarName)) })
        val s = session
        undoBtn = add(endRow, LineIcon(this, Ic.UNDO, if (s?.canUndoAny == true) tint else Xo.DIM), tr("Rückgängig"), false, false, { undoAny() }, { session?.redo() })
        add(endRow, LineIcon(this, Ic.GEAR, tint), tr("Markiermodus und Stift-Einstellungen"), false, false, { dialogs.toolSheet() })
        put(endRow, dock.grip(), null)
        for ((row, views) in pending) for ((v, lp) in if (rev) views.asReversed() else views) if (lp != null) row.addView(v, lp) else row.addView(v)
        arrangeToolBar(rev, bar.name)
        if (::chrome.isInitialized) chrome.updateToolOptions()
        floating.refresh()
    }

    private var undoBtn: ImageButton? = null

    /** V38: Werkzeuge mit Dialog statt Dauerwerkzeug. */
    fun runAction(t: Tool) {
        if (inlineText.active) inlineText.commit()
        if (inlineField.active) inlineField.commit()
        when (t) {
            Tool.REDACT_PAGE -> v4.pageRedactDialog()
            Tool.REDACT_SEARCH -> RedactSearch(this).show()
            // V39
            Tool.CAMERA -> scan.start()
            Tool.FIELD_DETECT -> fieldDetect.run()
            Tool.TO_WORD, Tool.TO_PPT, Tool.TO_EXCEL, Tool.TO_JPG, Tool.TO_PNG, Tool.TO_PDFA, Tool.TO_HTML -> convert.open(t)
            // V49 (Punkt 17)
            Tool.SCREEN_REC -> screenRec.toggle()
            else -> {}
        }
    }

    /**
     * V38 (Video 1): gemeinsamer Rückgängig-Pfeil – macht den jüngsten Schritt rückgängig, ob Anmerkung oder Umbau
     * (Formularfeld anlegen, Seiten, Gliederung, Schwärzen). Bisher ging Letzteres nur über ⋮ › „Rückgängig: …“.
     */
    fun undoAny() {
        val s = session ?: return
        if (s.newestIsStructure) v4.undoStructure() else s.undo()
    }
    private var arranged: Pair<Boolean, String>? = null

    /** V36: Leiste spiegeln – Endknöpfe (Griff, Zahnrad, Rückgängig) links, Werkzeuge rechtsbündig mit der Hand ganz rechts. */
    private fun arrangeToolBar(rev: Boolean, barName: String) {
        val scroll = toolRow.parent as? android.widget.HorizontalScrollView ?: return
        val line = scroll.parent as? LinearLayout ?: return
        if (line.getChildAt(0) !== (if (rev) toolEnd else scroll)) {
            val parts = (0 until line.childCount).map { line.getChildAt(it) }
            line.removeAllViews()
            parts.asReversed().forEach { line.addView(it) }
        }
        val again = arranged != (rev to barName)
        arranged = rev to barName
        for ((sv, row) in listOf(scroll to toolRow, (toolScroll2 as? android.widget.HorizontalScrollView) to toolRow2)) {
            sv ?: continue
            sv.isFillViewport = rev
            row.gravity = android.view.Gravity.CENTER_VERTICAL or (if (rev) android.view.Gravity.END else android.view.Gravity.START)
            if (again) sv.post { sv.scrollTo(if (rev) maxOf(0, row.width - sv.width) else 0, 0) }
        }
        dock.arrange(rev, again)
    }

    fun selectHand() {
        if (inlineText.active) inlineText.commit()
        if (inlineField.active) inlineField.commit()
        activeTool = null
        handSelected = true
        pages.cancelPolygon()
        clearAllSelections()
        buildToolRow()
        updateUi()
    }

    /** Werkzeug wählen – bleibt (auch für den Stift) bis zur nächsten Änderung erhalten. */
    fun selectTool(t: Tool, announce: Boolean = false) {
        if (inlineText.active) inlineText.commit()
        if (inlineField.active) inlineField.commit()
        // V38: Seitenredaktion und Schwärzung durch Suche öffnen sofort ihren Dialog
        if (t.isAction) { runAction(t); return }
        if (t.pageOnly) readingWhenReady = null   // V33: wer jetzt in der Seitenansicht arbeitet, bleibt dort
        if (t.pageOnly && !pageMode) setPageMode(true)
        if (activeTool != t) clearAllSelections()
        activeTool = t
        handSelected = false
        if (t.isText) syncTextTool(t) else if (prefs.penToolLast && !t.isFunc && !t.isSnapshot) prefs.defaultPenTool = t.name
        buildToolRow(); updateUi(); updatePolyBar()
        if (announce) readerNotice(if (pageMode) pages else reader, when (t) {
            Tool.IMAGE -> tr("Bild: Stelle antippen oder Rahmen aufziehen")
            Tool.STAMP -> tr("Stempel: Stelle antippen oder Rahmen aufziehen")
            Tool.SIGNATURE -> tr("Unterschrift: Stelle antippen oder Rahmen aufziehen")
            Tool.SIGFIELD -> tr("Unterschriftsfeld: Rahmen aufziehen")
            Tool.SMART_PEN -> tr("Intelligenter Stift: über Text → Textmarkierung, sonst Freihand")
            Tool.CALLOUT -> tr("Legende: von der Pfeilspitze zum Textkasten ziehen oder antippen")
            Tool.FIELD_LIST -> tr("{1}: Rahmen aufziehen oder Stelle antippen", t.label)
            Tool.FIELD_CHECK, Tool.FIELD_RADIO -> tr("{1}: Stelle antippen", t.label)
            Tool.MEASURE_DIST -> tr("Distanz: Linie ziehen (Maßstab {1})", open.pdfreader.ultimate.core.Measure.scaleText(prefs.measureUnit, prefs.measureScale))
            Tool.MEASURE_PERIM, Tool.MEASURE_AREA -> tr("{1}: Punkte antippen, Doppeltippen beendet", t.label)
            Tool.REDACT -> tr("Schwärzen: Text überstreichen, dann Redigieren wählen")
            Tool.VOCAB -> tr("Vokabel-Textmarker (V): Anmerkung = Grundform als Vokabel")
            Tool.ORIGINAL -> tr("Original-Textmarker (O): Anmerkung = markierter Text 1 zu 1")
            Tool.EXPRESSION -> tr("Ausdruck-Textmarker (A): Anmerkung = markierter Text 1 zu 1")
            Tool.TEXT -> if (prefs.textInline) tr("Text einfügen: Stelle antippen und direkt schreiben (Karte über ↖)") else tr("Text einfügen: Stelle antippen")
            Tool.TEXT_INLINE -> tr("Text direkt einfügen: Stelle antippen und lostippen – woanders tippen speichert")
            Tool.SPOILER -> tr("Spoiler: Kästchen aufziehen, dann Lösung eingeben")
            Tool.REDACT_AREA -> tr("Bereichsredaktion: Rechteck aufziehen – ANWENDEN schwärzt endgültig")
            Tool.LINK -> tr("Link: Rechteck aufziehen, dann Website oder Seite wählen")
            Tool.ATTACH -> tr("Anhang: Stelle antippen und Datei wählen")
            Tool.SOUND -> tr("Audio aufnehmen: Stelle antippen")
            Tool.TEXT_VOICE, Tool.TEXT_INLINE_VOICE -> tr("{1}: Stelle antippen und sprechen", t.label)
            Tool.VIDEO_REC -> tr("Video aufnehmen: Stelle antippen")
            Tool.AUDIO_FILE -> tr("Audio: Stelle antippen und Datei wählen")
            Tool.VIDEO_FILE -> tr("Video: Stelle antippen und Datei wählen")
            Tool.SNAPSHOT, Tool.SNAPSHOT_PNG, Tool.SNAPSHOT_PDF -> tr("{1}: Rahmen aufziehen", t.label)
            Tool.AUDIO_BTN -> tr("Audio-Button: Stelle antippen oder Rahmen aufziehen, dann Audio wählen")
            Tool.FIELD_TEXT -> tr("Textfeld: Rahmen aufziehen oder Stelle antippen – Feld antippen zum Bearbeiten")
            else -> tr("{1} aktiv – nochmals antippen zum Abwählen", t.label)
        }, 2200)
    }

    private fun toolbarMenu(anchor: View) {
        val pm = androidx.appcompat.widget.PopupMenu(this, anchor)
        val all = Toolbars.all(this)
        all.forEachIndexed { i, t -> pm.menu.add(0, i, i, (if (t.name == prefs.toolbarName) "✓ " else "") + tr(t.name) + " (${t.tools.size})") }
        pm.menu.add(1, 1000, 1000, if (prefs.toolbarRows == 2) tr("Einzeilig anzeigen") else tr("Zweizeilig anzeigen"))
        pm.menu.add(1, 1001, 1001, tr("Werkzeugleisten anpassen …"))
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1000 -> prefs.toolbarRows = if (prefs.toolbarRows == 2) 1 else 2
                1001 -> v4.toolbarEditor()
                else -> prefs.toolbarName = all[mi.itemId].name
            }
            buildToolRow(); true
        }
        pm.show()
    }

    /**
     * V5: Wird die Farbe einer bereits vorhandenen Markierung geändert, gilt diese Farbe (mit ihrer Deckkraft)
     * ab sofort als zuletzt verwendete Farbe des passenden Werkzeugs – auch über einen Neustart hinweg.
     */
    fun rememberMarkStyle(type: MarkType, color: Int, opacity: Float) {
        val targets = LinkedHashSet<Tool>()
        targets.add(textTool(type))
        activeTool?.takeIf { it.markType == type }?.let { targets.add(it) }
        toolOrNull(prefs.defaultPenTool)?.takeIf { it.markType == type }?.let { targets.add(it) }
        for (t in targets) styles.set(t, styles.get(t).copy(color = color, opacity = opacity))
        if (prefs.toolType == type) {
            // V31: Vokabel-/Original-Textmarker behalten ihre feste Farbe
            if (type != MarkType.HIGHLIGHT || prefs.fixedToolColor == null) prefs.toolColor = color
            prefs.sp.edit().putInt("opacity", (opacity * 100).toInt()).apply()
        }
        buildToolRow()
    }

    /** V5: dasselbe für Freihand-Textmarker und intelligente Markierungen (Formen). */
    fun rememberShapeStyle(sh: Shape) {
        val t = when {
            sh.kind == ShapeKind.INK && sh.highlighter -> Tool.MARKER
            sh.kind == ShapeKind.AREA -> Tool.SMART
            else -> return
        }
        styles.set(t, styles.get(t).copy(color = sh.color, opacity = sh.opacity))
        buildToolRow()
    }

    /** Text-Werkzeug als aktuelles Markier-Werkzeug übernehmen (Art, Farbe, Deckkraft). */
    fun syncTextTool(t: Tool) {
        val mt = t.markType ?: return
        val st = styles.get(t)
        prefs.toolType = mt
        prefs.toolColor = st.color
        prefs.textToolKind = when (t) { Tool.VOCAB -> "vocab"; Tool.ORIGINAL -> "original"; Tool.EXPRESSION -> "expression"; else -> "highlight" }   // V29/V31/V45
        prefs.sp.edit().putInt("opacity", ((prefs.opacityFor(st.color) ?: st.opacity) * 100).toInt()).apply()
        if (prefs.penToolLast) prefs.defaultPenTool = t.name
    }

    private fun afterCreate() {
        if (!prefs.continuousAnnot && activeTool != null) { activeTool = null; buildToolRow(); updateUi() }
    }

    fun toggleToolBar() = showToolbar(if (toolBarVisible) null else prefs.toolbarName)

    /** Strg+C: ausgewählten Text oder Markierungstext kopieren, sonst ausgewählte Form in die Anmerkungs-Zwischenablage. */
    /** V23: Text, der beim Kopieren einer ausgewählten Markierung in die Zwischenablage kommt (Anmerkung oder markierter Text). */
    fun markCopyText(m: Mark): String {
        val s = session ?: return m.note
        return if (prefs.copyNoteText && !m.noteAuto && m.note.isNotBlank()) m.note else MarkText.of(s.rd, m)
    }

    /** Aktuelle Auswahl als Text (Textauswahl oder ausgewählte Markierung) – für Kopieren, Websuche, Übersetzen. */
    fun currentSelectionText(forCopy: Boolean = false): String? {
        val s = session ?: return null
        val sp = if (pageMode) pages.textSel else selection.textSpan
        if (sp != null) return MarkText.of(s.rd, listOf(sp))
        val mid = if (pageMode) pages.selMarkId else selection.selectedId
        return s.marks.firstOrNull { it.id == mid }?.let { if (forCopy) markCopyText(it) else MarkText.of(s.rd, it) }
    }

    fun copySelection() {
        val s = session ?: return
        val sp = if (pageMode) pages.textSel else selection.textSpan
        if (sp != null) { copyText(MarkText.of(s.rd, listOf(sp))); return }
        val mid = if (pageMode) pages.selMarkId else selection.selectedId
        s.marks.firstOrNull { it.id == mid }?.let { copyText(markCopyText(it)); return }
        s.shape(pages.selShapeId)?.let { clipboardShape = it; updateUi(); Toast.makeText(this, tr("Anmerkung kopiert"), Toast.LENGTH_SHORT).show() }
    }

    /** Entf: ausgewählte Anmerkung löschen. */
    fun deleteSelection() {
        val s = session ?: return
        s.shape(pages.selShapeId)?.let { s.deleteShape(it); clearPageSelection(); return }
        val mid = if (pageMode) pages.selMarkId else selection.selectedId
        s.marks.firstOrNull { it.id == mid }?.let { s.delete(it); clearAllSelections() }
    }

    /** Bild auf/ab bzw. Leertaste. */
    fun pageStep(dir: Int) {
        if (pageMode) { if (dir > 0) pages.nextPage(1) else pages.nextPage(-1) }
        else reader.smoothScrollBy(0, (dir * reader.height * 0.85f).toInt())
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::v4.isInitialized && v4.key(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onPlace(tool: Tool, page: Int, rect: FloatArray?, at: FloatArray) = v4.place(tool, page, rect, at)

    // ------------------------------------------------------------------ Menü

    private fun onMenu(id: Int): Boolean {
        val s = session
        when (id) {
            R.id.action_tool -> toggleToolBar()
            R.id.action_undo -> undoAny()
            R.id.action_redo -> s?.redo()
            R.id.action_search -> openSearch()
            R.id.action_marks -> chrome.panel(2)
            R.id.action_view -> dialogs.viewSheet()
            R.id.action_goto -> dialogs.gotoDialog()
            R.id.action_thumbs -> dialogs.thumbsDialog()
            R.id.action_outline -> chrome.panel(1)
            R.id.action_bookmark -> dialogs.addBookmark()
            R.id.action_layers -> dialogs.layersDialog()
            R.id.action_tts -> startSpeaking(null)
            R.id.action_fullscreen -> setFullscreen(true)
            R.id.action_open_tab -> openPdfPicker()
            R.id.action_close_tab -> s?.let { closeDoc(it) }
            R.id.action_export -> dialogs.exportDialog()
            R.id.action_flatten -> dialogs.flattenDialog()
            R.id.action_clear_all -> dialogs.clearAllDialog()
            R.id.action_paste -> pasteShape()
            R.id.action_pen -> { prefs.sp.edit().putBoolean("pen_auto", !prefs.penAuto).apply(); updateUi()
                readerNotice(reader, if (prefs.penAuto) tr("S-Pen markiert/zeichnet automatisch") else tr("S-Pen scrollt (Werkzeug über die Leiste wählen)"), 2500) }
            R.id.action_save -> s?.let { lifecycleScope.launch { if (it.save(force = true)) readerNotice(reader, tr("In der PDF gespeichert"), 2000) } }
            R.id.action_open_with -> openOriginalElsewhere()
            R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            R.id.action_log -> startActivity(Intent(this, LogActivity::class.java))
            R.id.action_exit -> lifecycleScope.launch {
                session?.let(::saveViewState)
                val unsaved = docs.toList().firstOrNull { !it.saveBeforeLeaving() }
                if (unsaved == null) finishAffinity() else showCloseSaveError(unsaved) { menuAction(R.id.action_exit) }
            }
            R.id.action_undo_struct -> v4.undoStructure()
            R.id.action_organize -> v4.organizer()
            R.id.action_insert_pages -> v4.insertPagesDialog()
            R.id.action_extract -> v4.extractDialog()
            R.id.action_split -> v4.splitDialog()
            R.id.action_merge -> v4.mergeDialog()
            R.id.action_labels -> v4.labelsDialog()
            R.id.action_edit_outline -> v4.outlineEditor()
            R.id.action_signatures -> fillSign.manageSignatures()
            R.id.action_stamps -> fillSign.stampPage { spec -> v4.chooseStamp(spec) }
            R.id.action_form_next -> v4.nextField(null)
            R.id.action_flatten_forms -> v4.flattenFormsDialog()
            R.id.action_redact_apply -> v4.redactApplyDialog()
            R.id.action_share -> v4.share()
            // V25: Texte aus Einstellungen › Einstellungen zum Teilen (leer = ohne Text)
            // V43 (C): „Zu KI mit Übersetzungsbefehl“ / „Mit KI teilen“ – Ziel-App laut Einstellungen zum Teilen
            R.id.action_share_gpt -> v4.shareGpt(ShareTexts.promptFor(this, ShareTexts.Target.TRANSLATE), ShareTexts.app(this, ShareTexts.Target.TRANSLATE))
            R.id.action_ai_copy -> ShareTexts.copyOnly(this)  // V44 (1a)
            R.id.action_share_gpt_plain -> v4.shareGpt(ShareTexts.promptFor(this, ShareTexts.Target.PLAIN), ShareTexts.app(this, ShareTexts.Target.PLAIN))
            R.id.action_print -> v4.print()
            R.id.action_save_copy -> v4.saveCopy()
            R.id.action_export_annotated -> v4.exportAnnotatedPages()
            R.id.action_export_attachments -> session?.let { attach.exportDialog(it) }
            R.id.action_copy_reduced -> v4.reducedCopy()
            R.id.action_copy_cropped -> v4.croppedCopy()
            R.id.action_copy_password -> v4.passwordCopy()
            R.id.action_secure -> secure.menu()
            // V46: KI-Assistent
            R.id.action_ki_ask -> ki.openPanel()
            R.id.action_ki_summary -> ki.summarizeCurrent()
            R.id.action_ki_summary_all -> ki.summarizeAllDialog()
            R.id.action_ki_outline -> v4.org.outlineEditor(auto = true)
            R.id.action_ki_settings -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("screen", "s_ki"))
            R.id.action_home_shortcut -> v4.addHomeShortcut()
            R.id.action_theme -> themeDialog()
            R.id.action_new_pdf -> v4.newPdfDialog()
            R.id.action_files -> startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            R.id.action_toolbars -> v4.toolbarEditor()
            R.id.action_shortcuts -> v4.shortcutsHelp()
            R.id.action_pages_menu, R.id.action_forms_menu, R.id.action_file_menu -> return false
            else -> return false
        }
        return true
    }

    /** V14: „Thema ändern“ wie Xodo – Farbmodus der Seiten und des Lesemodus. */
    private fun themeDialog() {
        val keys = arrayOf("system", "light", "dark", "sepia")
        val labels = arrayOf(tr("Wie das System"), tr("Hell"), tr("Dunkel"), tr("Sepia"))
        MaterialAlertDialogBuilder(this).setTitle(tr("Thema ändern"))
            .setSingleChoiceItems(labels, keys.indexOf(prefs.theme).coerceAtLeast(0)) { d, i ->
                prefs.sp.edit().putString("theme", keys[i]).apply(); applyStyle(true); applyPageTheme(); d.dismiss()
            }.setNegativeButton(tr("Abbrechen"), null).show()
    }

    private fun openOriginalElsewhere() {
        val s = session ?: return
        lifecycleScope.launch {
            if (s.hasPending) s.save()
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(s.source.uri, "application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try { startActivity(Intent.createChooser(i, tr("Öffnen mit"))) } catch (_: Exception) { Toast.makeText(this@ReaderActivity, tr("Keine App gefunden"), Toast.LENGTH_SHORT).show() }
        }
    }

    /** V23 (PDF 15): runder Scroll-Griff – nie im Vollbild; im Lesemodus nur, wenn in den Einstellungen gewünscht. */
    val quickThumbVisible get() = !fullscreen && (pageMode || prefs.readScrollThumb)

    fun setFullscreen(on: Boolean) {
        if (fullscreen == on) return
        fullscreen = on
        // V15: Inhalt bleibt beim Umschalten an seiner Stelle (Leisten und Systemleisten blenden nur ein/aus)
        val hold = android.os.SystemClock.uptimeMillis() + 1500
        pages.holdScreenUntil = hold; reader.holdScreenUntil = hold
        chrome.updateScrollThumb()
        val c = WindowInsetsControllerCompat(window, readerRoot)
        findViewById<View>(R.id.chrome).visibility = if (on) View.GONE else View.VISIBLE
        findViewById<View>(R.id.bottomBar).visibility = if (on) View.GONE else View.VISIBLE
        findViewById<View>(R.id.quickBtn).visibility = if (quickThumbVisible) View.VISIBLE else View.GONE
        pageChip.visibility = if (on) View.GONE else View.VISIBLE
        pages.fullscreen = on
        dock.update(toolBarVisible, on)
        applyReaderInsets(ViewCompat.getRootWindowInsets(readerRoot))
        if (on) { c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; c.hide(WindowInsetsCompat.Type.systemBars()) }
        else c.show(WindowInsetsCompat.Type.systemBars())
        ViewCompat.requestApplyInsets(readerRoot)
    }

    private fun applyReaderInsets(insets: WindowInsetsCompat?) {
        val sides = if (fullscreen || insets == null) Insets.NONE else {
            insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        }
        val keyboard = insets?.getInsets(WindowInsetsCompat.Type.ime()) ?: Insets.NONE
        val padding = Insets.max(sides, keyboard)
        readerRoot.updatePadding(padding.left, padding.top, padding.right, padding.bottom)
    }

    fun readerNotice(anchor: View, message: String, durationMs: Int = 2500, configure: Snackbar.() -> Unit = {}) {
        if (prefs.readerNotices && !fullscreen) Snackbar.make(anchor, message, durationMs).apply(configure).show()
    }

    // ------------------------------------------------------------------ ReaderView.Host (Lesemodus)

    override val penHighlights get() = activeTool?.followsText ?: (!handSelected && prefs.penAuto)
    override val selectingRedaction get() = activeTool == Tool.REDACT
    /** V49 (Punkt 3): Funktionsmarker mit dem Finger, wenn „Mit dem Finger zeichnen“ an ist. */
    override val fingerSelectsText get() = prefs.fingerDraw && activeTool?.isFunc == true
    override val penErases get() = activeTool == Tool.ERASER
    override val fingerLongPress get() = prefs.fingerLongPress
    override val penButtonAction get() = prefs.penButton
    override val palmRejection get() = prefs.palmRejection
    override fun hasSelectedMark() = selection.hasVisibleMark()

    override fun previewRange(anchor: Int, focus: Int) {
        val s = session ?: return
        if (anchor < 0 || focus < 0) return
        if (selectingRedaction) {
            adapter.preview = s.redactionSpan(anchor, focus)?.let { Triple(it, MarkType.HIGHLIGHT, 0xFF238CE6.toInt()) }
        } else {
            val sp = MarkText.snap(s.rd.text, min(anchor, focus), max(anchor, focus), prefs.snapWords, prefs.includePunct)
            adapter.preview = if (penButtonText || (activeTool?.isFunc == true && penButtonMark == null)) Triple(sp, MarkType.HIGHLIGHT, FuncMarkers.PREVIEW) else Triple(sp, penButtonMark?.markType ?: prefs.toolType, prefs.toolColor)
        }
        refreshTransient()
    }

    override fun clearPreview() { adapter.preview = null; refreshTransient() }

    // ------------------------------------------------------------------ V23: S-Pen-Taste (gedrückt halten / kurz drücken)

    /** Zug mit gedrückter S-Pen-Taste führt eine Textaktion aus (kein Markieren). */
    var penButtonText = false
    /** Zug mit gedrückter S-Pen-Taste markiert mit diesem Werkzeug (Unterstreichen/Durchstreichen). */
    var penButtonMark: Tool? = null
    /** S-Pen kurz drücken → „Text auswählen“: der nächste Stiftzug wählt Text aus statt zu markieren. */
    var penSelectOnce = false

    /** Lesemodus: Taste beim Aufsetzen des Stifts gedrückt? (aus der ReaderView) */
    override fun onPenDown(button: Boolean) {
        penButtonText = false; penButtonMark = null
        if (button && prefs.penButton in PenButton.TEXT) penButtonText = true
        else if (button) penButtonMark = PenButton.markTool(prefs.penButton)
        else if (penSelectOnce) { penSelectOnce = false; penButtonText = true; penSelectAction = "select" }
    }
    private var penSelectAction: String? = null

    /** Wort- bzw. Bereichsauswahl für eine Stiftaktion. */
    fun actionSpan(anchor: Int, focus: Int): Span? {
        val s = session ?: return null
        if (anchor < 0) return null
        val f = if (focus < 0) anchor else focus
        // V25: Antippen → ganzes Wort (auch l'hôpital) bzw. einzelnes Sonderzeichen („=“)
        if (f == anchor) return MarkText.wordAt(s.rd.text, anchor, prefs.includePunct)
        val sp = MarkText.snap(s.rd.text, min(anchor, f), max(anchor, f), true, prefs.includePunct)
        return sp.takeIf { it.length > 0 } ?: MarkText.wordAt(s.rd.text, anchor, false)
    }

    /** Textaktion der S-Pen-Taste auf einen Bereich. */
    fun penTextAction(action0: String, sp: Span, page: Boolean) {
        val s = session ?: return
        val action = penSelectAction ?: action0
        penSelectAction = null
        val txt = MarkText.of(s.rd, listOf(sp))
        DebugLog.i("S-Pen-Taste: $action „${txt.take(50)}“")
        when (action) {
            "copy" -> { val m = s.marks.firstOrNull { it.start == sp.start && it.end == sp.end }; copyText(m?.let { markCopyText(it) } ?: txt); readerNotice(if (page) pages else reader, tr("Kopiert"), 1500) }
            "search" -> TextActions.webSearch(this, txt)
            "translate" -> TranslateSheet(this, txt).show()
            else -> if (page) { clearPageSelection(); pages.textSel = sp; showTextBar(sp, true) } else { readSelFromFinger = false; selection.selectText(sp) }
        }
    }

    /** Werkzeugzustand nur für einen Vorgang wechseln (Standard-Stiftwerkzeug und Stil bleiben erhalten). */
    fun <T> withTextTool(t: Tool, block: () -> T): T {
        val type = prefs.sp.getString("tool_type", null); val color = prefs.toolColor
        val op = prefs.sp.getInt("opacity", 80); val pen = prefs.defaultPenTool; val kind = prefs.textToolKind
        syncTextTool(t)
        try { return block() } finally {
            prefs.sp.edit().putString("tool_type", type).putInt("tool_color", color).putInt("opacity", op).putString("default_pen_tool", pen)
                .putString("text_tool_kind", kind).apply()
        }
    }

    /** S-Pen-Taste kurz gedrückt (Stift über dem Bildschirm, ohne Berührung). */
    fun onPenButtonClick() {
        val action = prefs.penButtonClick
        DebugLog.i("S-Pen-Taste kurz: $action")
        val anchor: View = if (pageMode) pages else reader
        when (action) {
            "none" -> return
            "erase" -> if (activeTool == Tool.ERASER) selectHand() else selectTool(Tool.ERASER, announce = true)
            "scroll" -> {
                handSelected = !handSelected
                if (handSelected) activeTool = null
                buildToolRow(); updateUi()
                readerNotice(anchor, if (handSelected) tr("S-Pen: blättern") else tr("S-Pen: markieren"), 1600)
            }
            "select" -> { penSelectOnce = !penSelectOnce; readerNotice(anchor, if (penSelectOnce) tr("Nächster Stiftzug wählt Text aus") else tr("Auswählen beendet"), 1600) }
            "underline", "strike" -> {
                val t = PenButton.markTool(action) ?: return
                val s = session ?: return
                val sp = if (pageMode) pages.textSel else selection.textSpan
                val mid = if (pageMode) pages.selMarkId else selection.selectedId
                val m = s.marks.firstOrNull { it.id == mid }
                when {
                    sp != null -> markSelection(t, sp, pageMode)
                    m != null -> s.update(m, m.copy(type = t.markType!!))
                    else -> selectTool(t, announce = true)
                }
            }
            else -> {
                val txt = currentSelectionText(forCopy = action == "copy")
                if (txt.isNullOrBlank()) { readerNotice(anchor, tr("Nichts ausgewählt"), 1500); return }
                when (action) {
                    "copy" -> { copyText(txt); readerNotice(anchor, tr("Kopiert"), 1500) }
                    "search" -> TextActions.webSearch(this, txt)
                    "translate" -> currentSelectedMark()?.let { translateMark(it) } ?: TranslateSheet(this, txt).show()
                }
            }
        }
    }

    private fun currentSelectedMark(): Mark? {
        val s = session ?: return null
        if ((if (pageMode) pages.textSel else selection.textSpan) != null) return null
        val mid = if (pageMode) pages.selMarkId else selection.selectedId
        return s.marks.firstOrNull { it.id == mid }
    }

    /** Markierung übersetzen; Übernahme als Anmerkung im Muster „Original = Übersetzung“. */
    /** Für Tests: zuletzt gesetzte Vokabel bzw. Meldung. */
    var lastVocab: String? = null

    /**
     * V28: „In Originaltext umwandeln“ – Gegenstück zu „Zu Vokabel umwandeln“: die Anmerkung ist wieder der markierte Text
     * (wie im bisherigen Modus; folgt der Markierung, wenn sie verändert wird).
     */
    /** V29: Hat die Markierung gerade eine Vokabel als Anmerkung? (steuert „Zu Vokabel“ / „In Originaltext umwandeln“) */
    fun showsVocab(m: Mark): Boolean = session?.let { s -> s.marks.firstOrNull { it.id == m.id }?.let { s.isVocabNote(it) } } ?: false

    fun originalMark(m: Mark) {
        val s = session ?: return
        val cur = s.marks.firstOrNull { it.id == m.id } ?: return
        val txt = MarkText.of(s.rd, cur)
        val next = if (prefs.copyToNote) cur.copy(note = "", noteAuto = true) else cur.copy(note = txt, noteAuto = false)
        s.markVocab(cur.id, null)
        if (next.note == cur.note && next.noteAuto == cur.noteAuto) return
        s.update(cur, next)
        lastVocab = txt
        DebugLog.i("Anmerkung wieder Originaltext: „${txt.take(60)}“")
        Toast.makeText(this, tr("Anmerkung: {1}", txt), Toast.LENGTH_SHORT).show()
    }

    /**
     * V27: „Zu Vokabel umwandeln“ – Grundform des markierten Wortes als Anmerkung (offline, sonst Wiktionary).
     * [auto] = Modus „Vokabel“ beim Markieren: still, und nur solange die Anmerkung nicht von Hand geändert wurde.
     */
    fun vocabMark(m: Mark, auto: Boolean = false) {
        val s = session ?: return
        val txt = MarkText.of(s.rd, m)
        val before = s.vocabContext(m.start)
        lifecycleScope.launch {
            val r = withContext(Dispatchers.Default) {
                runCatching { open.pdfreader.ultimate.core.Vocab.convert(open.pdfreader.ultimate.core.Vocab.dict(applicationContext), txt, before) }
                    .onFailure { DebugLog.e("Vokabel-Wörterbuch", it) }.getOrNull()
            }
            var note = r?.takeIf { it.found }?.text
            var online = false
            if (note == null && r?.word != null && prefs.vocabOnline) {
                note = withContext(Dispatchers.IO) {
                    runCatching { open.pdfreader.ultimate.io.VocabOnline.lemma(r.word) }.onFailure { DebugLog.w("Vokabel online: $it") }.getOrNull()
                }?.let { r.compose(it) }
                online = note != null
            }
            val cur = s.marks.firstOrNull { it.id == m.id } ?: return@launch
            if (auto && (!cur.noteAuto || cur.spans != m.spans)) return@launch
            if (note == null) {
                // Wortgruppe oder unbekanntes Wort: von Hand bleibt der (bereinigte) Text, automatisch ändert sich nichts
                if (!auto) {
                    val plain = r?.text
                    if (plain != null && r.word == null) { s.update(cur, cur.copy(note = plain, noteAuto = false)); lastVocab = plain }
                    Toast.makeText(this@ReaderActivity, if (r?.word == null) tr("Wortgruppe – nur einzelne Wörter werden in die Grundform gebracht.") else tr("Keine Grundform gefunden") + (if (prefs.vocabOnline) "." else " (offline).") , Toast.LENGTH_SHORT).show()
                }
                DebugLog.i("Vokabel: keine Grundform für „${txt.take(60)}“")
                return@launch
            }
            s.markVocab(cur.id, note)
            s.update(cur, cur.copy(note = note, noteAuto = false))
            lastVocab = note
            DebugLog.i("Vokabel: „${txt.take(60)}“ → „$note“" + if (online) " (Wiktionary)" else "")
            if (!auto) Toast.makeText(this@ReaderActivity, tr("Anmerkung: {1}", note), Toast.LENGTH_SHORT).show()
        }
    }

    fun translateMark(m: Mark) {
        val s = session ?: return
        val orig = MarkText.of(s.rd, m)
        TranslateSheet(this, orig) { tr ->
            s.marks.firstOrNull { it.id == m.id }?.let { cur -> s.update(cur, cur.copy(note = TranslateSheet.noteText(orig, tr), noteAuto = false)) }
        }.show()
    }

    private var stylusButtonDown = 0L
    private var stylusTouchedSincePress = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && stylusButtonDown != 0L) stylusTouchedSincePress = true
        // V49 (Punkt 6): Antippen außerhalb beendet das Bearbeiten eines frei platzierten Werkzeugs
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && floating.editing != null) floating.onAnyDown(ev)
        return super.dispatchTouchEvent(ev)
    }

    override val penSelectArmed get() = penSelectOnce

    /** Lesemodus: Stift tippt mit Tastenaktion (Wort oder Markierung unter der Spitze). */
    override fun penTap(offset: Int): Boolean {
        // V49 (Punkt 3): Funktionsmarker – Antippen wirkt auf Markierung bzw. Wort unter der Spitze
        if (!penButtonText && penButtonMark == null) activeTool?.takeIf { it.isFunc }?.let { t ->
            val s = session ?: return true
            val sp = s.markAt(offset)?.let { Span(it.start, it.end) } ?: actionSpan(offset, offset) ?: return true
            FuncMarkers.run(this, t, sp, false)
            return true
        }
        if (!penButtonText && penButtonMark == null) return false
        val s = session ?: return true
        if (penButtonText) {
            penButtonText = false
            val sp = s.markAt(offset)?.let { Span(it.start, it.end) } ?: actionSpan(offset, offset) ?: return true
            penTextAction(prefs.penButton, sp, false); return true
        }
        val t = penButtonMark ?: return true
        penButtonMark = null
        withTextTool(t) { s.createAt(offset) }?.let { if (prefs.handleMode) selection.select(it); afterCreate() }
        return true
    }

    /** Erkennt das kurze Drücken der S-Pen-Taste über dem Bildschirm (Schwebe-Ereignisse). */
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val stylus = ev.pointerCount > 0 && (ev.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS || ev.isFromSource(android.view.InputDevice.SOURCE_STYLUS))
        if (stylus) {
            val pressed = ev.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
            val now = android.os.SystemClock.uptimeMillis()
            if (pressed && stylusButtonDown == 0L) { stylusButtonDown = now; stylusTouchedSincePress = false }
            else if (!pressed && stylusButtonDown != 0L) {
                val dt = now - stylusButtonDown
                stylusButtonDown = 0L
                if (dt < 700 && !stylusTouchedSincePress && prefs.penButtonClick != "none") { onPenButtonClick(); return true }
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun commitRange(anchor: Int, focus: Int, source: String) {
        val s = session
        adapter.preview = null
        activeTool?.takeIf { it.isText }?.let { syncTextTool(it) }
        if (s == null || anchor < 0 || focus < 0) { refreshTransient(); return }
        if (selectingRedaction) {
            refreshTransient()
            s.redactionSpan(anchor, focus)?.let { v4.redactText(it) }
            return
        }
        // V49 (Punkt 3): Funktionsmarker – Funktion statt Markierung
        activeTool?.takeIf { it.isFunc && !penButtonText && penButtonMark == null }?.let { t ->
            refreshTransient()
            FuncMarkers.run(this, t, actionSpan(anchor, focus) ?: return, false)
            return
        }
        // V23: S-Pen-Taste gedrückt (Kopieren, Auswählen, Websuche, Übersetzen …) – keine Markierung
        if (penButtonText) { penButtonText = false; refreshTransient(); penTextAction(prefs.penButton, actionSpan(anchor, focus) ?: return, false); return }
        penButtonMark?.let { t -> penButtonMark = null; refreshTransient(); withTextTool(t) { s.createFromDrag(anchor, focus) }?.let { if (prefs.handleMode) selection.select(it); afterCreate() }; return }
        val m = s.createFromDrag(anchor, focus)
        refreshTransient()
        if (m == null) DebugLog.i("$source: kein Text im Bereich $anchor–$focus")
        // V23 (Video 17): mit dem Finger (lange drücken, dann ziehen) erstellte Markierung ist sofort bestätigt
        else { if (prefs.handleMode && source != tr("Finger")) selection.select(m) else selection.clear(); afterCreate() }
    }

    override fun eraseAt(offset: Int, final: Boolean) {
        val s = session ?: return
        if (!erasing) { erasing = true; s.beginGroup() }
        if (offset >= 0) {
            val m = s.markAt(offset)
            if (m != null && erasedThisStroke.add(m.id)) { s.delete(m); reader.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        }
        if (final) {
            s.endGroup(); erasing = false
            if (erasedThisStroke.isNotEmpty()) readerNotice(reader, tr("{1} Anmerkung(en) gelöscht", erasedThisStroke.size), 3000) {
                setAction(tr("Rückgängig")) { session?.undo() }
            }
            erasedThisStroke.clear()
        }
    }

    private var lastPenTap = 0L
    private var lastPenTapId: String? = null

    override fun tapAt(offset: Int, view: MarkTextView?, localOffset: Int, pen: Boolean) {
        val s = session ?: return
        val spanned = view?.text as? Spanned
        val link = spanned?.getSpans(localOffset, localOffset, LinkSpan::class.java)?.firstOrNull()
            ?: spanned?.getSpans((localOffset - 1).coerceAtLeast(0), localOffset, LinkSpan::class.java)?.firstOrNull()
        val m = s.markAt(offset) ?: s.markAt(offset - 1)
        if (!prefs.handleMode) {
            if (link != null && !pen) { openUrl(link.url); return }
            if (m != null) { dialogs.markSheet(m); return }
            if (link != null) openUrl(link.url) else if (!pen) setFullscreen(!fullscreen)
            return
        }
        if (m != null) {
            // Stift: zweimal tippen = ganzer Satz, dreimal = Absatz
            val now = android.os.SystemClock.uptimeMillis()
            if (pen && m.id == lastPenTapId && now - lastPenTap < 450) { expandMark(m, sentence = true); lastPenTap = now; return }
            lastPenTap = now; lastPenTapId = m.id
            if (selection.selectedId == m.id) dialogs.markSheet(m) else selection.select(m)
            return
        }
        if (selection.active) {
            selection.clear(); barReflow.dismiss()
            if (!pen) return
        }
        if (link != null && !pen) { openUrl(link.url); return }
        if (pen && penHighlights) {
            activeTool?.takeIf { it.isText }?.let { syncTextTool(it) }
            val w = s.createAt(offset)
            if (w != null) { selection.select(w); lastPenTap = android.os.SystemClock.uptimeMillis(); lastPenTapId = w.id }
            return
        }
        if (link != null) openUrl(link.url) else if (!pen) setFullscreen(!fullscreen)
    }

    /** Markierung auf Satz (bzw. bei bereits ganzem Satz auf Absatz) ausdehnen. */
    fun expandMark(m: Mark, sentence: Boolean) {
        val s = session ?: return
        val sent = TextUnits.sentence(s.rd.text, m.start, m.end)
        val target = if (sentence && !(sent.start >= m.start && sent.end <= m.end)) sent else TextUnits.paragraph(s.rd, m.start, m.end)
        s.resize(m, target.start, target.end)?.let { if (pageMode) pages.selMarkId = it.id else selection.select(it) }
    }

    override fun handles() = if (::selection.isInitialized && (prefs.handleMode || selection.textSpan != null)) selection.handles() else emptyList()
    override fun onHandleDown(which: Int) = selection.onHandleDown(which)
    override fun onHandleDrag(which: Int, offset: Int, tx: Float, ty: Float) = selection.onHandleDrag(which, offset, tx, ty)
    override fun onHandleUp(which: Int, offset: Int) = selection.onHandleUp(which, offset)
    override fun longPressSelects() = prefs.longPressSelect
    override fun onLongPressSelect(offset: Int) {
        val s = session ?: return
        val sp = MarkText.wordAt(s.rd.text, offset, false) ?: return
        if (sp.length > 0) { readSelFromFinger = true; selection.selectText(sp) }
    }

    override fun onPinch(factor: Float, end: Boolean) {
        val base = prefs.textSizeSp
        if (!end) {
            adapter.liveScale = (adapter.liveScale * factor).coerceIn(10f / base, 48f / base)
            val first = lm.findFirstVisibleItemPosition(); val last = lm.findLastVisibleItemPosition()
            if (first >= 0) adapter.notifyItemRangeChanged(first, last - first + 1)
            reader.invalidateItemDecorations()
            pageChip.text = tr("Schrift {1} sp", (base * adapter.liveScale).toInt())
            pageChip.animate().cancel(); pageChip.alpha = 1f; pageChip.removeCallbacks(hideChip); pageChip.postDelayed(hideChip, 1200)
        } else {
            prefs.textSizeSp = base * adapter.liveScale
            adapter.liveScale = 1f
            applyStyle(keepPosition = true)
        }
    }

    override fun log(msg: String) = DebugLog.i(msg)

    // ------------------------------------------------------------------ PageView.Host (Seitenansicht)

    override fun session() = session
    override fun toolFor(pen: Boolean, button: Boolean): Tool? {
        penButtonText = false; penButtonMark = null
        if (pen && button && prefs.penButton == "erase") return Tool.ERASER
        if (pen && button && prefs.penButton == "scroll") return null
        // V23: weitere Aktionen der gedrückten S-Pen-Taste – Zug über den Text
        if (pen && button && prefs.penButton in PenButton.TEXT) { penButtonText = true; return Tool.HIGHLIGHT }
        if (pen && button) PenButton.markTool(prefs.penButton)?.let { penButtonMark = it; return it }
        if (pen && !button && penSelectOnce) { penButtonText = true; penSelectAction = "select"; return Tool.HIGHLIGHT }
        if (activeTool == Tool.MULTI || activeTool == Tool.LASSO || activeTool == Tool.REDACT || activeTool == Tool.SIGNATURE) return activeTool
        if (pen) return activeTool ?: if (!handSelected && prefs.penAuto) toolOrNull(prefs.defaultPenTool) else null
        return if (prefs.fingerDraw) activeTool else activeTool?.takeIf { it.fingerOk }
    }
    override fun style(t: Tool) = styles.get(t)
    override fun snapAngles() = prefs.snapAngles
    override fun palmRejection() = prefs.palmRejection
    override fun tapTurn() = !fullscreen && prefs.tapTurn

    private fun isVisible(s: DocSession, sh: Shape) = s.annotationFilter.inDocument(AnnotationFilter.kind(sh), sh.color)

    override fun onTapContent(page: Int, ux: Float, uy: Float, offset: Int, pen: Boolean) {
        val s = session ?: return
        if (page < 0) {
            clearPageSelection()
            if (!pen || toolFor(true, false) == null) setFullscreen(!fullscreen)
            return
        }
        val tol = 10f / max(0.2f, (pages.screenRect(page)?.width() ?: 1f) / (s.pageBoxes[page].dispW))
        // 0) V34: Spoiler – offene Lösung schließt jedes Antippen daneben; ein anderer Spoiler wird gleich aufgedeckt
        if (spoiler.isShowing) {
            val shown = spoiler.shownId
            spoiler.dismiss()
            val next = spoilerAt(s, page, ux, uy, tol)
            if (next != null && next.id != shown) revealSpoiler(next)
            return
        }
        // 0) V33: Anhang-Anmerkung (Büroklammer, Lautsprecher, Medienfeld) – abspielen bzw. öffnen
        val mediaHit = s.shapes.any { (it.kind == ShapeKind.ATTACH || it.kind == ShapeKind.SOUND || it.kind == ShapeKind.AUDIO_BTN) && it.page == page && it.distance(ux, uy) <= tol }
        if (activeTool == null && !mediaHit) attach.hit(s, page, ux, uy, tol)?.let { clearPageSelection(); attach.open(s, it); return }
        // 0) V4: Formularfeld (sofern keine Anmerkung darüber liegt)
        s.fieldAt(page, ux, uy)?.let { (f, w) ->
            val over = s.shapes.any { it.page == page && isVisible(s, it) && it.distance(ux, uy) <= 0f && it.kind != ShapeKind.AREA }
            // V38 (Video 2): mit aktivem Formular-Werkzeug öffnet ein vorhandenes Feld sein Schnellmenü (Stil, Eigenschaften, Löschen)
            if (!over && activeTool?.isFormField == true) { clearPageSelection(); v38.selectField(f, w); return }
            if (!over && f.fillable) { clearPageSelection(); v4.editField(f, w, floatArrayOf(ux, uy)); return }
        }
        // 1) Form
        val sh = s.shapes.filter { it.page == page && isVisible(s, it) }.map { it to it.distance(ux, uy) }.filter { it.second <= tol }.minByOrNull { it.second }?.first
        if (sh != null) {
            // V34: Spoiler mit einem Tipp aufdecken (bearbeiten: Stift in der Karte; mit aktivem Spoiler-Werkzeug direkt)
            if (open.pdfreader.ultimate.core.ShapeData.spoiler(sh) && pages.selShapeId != sh.id && activeTool != Tool.SPOILER) { revealSpoiler(sh); return }
            if (pages.selShapeId == sh.id && (sh.kind == ShapeKind.FREETEXT || sh.kind == ShapeKind.NOTE || sh.kind == ShapeKind.CARET)) { dialogs.textDialog(sh, false); return }
            // V38 (Video 6): Link antippen folgt ihm (bearbeiten: mit aktivem Link-Werkzeug antippen)
            if (sh.kind == ShapeKind.LINK && pages.selShapeId != sh.id && activeTool != Tool.LINK) { clearPageSelection(); v4.followLink(sh); return }
            // V39: Text-Link antippen folgt ihm (auswählen: lange drücken oder mit aktivem Text-Link-Werkzeug)
            if (sh.kind == ShapeKind.TEXT_LINK && pages.selShapeId != sh.id && activeTool != Tool.TEXT_LINK) { clearPageSelection(); v4.followLink(sh); return }
            // V40 (Punkt 10): Audio-Button antippen spielt ab bzw. hält an (auswählen: lange drücken oder mit aktivem Werkzeug)
            if (sh.kind == ShapeKind.AUDIO_BTN && pages.selShapeId != sh.id && activeTool != Tool.AUDIO_BTN) { clearPageSelection(); v40.playButton(sh); return }
            selectShape(sh); return
        }
        // 1b) V17: Antipp-Werkzeuge (Häkchen, Kreuz, Punkt, Datum, Text mit Zeichenabstand, Stempel) setzen mit dem Finger
        val tt = activeTool
        if (tt != null && (tt.fillMark != null || tt == Tool.COMB || tt == Tool.DATE || tt == Tool.STAMP || tt == Tool.IMAGE || tt == Tool.ATTACH || tt == Tool.SOUND || tt == Tool.AUDIO_BTN)) {
            if (pages.selShapeId != null || pages.selMarkId != null || pages.textSel != null) { clearPageSelection(); return }
            v4.place(tt, page, null, floatArrayOf(ux, uy)); return
        }
        // 2) Markierung
        val m = if (offset >= 0) s.markAt(offset) ?: s.markAt(offset - 1) else null
        if (m != null) {
            if (!prefs.handleMode) { dialogs.markSheet(m); return }
            if (pages.selMarkId == m.id) dialogs.markSheet(m) else selectPageMark(m)
            return
        }
        // 3) Link
        val link = if (offset >= 0) s.rd.links.firstOrNull { offset in it.start until it.end } else null
        val had = pages.selShapeId != null || pages.selMarkId != null || pages.textSel != null
        clearPageSelection()
        if (link != null && !pen) { openUrl(link.url); return }
        if (had && !pen) return
        if (pen && !handSelected && prefs.penAuto && prefs.handleMode && offset >= 0) {
            val t = activeTool?.takeIf { it.isText } ?: toolOrNull(prefs.defaultPenTool)?.takeIf { it.isText } ?: Tool.HIGHLIGHT
            syncTextTool(t)
            val w = s.createAt(offset)
            if (w != null) selectPageMark(w)
            return
        }
        if (!pen || toolFor(true, false) == null) setFullscreen(!fullscreen)
    }

    /** V34: Spoiler an dieser Stelle (kleine Kästchen: mit Toleranz). */
    private fun spoilerAt(s: DocSession, page: Int, ux: Float, uy: Float, tol: Float): Shape? =
        s.shapes.filter { it.page == page && open.pdfreader.ultimate.core.ShapeData.spoiler(it) && isVisible(s, it) }
            .map { it to it.distance(ux, uy) }.filter { it.second <= tol }.minByOrNull { it.second }?.first

    /** V34 (Punkt 3): Lösung des Spoilers in einer Karte am Kästchen zeigen. */
    fun revealSpoiler(sh: Shape) {
        clearPageSelection()
        val r = pages.shapeScreenRect(sh) ?: return
        spoiler.show(sh, r)
        DebugLog.i("Spoiler aufgedeckt: S.${sh.page + 1}")
    }

    override fun onLongPressText(page: Int, offset: Int) {
        val s = session ?: return
        val sp = MarkText.wordAt(s.rd.text, offset, false) ?: return
        if (sp.length <= 0) return
        clearPageSelection()
        pages.textSel = sp
        showTextBar(sp, true)
    }

    override fun onTextTool(tool: Tool, anchor: Int, focus: Int, tap: Boolean, pen: Boolean) {
        val s = session ?: return
        // V49 (Punkt 3): Funktionsmarker (Seitenansicht)
        if (tool.isFunc && !penButtonText && penButtonMark == null) {
            val sp = (if (tap) s.markAt(anchor)?.let { Span(it.start, it.end) } else null) ?: actionSpan(anchor, focus) ?: return
            FuncMarkers.run(this, tool, sp, true)
            return
        }
        if (penButtonText) {
            penButtonText = false; penSelectOnce = false
            val sp = (if (tap) s.markAt(anchor)?.let { Span(it.start, it.end) } else null) ?: actionSpan(anchor, focus) ?: return
            penTextAction(prefs.penButton, sp, true)
            return
        }
        penButtonMark?.let { t ->
            penButtonMark = null
            val m = withTextTool(t) { if (tap) s.createAt(anchor) else s.createFromDrag(anchor, focus) } ?: return
            if (prefs.handleMode) selectPageMark(m) else clearPageSelection()
            afterCreate(); return
        }
        if (tool == Tool.REDACT) {
            s.redactionSpan(anchor, focus)?.let { v4.redactText(it) }
            return
        }
        // V39 (Punkt 3): Text-Link – markierten Text verlinken (Tippen = Wort)
        if (tool == Tool.TEXT_LINK) {
            val sp = if (tap) MarkText.wordAt(s.rd.text, anchor, false) else s.snapped(anchor, focus)
            if (sp != null && sp.length > 0) v39.createTextLink(sp)
            return
        }
        if (tap) {
            // vorhandene Markierung antippen = auswählen (2× schnell = ganzer Satz, nochmals = Absatz)
            val ex = s.markAt(anchor) ?: s.markAt(anchor - 1)
            val now = android.os.SystemClock.uptimeMillis()
            if (ex != null) {
                if (pen && ex.id == lastPenTapId && now - lastPenTap < 450) { lastPenTap = now; expandMark(ex, true); showMarkBarPage(); return }
                lastPenTap = now; lastPenTapId = ex.id
                if (pages.selMarkId == ex.id) dialogs.markSheet(ex) else selectPageMark(ex)
                return
            }
            val had = pages.selMarkId != null || pages.selShapeId != null || pages.textSel != null
            clearPageSelection()
            if (!prefs.handleMode || (had && !pen)) return
            syncTextTool(tool)
            val w = s.createAt(anchor) ?: return
            lastPenTap = now; lastPenTapId = w.id
            selectPageMark(w); afterCreate(); return
        }
        syncTextTool(tool)
        val m = s.createFromDrag(anchor, focus) ?: return
        if (prefs.handleMode) selectPageMark(m) else clearPageSelection()
        afterCreate()
    }

    /** V20 (Video 5b): Tipp auf weiße Fläche beendet das Markieren (Auswahl aufheben), markiert aber nichts. */
    override fun onTextBlank(pen: Boolean) {
        clearPageSelection()
        lastPenTapId = null
    }

    override fun tapBlank(pen: Boolean) {
        if (selection.active) { selection.clear(); barReflow.dismiss() }
        lastPenTapId = null
    }

    override fun onSmartArea(page: Int, rect: FloatArray, tool: Tool) {
        val s = session ?: return
        val st = styles.get(tool); val now = System.currentTimeMillis()
        s.addShape(Shape(PageView.newId(), ShapeKind.AREA, page, listOf(rect), st.color, opacity = min(st.opacity, 0.7f), width = 0f, author = prefs.author, created = now, modified = now))
        afterCreate()
    }

    override fun onInk(page: Int, stroke: FloatArray, tool: Tool, pressure: FloatArray?) {
        val s = session ?: return
        val st = styles.get(tool)
        // V16 intelligenter Stift: über Text → Textmarkierung (Xodo „Textmarkierung“), sonst Freihand („Tinte“)
        if (tool == Tool.SMART_PEN && smartPenMarkup(page, stroke, st)) return
        val pr = if (st.pressure && pressure != null && pressure.size * 2 >= stroke.size) pressure else null
        val now = System.currentTimeMillis()
        val li = lastInk
        val prev = li?.let { s.shape(it.first) }
        if (li != null && prev != null && li.third == tool && prev.page == page && now - li.second < 2500 &&
            prev.color == st.color && prev.width == st.width && prev.opacity == st.opacity) {
            val old = open.pdfreader.ultimate.core.ShapeData.pressure(prev)
            val data = if (old == null && pr == null) prev.data else open.pdfreader.ultimate.core.ShapeData.withPressure(prev.data,
                (old ?: prev.pts.map { FloatArray(it.size / 2) { 0.5f } }) + listOf(pr ?: FloatArray(stroke.size / 2) { 0.5f }))
            s.updateShape(prev, prev.copy(pts = prev.pts + listOf(stroke), data = data))
        } else {
            val sh = Shape(PageView.newId(), ShapeKind.INK, page, listOf(stroke), st.color, null, st.opacity, st.width, author = prefs.author,
                created = now, modified = now, highlighter = tool == Tool.MARKER,
                data = if (pr != null) open.pdfreader.ultimate.core.ShapeData.withPressure("", listOf(pr)) else "")
            s.addShape(sh)
            lastInk = Triple(sh.id, now, tool)
            return
        }
        lastInk = Triple(li.first, now, tool)
    }

    /** V16: Strich des intelligenten Stifts liegt überwiegend auf Text → Textmarkierung des gewählten Typs. */
    private fun smartPenMarkup(page: Int, stroke: FloatArray, st: ToolStyle): Boolean {
        val s = session ?: return false
        if (stroke.size < 4 || (s.charsByPage.getOrNull(page)?.isEmpty() ?: true)) return false
        var hits = 0; var total = 0; var lo = Int.MAX_VALUE; var hi = -1
        var k = 0
        while (k < stroke.size - 1) {
            total++
            val off = pages.charOffsetAt(page, stroke[k], stroke[k + 1], strict = true)
            if (off >= 0) { hits++; lo = min(lo, off); hi = max(hi, off) }
            k += 2
        }
        if (total == 0 || hi < 0 || hits * 10 < total * 6) return false
        val type = try { MarkType.valueOf(st.markType) } catch (_: Exception) { MarkType.HIGHLIGHT }
        val span = s.snapped(lo, hi) ?: return false
        val m = dialogs.createMark(span, type, st.markColor) ?: return false
        s.marks.firstOrNull { it.id == m.id }?.let { cur -> if (kotlin.math.abs(cur.opacity - st.markOpacity) > 0.004f) s.update(cur, cur.copy(opacity = st.markOpacity)) }
        DebugLog.i("Intelligenter Stift → ${type.label()}")
        return true
    }

    override fun onShapeCreated(s0: Shape, tool: Tool) {
        val s = session ?: return
        var sh = s0.copy(author = prefs.author)
        tool.measure?.let { k -> sh = sh.copy(data = open.pdfreader.ultimate.core.Measure.data(k, prefs.measureUnit, prefs.measureScale), fill = null) }
        // V16: Notizsymbol und Textausrichtung aus dem Werkzeugstil
        if (sh.kind == ShapeKind.NOTE || sh.kind == ShapeKind.FREETEXT) sh = xodo.applyTo(sh, xodo.styleOf(sh).let { cur -> val ts = styles.get(tool); cur.copy(icon = ts.icon, hAlign = ts.hAlign, vAlign = ts.vAlign,
            rich = ts.rich, bold = ts.bold, italic = ts.italic, underline = ts.underline) })
        // V17: Strichstil, Wolkenrand und Linienenden aus dem Werkzeugstil
        if (tool.measure == null && tool != Tool.REDACT_AREA && sh.kind in setOf(ShapeKind.RECT, ShapeKind.ELLIPSE, ShapeKind.POLYGON, ShapeKind.CLOUD, ShapeKind.LINE, ShapeKind.ARROW, ShapeKind.POLYLINE))
            sh = xodo.applyTo(sh, xodo.styleOf(sh).let { cur -> val ts = styles.get(tool); cur.copy(dash = ts.dash, lineStart = ts.lineStart, lineEnd = ts.lineEnd) })
        if (sh.kind == ShapeKind.REDACT) { val st = styles.get(Tool.REDACT); sh = sh.copy(fill = st.fill ?: android.graphics.Color.BLACK, color = android.graphics.Color.BLACK, textColor = st.textColor, width = 0f) }
        // V38 (Video 5): Bereichsredaktion – aufgezogenes Rechteck wird zur Schwärzungs-Vormerkung
        if (tool == Tool.REDACT_AREA) { val st = styles.get(Tool.REDACT_AREA); sh = sh.copy(kind = ShapeKind.REDACT, pts = listOf(sh.bounds()), fill = st.fill ?: android.graphics.Color.BLACK,
            color = android.graphics.Color.BLACK, textColor = st.textColor, width = 0f, data = "") }
        // V34: Spoiler – gefülltes Kästchen in der Werkzeugfarbe, danach Lösung eingeben
        if (tool == Tool.SPOILER) sh = sh.copy(data = open.pdfreader.ultimate.core.ShapeData.asSpoiler(sh.data), fill = sh.color, width = 1f)
        s.addShape(sh)
        if (sh.kind == ShapeKind.REDACT) readerNotice(pages, tr("Schwärzung vorgemerkt. Endgültig: ⋮ → Formular, Unterschrift, Schwärzen → anwenden"), 4000) {
            setAction(tr("Jetzt anwenden")) { v4.redactApplyDialog() }
        }
        DebugLog.i("Form erstellt: ${open.pdfreader.ultimate.core.ShapeData.label(sh)} S.${sh.page + 1}")
        // V49 (Punkt 14): Text per Spracheingabe – erst aufnehmen und erkennen, dann wie „Text einfügen“
        if (tool.isVoice && sh.kind == ShapeKind.FREETEXT) { voice.start(sh, inline = tool == Tool.TEXT_INLINE_VOICE || prefs.textInline); afterCreate(); updatePolyBar(); return }
        // V36: „Text direkt einfügen“ schreibt immer direkt auf der Seite, „Text einfügen“ je nach gemerktem Modus
        if (sh.kind == ShapeKind.FREETEXT || sh.kind == ShapeKind.NOTE || sh.kind == ShapeKind.CARET || tool == Tool.SPOILER)
            dialogs.textDialog(sh, true, inline = when (tool) { Tool.TEXT_INLINE -> true; Tool.TEXT -> prefs.textInline; else -> false }, remember = tool == Tool.TEXT)
        // V38 (Video 6): Link – Ziel wählen (Website oder Seite)
        else if (sh.kind == ShapeKind.LINK) v4.linkDialog(sh, isNew = true)
        else if (prefs.autoSelectAnnot || tool.measure != null) selectShape(sh)
        afterCreate()
        updatePolyBar()
    }

    override fun onShapeEdited(before: Shape, after: Shape) {
        // V39: Träger-Form eines Formularfelds → Widget in der PDF verschieben bzw. Größe ändern
        if (pages.isFieldCarrier(before)) { v38.moveField(before, after); return }
        session?.updateShape(before, after); showShapeBar()
    }

    // V39 (Punkt 7): Ausschnitt als JPEG
    override fun snapshotMode(): Int = snapshot.mode
    // V40 (Punkt 5): Formularfelder an Textzeilen ausrichten
    override fun snapFieldRect(page: Int, rect: FloatArray): Pair<FloatArray, FloatArray>? = v40.snapFieldRect(page, rect)
    override fun onSnapshot(rect: android.graphics.RectF, lasso: FloatArray?) = snapshot.capture(rect, lasso)
    override fun onSnapshotTap(x: Float, y: Float) = snapshot.tap(x, y)
    // V49 (Punkt 4): Ausschnitt auch im Lesemodus
    override fun readSnapshotMode(): Int = if (pageMode) -1 else snapshot.readMode()
    override fun onReadSnapshot(rect: android.graphics.RectF, lasso: FloatArray?) = snapshot.captureRead(rect, lasso)

    /** V39 (Videos 1b, 2): langer Druck wählt Link oder Formularfeld aus – danach verschieben und Größe ändern. */
    override fun onLongPressObject(page: Int, ux: Float, uy: Float): Boolean {
        val s = session ?: return false
        if (inlineField.active) return false
        val tol = 10f / max(0.2f, (pages.screenRect(page)?.width() ?: 1f) / (s.pageBoxes[page].dispW))
        val link = s.shapes.filter { it.page == page && (it.kind == ShapeKind.LINK || it.kind == ShapeKind.TEXT_LINK || it.kind == ShapeKind.AUDIO_BTN) && isVisible(s, it) }
            .map { it to it.distance(ux, uy) }.filter { it.second <= tol }.minByOrNull { it.second }?.first
        if (link != null) { clearPageSelection(); selectShape(link); return true }
        val fw = s.fieldAt(page, ux, uy) ?: return false
        if (s.shapes.any { it.page == page && isVisible(s, it) && it.distance(ux, uy) <= 0f && it.kind != ShapeKind.AREA }) return false
        clearPageSelection(); v38.selectField(fw.first, fw.second)
        return true
    }
    override fun onMarkResize(markId: String, anchor: Int, focus: Int) {
        val s = session ?: return
        val m = s.marks.firstOrNull { it.id == markId } ?: return
        s.resize(m, anchor, focus)?.let { pages.selMarkId = it.id }
        showMarkBarPage()
    }
    override fun onTextSelection(span: Span?) { pages.textSel = span; if (span != null) showTextBar(span, true) else barPage.dismiss() }

    override fun onErase(page: Int, ux: Float, uy: Float, tol: Float, final: Boolean) {
        val s = session ?: return
        if (!erasing) { erasing = true; s.beginGroup() }
        val est = styles.get(Tool.ERASER).let { if (pages.erasingWithButton) it.copy(inkOnly = false, eraserPixel = false) else it }
        for (sh in s.shapes.filter { it.page == page && isVisible(s, it) }) {
            if (sh.kind == ShapeKind.INK) {
                if (est.eraserPixel) {
                    // V16 Pixelradierer: nur die Punkte im Radierkreis entfernen, Striche werden geteilt
                    val cut = Ink.erase(sh, ux, uy, tol)
                    if (cut != null) { if (cut.pts.isEmpty()) s.deleteShape(sh) else s.updateShape(sh, cut); erasedThisStroke.add(sh.id) }
                } else {
                    val i = sh.strokeAt(ux, uy, tol)
                    if (i >= 0) { val rest = sh.withoutStroke(i); if (rest == null) s.deleteShape(sh) else s.updateShape(sh, rest); erasedThisStroke.add(sh.id); pages.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                }
            } else if (!est.inkOnly && sh.distance(ux, uy) <= tol && erasedThisStroke.add(sh.id)) { s.deleteShape(sh); pages.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
        }
        if (!est.inkOnly) {
            val off = pages.charOffsetAt(page, ux, uy, strict = true)
            if (off >= 0) s.markAt(off)?.let { m -> if (erasedThisStroke.add(m.id)) s.delete(m) }
        }
        if (final) {
            s.endGroup(); erasing = false
            if (erasedThisStroke.isNotEmpty()) readerNotice(pages, tr("Radiert: {1}", erasedThisStroke.size)) { setAction(tr("Rückgängig")) { session?.undo() } }
            erasedThisStroke.clear()
        }
    }

    override fun onMultiSelect(ids: Set<String>, tap: Boolean) {
        val previous = pages.multiIds
        pages.multiIds = if (tap && ids.singleOrNull() in previous) previous - ids else previous + ids
        showMultiBar()
    }

    private fun showMultiBar() {
        val s = session ?: return
        val bounds = pages.multiSelectionRect() ?: run { barPage.dismiss(); return }
        val ids = pages.multiIds
        barKind = 4
        barPage.show(listOf(
            ActionPopup.Item(tr("Abflachen"), Ic.FLATTEN) { dialogs.flattenSelected(ids) },
            ActionPopup.Item(tr("Löschen"), Ic.TRASH) {
                MaterialAlertDialogBuilder(this).setTitle(tr("{1} Anmerkungen löschen?", ids.size))
                    .setNegativeButton(tr("Abbrechen"), null).setPositiveButton(tr("Löschen")) { _, _ ->
                        s.deleteMany(ids)
                        clearPageSelection()
                    }.show()
            },
            ActionPopup.Item(tr("Fertig"), Ic.CHECK) { clearPageSelection() },
        ), bounds)
    }

    override fun onPageChanged(page: Int) { updatePage(true); if (activeTool?.isSnapshot == true) snapshot.refreshImages() }
    override fun onUserScroll() {
        spoiler.dismiss()
        if (pages.selShapeId != null || pages.textSel != null) clearPageSelection()
        else if (pages.selMarkId != null && pages.visibleMarkRect() == null) clearPageSelection()
    }

    override fun onViewMoved() {
        if (inlineText.active) inlineText.move()
        if (inlineField.active) inlineField.move()
        if (spoiler.isShowing) spoiler.shownId?.let { id -> session?.shape(id)?.let { sh -> pages.shapeScreenRect(sh)?.let(spoiler::move) } }
        if (pages.selMarkId != null && !pages.editingMarkRange) {
            val visible = pages.visibleMarkRect()
            if (visible == null) clearPageSelection() else barPage.move(visible)
        } else repositionPageBar()
    }

    // ------------------------------------------------------------------ Auswahl in der Seitenansicht

    fun selectShape(sh: Shape) {
        selectedRedactions = emptySet()
        pages.selMarkId = null; pages.textSel = null
        pages.selShapeId = sh.id
        showShapeBar()
    }

    fun selectPageMark(m: Mark) {
        selectedRedactions = emptySet()
        pages.selShapeId = null; pages.textSel = null
        pages.selMarkId = m.id
        showMarkBarPage()
    }

    fun clearPageSelection() {
        if (::pages.isInitialized) spoiler.dismiss()
        selectedRedactions = emptySet()
        pages.selShapeId = null; pages.selMarkId = null; pages.textSel = null; pages.multiIds = emptySet()
        if (::pages.isInitialized && pages.fieldSel != null) pages.fieldSel = null
        // V38: Feld-Schnellmenü (gelb markiertes Feld) schließen, außer es wird gerade direkt ausgefüllt
        if (::pages.isInitialized && pages.activeField != null && !inlineField.active) { pages.activeField = null; pages.invalidate() }
        barPage.dismiss()
    }

    fun clearAllSelections() {
        if (::selection.isInitialized) selection.clear()
        barReflow.dismiss()
        clearPageSelection()
    }

    private var barKind = 0
    private fun repositionPageBar() {
        if (!barPage.isShowing) return
        when (barKind) { 1 -> showShapeBar(); 2 -> showMarkBarPage(); 3 -> pages.textSel?.let { showTextBar(it, true) }; 4 -> showMultiBar() }
    }

    fun showPendingRedactions(span: Span, shapes: List<Shape>) {
        val first = shapes.firstOrNull { it.page == currentPage() } ?: shapes.firstOrNull() ?: return
        if (!pageMode) setPageMode(true, targetOffset = span.start) else clearAllSelections()
        selectedRedactions = shapes.map { it.id }.toSet()
        pages.selShapeId = first.id
        if (pages.selectionRect() == null) {
            val box = first.pts.first()
            pages.scrollToUser(first.page, box[0], box[3])
        }
        pages.post { if (pages.selShapeId == first.id) showShapeBar() }
    }

    fun showShapeBar() {
        val s = session ?: return
        val sh = s.shape(pages.selShapeId) ?: run { barPage.dismiss(); return }
        val r = pages.selectionRect() ?: return
        barKind = 1
        if (sh.kind == ShapeKind.REDACT) {
            val ids = selectedRedactions.ifEmpty { setOf(sh.id) }
            val colors = listOf(android.graphics.Color.BLACK, android.graphics.Color.WHITE)
            val items = listOf(
                ActionPopup.Item(tr("Redigieren")) { v4.redactApplyDialog(ids) },
                ActionPopup.Item(tr("Stil"), Ic.SLIDERS) { dialogs.shapeStyleSheet(sh) },
                ActionPopup.Item(tr("Ersatztext"), Ic.TEXT_A) { dialogs.textDialog(sh, false) },
                ActionPopup.Item(tr("Löschen"), Ic.TRASH) { s.deleteMany(ids); clearPageSelection() },
                ActionPopup.Item(tr("Fertig"), Ic.CHECK) { clearPageSelection() },
            )
            barPage.show(items, r, colors, sh.fill ?: android.graphics.Color.BLACK) { color ->
                s.beginGroup()
                for (id in ids) s.shape(id)?.let { s.updateShape(it, it.copy(fill = color)) }
                s.endGroup()
                styles.set(Tool.REDACT, styles.get(Tool.REDACT).copy(fill = color))
                chrome.updateToolOptions()
                showShapeBar()
            }
            return
        }
        // V16: Schnellmenü wie Xodo (Stil, Kommentar/Text, Kopieren, Löschen, ⋮)
        val primary = ArrayList<ActionPopup.Item>()
        // V17: Ausfüllzeichen und Unterschriften haben in Xodo keinen Stil-Knopf
        val noStyle = open.pdfreader.ultimate.core.ShapeData.fillMark(sh) != null || sh.kind == ShapeKind.SIGNATURE || sh.kind == ShapeKind.TEXT_LINK
        if (!noStyle) primary.add(ActionPopup.Item(tr("Stil"), Ic.PALETTE) { dialogs.shapeStyleSheet(sh) })
        when {
            // V39: Text-Link – Ziel ändern, öffnen, eigene Farbe
            sh.kind == ShapeKind.TEXT_LINK -> {
                primary.add(ActionPopup.Item(tr("Link bearbeiten"), Ic.EDIT) { v4.linkDialog(sh, isNew = false) })
                primary.add(ActionPopup.Item(tr("Link öffnen"), Ic.OPEN_WITH) { v4.followLink(sh) })
                primary.add(ActionPopup.Item(tr("Farbe"), Ic.PALETTE) { v39.textLinkColor(sh) })
            }
            // V38: Link, Anhang, Audio – eigene Schnellmenüs wie Xodo
            sh.kind == ShapeKind.LINK -> {
                primary.add(ActionPopup.Item(tr("Link bearbeiten"), Ic.EDIT) { v4.linkDialog(sh, isNew = false) })
                primary.add(ActionPopup.Item(tr("Link öffnen"), Ic.OPEN_WITH) { v4.followLink(sh) })
            }
            // V40 (Punkt 10): Audio-Button – abspielen, Audio wählen, Beschriftung
            sh.kind == ShapeKind.AUDIO_BTN -> {
                primary.add(0, ActionPopup.Item(tr("Abspielen"), Ic.SPEAKER) { v40.playButton(sh) })
                primary.add(ActionPopup.Item(tr("Audio wählen"), Ic.EDIT) { v40.chooseAudio(sh) })
                primary.add(ActionPopup.Item(tr("Beschriftung"), Ic.TEXT_A) { v40.labelDialog(sh) })
            }
            sh.kind == ShapeKind.SOUND -> {
                primary.add(0, ActionPopup.Item(tr("Abspielen"), Ic.SPEAKER) { media.play(sh) })
                primary.add(ActionPopup.Item(tr("Exportieren"), Ic.EXPORT) { media.export(sh) })
            }
            sh.kind == ShapeKind.ATTACH -> {
                primary.add(0, ActionPopup.Item(if (media.isAudio(sh)) tr("Abspielen") else tr("Öffnen"), if (media.isAudio(sh)) Ic.SPEAKER else Ic.OPEN_WITH) { media.open(sh) })
                primary.add(ActionPopup.Item(tr("Exportieren"), Ic.EXPORT) { media.export(sh) })
            }
            sh.kind == ShapeKind.FREETEXT && open.pdfreader.ultimate.core.ShapeData.dateFormat(sh) != null -> primary.add(ActionPopup.Item(tr("Datum bearbeiten"), Ic.EDIT) { v4.editDate(sh) })
            open.pdfreader.ultimate.core.ShapeData.spoiler(sh) -> primary.add(ActionPopup.Item(tr("Lösung bearbeiten"), Ic.EDIT) { dialogs.textDialog(sh, false) })
            else -> when (sh.kind) {
            ShapeKind.FREETEXT, ShapeKind.CARET -> primary.add(ActionPopup.Item(tr("Text bearbeiten"), Ic.EDIT) { dialogs.textDialog(sh, false) })
            ShapeKind.NOTE -> primary.add(ActionPopup.Item(tr("Notiz öffnen"), Ic.COMMENT) { dialogs.textDialog(sh, false) })
            else -> primary.add(ActionPopup.Item(tr("Kommentar"), Ic.COMMENT) { dialogs.textDialog(sh, false) })
            }
        }
        primary.add(ActionPopup.Item(tr("Kopieren"), Ic.COPY) { clipboardShape = sh; readerNotice(pages, tr("Kopiert · Menü ⋮ → „Anmerkung einfügen“")); updateUi() })
        primary.add(ActionPopup.Item(tr("Löschen"), Ic.TRASH) {
            s.deleteShape(sh)
            clearPageSelection()
            readerNotice(pages, tr("{1} gelöscht", open.pdfreader.ultimate.core.ShapeData.label(sh)), 4000) { setAction(tr("Rückgängig")) { s.undo() } }
        })
        val more = listOf(
            // V17 (Xodo ⋮): „Duplizieren“ legt eine Kopie leicht versetzt daneben
            ActionPopup.Item(tr("Duplizieren"), Ic.COPY) { duplicateShape(sh) },
            ActionPopup.Item(tr("Abflachen"), Ic.FLATTEN) { dialogs.flattenSelected(setOf(sh.id)) },
            ActionPopup.Item(tr("Position"), Ic.MOVE) { dialogs.positionDialog(sh) },
            ActionPopup.Item(tr("Vorige Anmerkung"), Ic.BACK) { navigateAnnot(-1) },
            ActionPopup.Item(tr("Nächste Anmerkung"), Ic.CHEV_RIGHT) { navigateAnnot(1) },
            ActionPopup.Item(tr("Fertig"), Ic.CHECK) { clearPageSelection() },
        )
        barPage.showQuick(primary, more, r)
    }

    /** V38: Kopie eines Anhangs/einer Aufnahme verweist auf dieselbe eingebettete Datei („src“). */
    private fun mediaSource(sh: Shape): String = if (sh.kind == ShapeKind.ATTACH || sh.kind == ShapeKind.SOUND || (sh.kind == ShapeKind.AUDIO_BTN && open.pdfreader.ultimate.core.ShapeData.str(sh.data, "ref") == null))
        open.pdfreader.ultimate.core.ShapeData.with(sh.data, "src" to (open.pdfreader.ultimate.core.ShapeData.str(sh.data, "src") ?: sh.id)) else sh.data

    /** V38: Anhänge und Aufnahmen öffnen, abspielen, exportieren. */
    internal val media by lazy { MediaShapes(this) }

    /** V17: Anmerkung duplizieren (versetzt um 12 pt nach rechts unten) und auswählen. */
    fun duplicateShape(sh: Shape) {
        val s = session ?: return
        val now = System.currentTimeMillis()
        val n = sh.translate(12f, -12f).copy(id = PageView.newId(), created = now, modified = now, author = prefs.author, data = mediaSource(sh))
        s.addShape(n); selectShape(n)
        readerNotice(pages, tr("{1} dupliziert", open.pdfreader.ultimate.core.ShapeData.label(sh)))
    }

    fun showMarkBarPage() {
        val s = session ?: return
        val m = s.marks.firstOrNull { it.id == pages.selMarkId } ?: run { barPage.dismiss(); return }
        val r = pages.visibleMarkRect() ?: run { barPage.dismiss(); return }
        barKind = 2
        // V16: Schnellmenü wie Xodo – Reihe 1: Kopieren, Vorlesen, Suchen, ⋮ · Reihe 2: Stil, Notiz, Typ, Löschen
        val txt = MarkText.of(s.rd, m)
        val typeIcon = when (m.type) { MarkType.UNDERLINE -> Ic.UNDERLINE; MarkType.STRIKEOUT -> Ic.STRIKE; MarkType.SQUIGGLY -> Ic.SQUIGGLE; else -> Ic.HIGHLIGHTER }
        val primary = listOf(
            ActionPopup.Item(tr("Kopieren"), Ic.COPY) { copyText(markCopyText(m)) },
            ActionPopup.Item(tr("Vorlesen"), Ic.SPEAKER) { startSpeaking(m.start) },
            ActionPopup.Item(tr("Suchen"), Ic.SEARCH) { openSearch(txt.take(80)) },
            // V43 (E): „Übersetzen“ direkt als eigener Knopf (bisher nur unter ⋮)
            ActionPopup.Item(tr("Übersetzen"), Ic.TRANSLATE) { translateMark(m) },
            ActionPopup.Item(tr("Stil"), Ic.PALETTE) { xodo.forMark(m) },
            ActionPopup.Item(tr("Notiz"), Ic.COMMENT) { dialogs.markSheet(m) },
            ActionPopup.Item(tr("Typ: {1}", m.type.label()), typeIcon) { dialogs.typeMenu(m, pages) },
            ActionPopup.Item(tr("Löschen"), Ic.TRASH) {
                s.delete(m)
                clearPageSelection()
                readerNotice(pages, tr("Markierung gelöscht"), 4000) { setAction(tr("Rückgängig")) { s.undo() } }
            },
        )
        val more = listOfNotNull(
            ActionPopup.Item(tr("Satz")) { expandMark(m, true); showMarkBarPage() },
            ActionPopup.Item(tr("Absatz")) { val p = TextUnits.paragraph(s.rd, m.start, m.end); s.resize(m, p.start, p.end); showMarkBarPage() },
            ActionPopup.Item(tr("Teilen")) { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, txt), tr("Teilen"))) },
            ActionPopup.Item(tr("Websuche")) { TextActions.webSearch(this, txt) },
            // V27/V28: nur der Knopf, der etwas ändert; V29: maßgeblich ist die Anmerkung der Markierung selbst
            // (Vokabel → „In Originaltext umwandeln“, sonst „Zu Vokabel umwandeln“), da der Vokabel-Textmarker je Farbe entscheidet
            if (!Modules.learn) null else if (showsVocab(m)) ActionPopup.Item(TO_ORIGINAL) { originalMark(m) } else ActionPopup.Item(TO_VOCAB) { vocabMark(m) },
            ActionPopup.Item(tr("Markierten Text kopieren")) { copyText(txt) },
            ActionPopup.Item(tr("Vorige Anmerkung")) { navigateAnnot(-1) },
            ActionPopup.Item(tr("Nächste Anmerkung")) { navigateAnnot(1) },
            ActionPopup.Item(tr("Abflachen")) { dialogs.flattenSelected(setOf(m.id)) },
            ActionPopup.Item(tr("Fertig")) { clearPageSelection() },
        )
        barPage.showQuick(primary, more, r, firstRow = 4)
    }

    /**
     * Auswahlmenü für reinen Text (beide Ansichten).
     * V23 (PDF 11a/11b): dasselbe Symbolmenü in Seitenansicht (125 %) und Lesemodus; Inhalt und Reihenfolge in den
     * Einstellungen anpassbar (Allgemein › Auswahlmenü …). Standard: Kopieren, Markieren, Unterstreichen · ⋮ ·
     * Durchstreichen, Websuche, Schwärzen, Übersetzen.
     */
    fun showTextBar(sp: Span, page: Boolean) {
        session ?: return
        val bar = if (page) barPage else barReflow
        val r = if (page) pages.selectionRect() else selection.spanRect()
        if (r == null) { bar.dismiss(); return }
        barKind = 3
        val acts = SelMenu.load(this, if (page) SelMenu.PAGE else SelMenu.READ)
        val scale = if (page) 1.25f else 1f
        val icons = HashMap<ActionPopup.Item, android.graphics.drawable.Drawable>()
        val primary = acts.map { a -> ActionPopup.Item(a.label, a.icon ?: Ic.DOT) { runSelAction(a, sp, page) }.also { if (a.icon == null) icons[it] = SelMenu.drawable(this, a, Xo.TEXT, 22f * scale) } }
        // V45 (13b): Inhalt von „⋮“ je Ansicht einstellbar; (11) danach die freigegebenen Apps für markierten Text
        val more = SelMenu.more(this, if (page) SelMenu.PAGE else SelMenu.READ, acts).map { a -> ActionPopup.Item(a.label, a.icon) { runSelAction(a, sp, page) } } +
            TextApps.enabled(this).map { app -> ActionPopup.Item(app.label) { TextApps.send(this, app, MarkText.of(session!!.rd, listOf(sp))); closeTextSelection(page) } }
        bar.showQuick(primary, more, r, scale, icons)
    }

    /** V23 (Video 17): Auswahl im Lesemodus stammt vom langen Fingerdruck → neue Markierung wird gleich bestätigt. */
    var readSelFromFinger = false

    private fun closeTextSelection(page: Boolean) { if (page) clearPageSelection() else { selection.clear(); barReflow.dismiss() } }

    /** Befehl des Auswahlmenüs auf den ausgewählten Text anwenden. */
    fun runSelAction(a: SelMenu.Act, sp: Span, page: Boolean) {
        val s = session ?: return
        val txt = MarkText.of(s.rd, listOf(sp))
        when (a.id) {
            "copy" -> { copyText(txt); closeTextSelection(page) }
            "web" -> { TextActions.webSearch(this, txt); closeTextSelection(page) }
            "translate" -> TranslateSheet(this, txt).show()
            "redact" -> v4.redactText(sp)
            "insert" -> dialogs.caretDialog(sp, replace = false)
            "replace" -> dialogs.caretDialog(sp, replace = true)
            "sentence" -> { val n = TextUnits.sentence(s.rd.text, sp.start, sp.end); if (page) { pages.textSel = n; showTextBar(n, true) } else selection.selectText(n) }
            "paragraph" -> { val n = TextUnits.paragraph(s.rd, sp.start, sp.end); if (page) { pages.textSel = n; showTextBar(n, true) } else selection.selectText(n) }
            "speak" -> startSpeaking(sp.start)
            "find" -> openSearch(txt.take(80))
            "share" -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, txt), tr("Teilen")))
            // V46: KI-Assistent
            "ki_summary" -> { closeTextSelection(page); ki.summarizeSpan(sp) }
            "ki_ask" -> { closeTextSelection(page); ki.openPanel(span = sp) }
            else -> {
                val t = a.tool ?: return
                if (t.markType != null) markSelection(t, sp, page) else applyToolToSelection(t, sp, page)
            }
        }
    }

    /** Ausgewählten Text mit einem Textwerkzeug markieren. */
    fun markSelection(t: Tool, sp: Span, page: Boolean) {
        val s = session ?: return
        syncTextTool(t)
        val m = s.createFromDrag(sp.start, sp.end)
        if (page) { pages.textSel = null; if (m != null) selectPageMark(m) else barPage.dismiss() }
        else {
            val finger = readSelFromFinger
            readSelFromFinger = false
            selection.clear(); barReflow.dismiss()
            // V23 (Video 17): nach langem Fingerdruck gilt die Markierung sofort als bestätigt (nicht mehr ausgewählt)
            if (m != null && prefs.handleMode && !finger) selection.select(m)
        }
    }

    /** Rechteck (Benutzerkoordinaten, erste Seite) um den ausgewählten Text. */
    private fun selectionBounds(sp: Span): Pair<Int, FloatArray>? {
        val s = session ?: return null
        val (pg, qs) = open.pdfreader.ultimate.core.Geometry.quads(s.rd, sp.start, sp.end).entries.firstOrNull() ?: return null
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (q in qs) for (i in q.indices step 2) { x0 = min(x0, q[i]); x1 = max(x1, q[i]); y0 = min(y0, q[i + 1]); y1 = max(y1, q[i + 1]) }
        if (x0 > x1) return null
        return pg to floatArrayOf(x0 - 2f, y0 - 2f, x1 + 2f, y1 + 2f)
    }

    /**
     * V23: Werkzeug der Werkzeugleiste aus dem Auswahlmenü: Formen (Rechteck, Ellipse, Wolke, Linie …), Notiz, Textfeld,
     * Bild, Stempel, Unterschrift, Formularfelder usw. werden an bzw. um den ausgewählten Text gesetzt; Werkzeuge ohne
     * Bezug zur Auswahl (Stift, Radierer, Polygon …) werden aktiviert.
     */
    fun applyToolToSelection(t: Tool, sp: Span, page: Boolean) {
        val b = selectionBounds(sp)
        closeTextSelection(page)
        val placeable = t == Tool.IMAGE || t == Tool.STAMP || t == Tool.SIGNATURE || t.isFormField || t.fillMark != null || t == Tool.COMB || t == Tool.DATE || t == Tool.ATTACH || t == Tool.SOUND || t == Tool.AUDIO_BTN
        val shapeable = t.shape != null && t.shape != ShapeKind.INK && !t.isPoly && !placeable
        if (b == null || (!placeable && !shapeable)) { selectTool(t, announce = true); return }
        val (pg, r) = b
        if (!pageMode) setPageMode(true)
        if (placeable) { v4.place(t, pg, r, floatArrayOf(r[0], r[3])); return }
        val a0 = floatArrayOf(r[0], r[3]); val b0 = floatArrayOf(r[2], r[1])
        val small = t.shape == ShapeKind.NOTE || t.shape == ShapeKind.CARET
        pages.dragShape(t, pg, if (t.shape == ShapeKind.CARET) floatArrayOf(r[2] - 2f, (r[1] + r[3]) / 2f) else a0, b0, small)?.let { onShapeCreated(it, t) }
    }

    fun colorChoices(ink: Boolean = false): List<Int> {
        val inks = listOf(android.graphics.Color.BLACK, android.graphics.Color.rgb(21, 101, 192), android.graphics.Color.rgb(229, 57, 53), android.graphics.Color.rgb(46, 125, 50))
        return (styles.favorites + (if (ink) inks + Prefs.PALETTE.toList() else Prefs.PALETTE.toList())).distinctBy { it and 0xFFFFFF }
    }

    /** Zur vorherigen/nächsten Anmerkung (Dokumentreihenfolge). */
    fun navigateAnnot(dir: Int) {
        val s = session ?: return
        data class A(val page: Int, val y: Float, val x: Float, val id: String, val shape: Shape?, val mark: Mark?)
        val list = ArrayList<A>()
        for (m in s.marks) { val q = open.pdfreader.ultimate.core.Geometry.quads(s.rd, m.start, m.end).entries.firstOrNull() ?: continue; list.add(A(q.key, -q.value[0][1], q.value[0][0], m.id, null, m)) }
        for (sh in s.shapes) { val b = sh.bounds(); list.add(A(sh.page, -b[3], b[0], sh.id, sh, null)) }
        if (list.isEmpty()) return
        list.sortWith(compareBy({ it.page }, { it.y }, { it.x }))
        val cur = pages.selShapeId ?: pages.selMarkId ?: selection.selectedId
        var i = list.indexOfFirst { it.id == cur }
        i = if (i < 0) (if (dir > 0) 0 else list.size - 1) else (i + dir).mod(list.size)
        val a = list[i]
        if (a.shape != null && !pageMode) setPageMode(true)
        if (pageMode) {
            val b = a.shape?.bounds()
            if (b != null) pages.scrollToUser(a.page, b[0], b[3]) else a.mark?.let { m -> open.pdfreader.ultimate.core.Geometry.quads(s.rd, m.start, m.end)[a.page]?.firstOrNull()?.let { q -> pages.scrollToUser(a.page, q[0], q[1]) } }
            pages.post { if (a.shape != null) selectShape(a.shape) else a.mark?.let { selectPageMark(it) } }
        } else a.mark?.let { scrollToMark(it); reader.postDelayed({ selection.select(it) }, 250) }
    }

    fun pasteShape() {
        val s = session ?: return
        val c = clipboardShape ?: return
        val p = pages.currentPage
        val now = System.currentTimeMillis()
        val b = c.bounds()
        val box = s.pageBoxes[p]
        val dx = if (c.page == p) 12f else (box.llx + box.w / 2 - (b[0] + b[2]) / 2)
        val dy = if (c.page == p) -12f else (box.lly + box.h / 2 - (b[1] + b[3]) / 2)
        val n = c.translate(dx, dy).copy(id = PageView.newId(), page = p, created = now, modified = now, data = mediaSource(c))
        s.addShape(n); selectShape(n)
    }

    fun copyText(t: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Text", t))
        if (Build.VERSION.SDK_INT < 33) readerNotice(if (pageMode) pages else reader, tr("Kopiert"))
    }

    // ------------------------------------------------------------------ Suche

    private fun setupSearch() {
        val et = findViewById<EditText>(R.id.searchText)
        et.setOnEditorActionListener { _, a, ev -> if (a == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { runSearch(et.text.toString()); true } else false }
        findViewById<View>(R.id.searchNext).setOnClickListener { stepHit(1) }
        findViewById<View>(R.id.searchPrev).setOnClickListener { stepHit(-1) }
        findViewById<View>(R.id.searchList).setOnClickListener { dialogs.searchResults() }
        findViewById<View>(R.id.searchClose).setOnClickListener { closeSearch() }
        // V40 (Punkte 7, 8): Suchverlauf und X zum Löschen des Suchbegriffs
        v40.setupSearch()
    }

    /** V40: Treffer zurücksetzen, Suchleiste bleibt offen (X im Suchfeld). */
    fun clearSearchHits() {
        hits = emptyList(); hitIndex = -1
        adapter.hits = emptyList(); adapter.currentHit = null; refreshTransient()
        pages.searchHits = emptyList(); pages.currentHit = null
        findViewById<TextView>(R.id.searchCount).text = ""
    }

    fun openSearch(q: String? = null) {
        findViewById<View>(R.id.searchBar).visibility = View.VISIBLE
        val et = findViewById<EditText>(R.id.searchText)
        if (q != null) { et.setText(q); runSearch(q) }
        et.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(et, 0)
    }

    fun closeSearch() {
        v40.hideHistory()
        findViewById<View>(R.id.searchBar).visibility = View.GONE
        hits = emptyList(); hitIndex = -1
        adapter.hits = emptyList(); adapter.currentHit = null; refreshTransient()
        pages.searchHits = emptyList(); pages.currentHit = null
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(reader.windowToken, 0)
    }

    fun runSearch(q: String) {
        val s = session ?: return
        // V33: Suche braucht den Text der Lesemodus-Fassung
        if (!s.reflowReady) { needReflow { if (session === s) runSearch(q) }; return }
        hits = Search.find(s.rd, s.searchIndex(), q)
        DebugLog.i("Suche „$q“: ${hits.size} Treffer")
        // V40 (Punkt 7): Verlauf der PDF-Suche
        v40.hideHistory(); v40.remember(q)
        val spans = hits.map { Span(it.start, it.end) }
        adapter.hits = spans; pages.searchHits = spans
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(reader.windowToken, 0)
        hitIndex = -1
        if (hits.isEmpty()) {
            findViewById<TextView>(R.id.searchCount).text = "0"
            refreshTransient()
            Snackbar.make(reader, if (s.rd.length == 0) tr("Keine Textebene – Suche nicht möglich.") else tr("Nichts gefunden."), 2500).show()
            return
        }
        // erster Treffer ab aktueller Seite
        val cp = currentPage()
        hitIndex = hits.indexOfFirst { it.page >= cp }.let { if (it < 0) 0 else it }
        showHit()
    }

    fun stepHit(dir: Int) { if (hits.isEmpty()) return; hitIndex = (hitIndex + dir).mod(hits.size); showHit() }

    fun showHit(index: Int = hitIndex) {
        val h = hits.getOrNull(index) ?: return
        hitIndex = index
        val sp = Span(h.start, h.end)
        findViewById<TextView>(R.id.searchCount).text = "${index + 1}/${hits.size}"
        adapter.currentHit = sp; pages.currentHit = sp
        if (pageMode) {
            val s = session ?: return
            open.pdfreader.ultimate.core.Geometry.quads(s.rd, h.start, h.end)[h.page]?.firstOrNull()?.let { q -> pages.scrollToUser(h.page, q[0], q[1]) }
        } else { scrollToOffset(h.start); refreshTransient() }
    }

    // ------------------------------------------------------------------ Vorlesen

    private fun setupTts() {
        findViewById<View>(R.id.ttsPlay).setOnClickListener {
            val sp = speaker ?: return@setOnClickListener
            if (sp.speaking) sp.pause() else sp.resume()
        }
        findViewById<View>(R.id.ttsStop).setOnClickListener { speaker?.stop(); findViewById<View>(R.id.ttsBar).visibility = View.GONE }
        findViewById<TextView>(R.id.ttsRate).setOnClickListener { v ->
            val rates = floatArrayOf(0.8f, 1f, 1.25f, 1.5f, 2f)
            val nr = rates[(rates.indexOfFirst { it >= prefs.ttsRate - 0.01f } + 1).mod(rates.size)]
            prefs.ttsRate = nr
            (v as TextView).text = String.format(Locale.GERMANY, "%.1f×", nr).replace(".0×", ",0×")
            speaker?.let { it.rate = nr; if (it.speaking) { it.pause(); it.resume() } }
        }
    }

    fun startSpeaking(from: Int?) {
        val s = session ?: return
        if (!s.reflowReady) { needReflow { if (session === s) startSpeaking(from) }; return }
        if (s.rd.length == 0) { Snackbar.make(reader, tr("Keine Textebene zum Vorlesen."), 2500).show(); return }
        val sp = speaker ?: Speaker(this, { span ->
            adapter.speak = span; pages.speakSpan = span; refreshTransient()
            val current = session
            if (span != null && current != null) { if (pageMode) open.pdfreader.ultimate.core.Geometry.quads(current.rd, span.start, span.end).entries.firstOrNull()?.let { (p, q) -> if (p != pages.currentPage) pages.scrollToUser(p, q[0][0], q[0][1]) }
                else { val pi = current.rd.paraIndexAt(span.start); if (pi < lm.findFirstVisibleItemPosition() || pi > lm.findLastVisibleItemPosition()) scrollToOffset(span.start) } }
        }, { on -> findViewById<ImageButton>(R.id.ttsPlay).setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play) },
            ::showSpeechUnavailable).also { speaker = it }
        sp.rate = prefs.ttsRate
        sp.locale = Locale.forLanguageTag(prefs.ttsLang)
        val start = from ?: if (pageMode) s.charsByPage.getOrNull(pages.currentPage)?.firstOrNull() ?: 0
            else s.rd.paras.getOrNull(lm.findFirstVisibleItemPosition().coerceAtLeast(0))?.start ?: 0
        if (sp.unavailable || !sp.speak(s.rd, start)) {
            showSpeechUnavailable()
            return
        }
        findViewById<View>(R.id.ttsBar).visibility = View.VISIBLE
        findViewById<TextView>(R.id.ttsRate).text = String.format(Locale.GERMANY, "%.1f×", prefs.ttsRate)
    }

    private fun showSpeechUnavailable() {
        if (isFinishing || isDestroyed) return
        findViewById<View>(R.id.ttsBar).visibility = View.GONE
        MaterialAlertDialogBuilder(this).setTitle(tr("Vorlesen nicht möglich"))
            .setMessage(tr("Unter Android-Einstellungen → Bedienungshilfen → Text-in-Sprache-Ausgabe eine lokale Stimme für die gewählte Sprache installieren."))
            .setPositiveButton("OK", null).show()
    }

    // ------------------------------------------------------------------ DocSession.Listener

    override fun onMarksChanged(affected: Collection<Mark>) {
        val s = session ?: return
        adapter.setMarks(visibleMarks(s))
        val rd = s.rd
        val paras = HashSet<Int>()
        for (m in affected) for (sp in m.spans) for (pi in rd.paraIndexAt(sp.start)..rd.paraIndexAt(max(sp.start, sp.end - 1))) paras.add(pi)
        for (pi in paras) adapter.notifyItemChanged(pi, PAYLOAD_MARKS)
        pages.invalidateMarks()
        updateUi()
        selection.onMarksChanged()
        if (pages.selMarkId != null && s.marks.none { it.id == pages.selMarkId }) clearPageSelection()
    }

    override fun onShapesChanged() {
        val s = session ?: return
        pages.invalidate()
        if (pages.selShapeId != null && s.shape(pages.selShapeId) == null && pages.fieldSel?.id != pages.selShapeId) clearPageSelection()
        // V40: ausgewähltes Feld nach Rückgängig/Wiederholen der Verschiebung mitführen
        pages.fieldSel?.let { fs ->
            val f = s.fields.firstOrNull { PageView.FIELD_PREFIX + it.name == fs.id }
            val r = fs.pts[0]
            val same = f?.widgets?.any { w -> w.page == fs.page && kotlin.math.abs(minOf(w.rect[0], w.rect[2]) - r[0]) < 0.5f && kotlin.math.abs(minOf(w.rect[1], w.rect[3]) - r[1]) < 0.5f &&
                kotlin.math.abs(maxOf(w.rect[0], w.rect[2]) - r[2]) < 0.5f && kotlin.math.abs(maxOf(w.rect[1], w.rect[3]) - r[3]) < 0.5f } == true
            if (f == null) clearPageSelection()
            else if (!same && pages.selShapeId == fs.id) { barPage.dismiss(); clearPageSelection() }
        }
        updateUi()
    }

    override fun onSaveState(state: DocSession.SaveState, detail: String?) {
        updateSubtitle()
        val s = session ?: return
        if (!readerForeground || isFinishing || s in closingTabs) return
        if (state == DocSession.SaveState.NO_ACCESS && askedWriteAccess.add(s.source.uri.toString())) dialogs.writeAccessDialog(s)
        if (state == DocSession.SaveState.FAILED) Snackbar.make(reader, tr("Speichern fehlgeschlagen: {1}", detail ?: ""), 5000).show()
    }

    override fun onReloaded(message: String) {
        val s = session ?: return
        clearAllSelections()
        adapter.rd = s.rd
        adapter.articleStarts = s.rd.outline.filter { it.offset >= 0 }.map { s.rd.paraIndexAt(it.offset) }.toSet()
        adapter.setMarks(visibleMarks(s))
        applyStyle(keepPosition = true)
        // V19 (wie Xodo): nach dem Löschen von Seiten zurück in der Ansicht auf der neuen ersten Seite
        val target = pageAfterReload?.takeIf { s.lastStructureOk }?.coerceIn(0, (s.pageBoxes.size - 1).coerceAtLeast(0))
        pageAfterReload = null
        val cur = target ?: pages.currentPage
        pages.setDocument(s.pageBoxes, null)
        if (target != null && pageMode) pages.goToPage(target)
        lifecycleScope.launch {
            val f = s.buildRenderCopy()
            if (session !== s) return@launch
            pages.setRasterizer(f?.let { try { RasterizerFactory.create(it) } catch (_: Exception) { null } })
            if (pageMode) pages.goToPage(cur.coerceIn(0, (s.pageBoxes.size - 1).coerceAtLeast(0)))
        }
        if (target != null && !pageMode) reader.post { if (session === s) goToPage(target) }
        // Seitenzahl-Chip sofort mit der neuen Seitenanzahl („1 / 8“ wie Xodo)
        (if (pageMode) pages else reader).post { if (session === s) updatePage(true) }
        if (!s.reflowReady && !pageMode) {
            // V33: neue Lesemodus-Fassung nötig (z. B. Seiten gelöscht) – vorbereiten, solange Seitenansicht
            setPageMode(true)
            setPageMode(false)
        } else if (s.rd.length == 0 && !pageMode) setPageMode(true)
        buildToolRow()
        updateUi()
        readerNotice(if (pageMode) pages else reader, message, 3500) {
            if (s.structUndoLabel != null && !I18n.matches(message, "„{1}“ rückgängig gemacht.")) setAction(tr("Rückgängig")) { v4.undoStructure() }
        }
    }

    /** V33: nach der Vorbereitung in den Lesemodus wechseln (für diese Registerkarte), solange nichts dagegen spricht. */
    private var readingWhenReady: DocSession? = null

    /**
     * V33 (Punkt 4): Lesemodus bei Bedarf vorbereiten. Blockiert nicht: Leiste oben mit Fortschritt und „Abbrechen“,
     * Seitenansicht und Bearbeiten bleiben benutzbar; danach [then].
     */
    fun needReflow(then: () -> Unit = {}) {
        val s = session ?: return
        if (s.reflowReady) { then(); return }
        s.reflowProgress = { msg -> if (session === s) findViewById<TextView>(R.id.prepText).text = msg }
        val job = s.prepareReflow()
        syncPrepBar()
        lifecycleScope.launch {
            val ok = try { job.await() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; false }
            syncPrepBar()
            if (ok && session === s && s.reflowReady && !isFinishing) then()
        }
    }

    /**
     * V41 (PDF 2a/2b): Welche Seiten zu einem Gliederungspunkt gehören, ergibt sich aus dem Text der PDF. Bei großen PDFs
     * in der Seitenansicht wird er erst bei Bedarf vorbereitet – vorher kannte die Gliederung keine Textstellen, und
     * „Löschen“ meldete „keine ganzen Seiten zugeordnet“. Jetzt erst vorbereiten (mit Hinweis über offenen Dialogen).
     */
    fun withReadingText(what: String, then: () -> Unit) {
        val s = session ?: return
        if (s.reflowReady) { then(); return }
        var cancelled = false
        val wait = MaterialAlertDialogBuilder(this).setTitle(what)
            .setMessage(tr("Dafür wird der Text der PDF einmalig vorbereitet – bei großen PDFs einige Sekunden."))
            .setCancelable(false).setNegativeButton(tr("Abbrechen")) { _, _ -> cancelled = true }.show()
        lastTextWait = wait
        DebugLog.i("$what: Text der PDF wird vorbereitet")
        s.reflowProgress = { msg -> if (session === s) { findViewById<TextView>(R.id.prepText).text = msg; if (wait.isShowing) wait.setMessage(msg) } }
        val job = s.prepareReflow()
        syncPrepBar()
        lifecycleScope.launch {
            val ok = try { job.await() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; false }
            syncPrepBar()
            if (wait.isShowing) wait.dismiss()
            if (cancelled || session !== s || isFinishing) return@launch
            if (ok && s.reflowReady) then()
            else Toast.makeText(this@ReaderActivity, tr("Der Text der PDF konnte nicht vorbereitet werden."), Toast.LENGTH_LONG).show()
        }
    }
    /** Für Tests: zuletzt gezeigter Hinweis „… wird vorbereitet“. */
    var lastTextWait: androidx.appcompat.app.AlertDialog? = null
        private set

    /** Fortschrittsleiste der Lesemodus-Vorbereitung zur aktiven Registerkarte passend zeigen. */
    fun syncPrepBar() {
        val s = session
        val on = s != null && s.preparingReflow
        val bar = findViewById<View>(R.id.prepBar)
        if (on && bar.visibility != View.VISIBLE) findViewById<TextView>(R.id.prepText).text = tr("Lesemodus wird vorbereitet …")
        bar.visibility = if (on) View.VISIBLE else View.GONE
    }

    /** V33: Lesemodus nachträglich vorbereitet – Textmarkierungen sind jetzt zugeordnet, Darstellungskopie neu. */
    override fun onReflowReady(note: String?, renderChanged: Boolean) {
        val s = session ?: return
        syncPrepBar()
        clearAllSelections()
        adapter.rd = s.rd
        adapter.articleStarts = s.rd.outline.filter { it.offset >= 0 }.map { s.rd.paraIndexAt(it.offset) }.toSet()
        adapter.setMarks(visibleMarks(s))
        adapter.notifyDataSetChanged()
        pages.invalidateMarks()
        val cur = pages.currentPage
        // Darstellungskopie nur neu, wenn sie bisher Textmarkierungen enthielt (die zeichnet jetzt die App)
        if (renderChanged) lifecycleScope.launch {
            val f = s.buildRenderCopy()
            if (session !== s) return@launch
            pages.setRasterizer(f?.let { try { RasterizerFactory.create(it) } catch (_: Exception) { null } })
            if (pageMode) pages.goToPage(cur.coerceIn(0, (s.pageBoxes.size - 1).coerceAtLeast(0)))
        }
        updateUi()
        val msg = note ?: if (s.rd.length == 0) tr("Keine Textebene – Lesemodus nicht möglich.") else null
        if (msg != null) Snackbar.make(if (pageMode) pages else reader, msg, 6000).show()
    }

    /** V33: Gliederung im Speicher geändert – nur die davon abhängigen Teile auffrischen (kein Neuladen). */
    override fun onOutlineChanged(message: String) {
        val s = session ?: return
        val starts = s.rd.outline.filter { it.offset >= 0 }.map { s.rd.paraIndexAt(it.offset) }.toSet()
        if (starts != adapter.articleStarts) {
            adapter.articleStarts = starts
            if (!pageMode) applyStyle(keepPosition = true)
        }
        updateUi()
        if (!readerForeground || isFinishing) return
        readerNotice(if (pageMode) pages else reader, message, 3000) {
            if (s.structUndoLabel != null && !I18n.matches(message, "„{1}“ rückgängig gemacht.")) setAction(tr("Rückgängig")) { v4.undoStructure() }
        }
    }

    // ------------------------------------------------------------------ Navigation (Lesemodus)

    fun scrollToMark(m: Mark) = scrollToOffset(m.start, Span(m.start, m.end) to m.color)

    fun scrollToOffset(offset: Int, flash: Pair<Span, Int>? = null) {
        val s = session ?: return
        if (pageMode) {
            val p = s.rd.pageAt(offset)
            open.pdfreader.ultimate.core.Geometry.quads(s.rd, offset, min(s.rd.length, offset + 1))[p]?.firstOrNull()?.let { q -> pages.scrollToUser(p, q[0], q[1]) } ?: pages.goToPage(p)
            return
        }
        val pi = s.rd.paraIndexAt(offset)
        lm.scrollToPositionWithOffset(pi, reader.height / 6)
        reader.post {
            val tv = lm.findViewByPosition(pi) as? MarkTextView
            val l = tv?.layout
            if (tv != null && l != null) {
                val line = l.getLineForOffset((offset - tv.paraStart).coerceIn(0, tv.text.length))
                val y = tv.top + tv.totalPaddingTop + l.getLineTop(line)
                if (y > reader.height * 0.6f) reader.scrollBy(0, y - reader.height / 4)
            }
            if (flash != null) { adapter.flash = flash; refreshTransient(); reader.postDelayed({ adapter.flash = null; refreshTransient() }, 1500) }
            updatePage(true)
        }
    }

    fun goToPage(p: Int) {
        val s = session ?: return
        if (pageMode) pages.goToPage(p) else {
            val pi = s.rd.paras.indexOfFirst { it.page >= p }.let { if (it < 0) s.rd.paras.size - 1 else it }
            lm.scrollToPositionWithOffset(pi.coerceAtLeast(0), 0); reader.post { updatePage(true) }
        }
    }

    fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) { Toast.makeText(this, tr("Kein Browser gefunden"), Toast.LENGTH_SHORT).show() }
    }

    // ------------------------------------------------------------------ Lebenszyklus

    override fun onResume() {
        super.onResume()
        readerForeground = true
        // V49 (Punkt 17): laufende Bildschirmaufnahme anzeigen; (Punkt 6) frei platzierte Werkzeuge
        screenRec.onResume()
        floating.refresh()
        // V27: Modus „Vokabel“ – Wörterbuch im Hintergrund laden, damit neue Markierungen sofort die Grundform bekommen
        if (prefs.vocabMode && open.pdfreader.ultimate.core.Vocab.loaded == null)
            lifecycleScope.launch(Dispatchers.Default) { runCatching { open.pdfreader.ultimate.core.Vocab.dict(applicationContext) } }
        // V20: Werkzeugleiste und Thema können in den App-Einstellungen geändert worden sein
        if (::dock.isInitialized) {
            if (!toolBarVisible && activeTool != null) { activeTool = null; pages.cancelPolygon() }
            dock.update(toolBarVisible, fullscreen)
            applyPageTheme()
        }
        val s = session ?: return
        applyStyle(keepPosition = true)
        buildToolRow()
        updateUi()
        lifecycleScope.launch {
            if (!prefs.writePdf && s.hasPending) return@launch
            if (s.state == DocSession.SaveState.NO_ACCESS && DocSource.hasAllFiles() && s.source.path == null) {
                s.source.path = withContext(Dispatchers.IO) { DocSource.resolvePath(this@ReaderActivity, s.source.uri, -1) }
            }
            if (s.hasPending) s.saveBeforeLeaving() else s.reloadIfChanged()
        }
    }

    override fun onPause() {
        super.onPause()
        if (recorder.isRecording) recorder.stopRecording()
        if (inlineText.active) inlineText.commit()
        if (inlineField.active) inlineField.commit()
        readerForeground = false
        speaker?.pause()
        session?.let(::saveViewState)
        for (d in docs.toList()) {
            if (d.hasPending && d !in closingTabs) DocSession.scope.launch { d.saveBeforeLeaving() }
            if (d.opened) Recents.update(this, d.source, d.annotationCount)
        }
        if (docs.isNotEmpty()) persistTabs()
    }

    /** V23 (Akku): Im Hintergrund keine vorausgeladenen Seiten mehr rendern; Sichtbares wird beim Zurückkehren neu angefordert. */
    override fun onStop() {
        super.onStop()
        if (::pages.isInitialized) pages.queue.dropQueued()
        attach.pause()
    }

    /** V13: bei Speicherdruck scharfe Seitenbilder freigeben – sichtbare Seiten bleiben dank Vorschau/gehaltenem Bild stehen. */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) pages.queue.trimFullRes()
    }

    override fun onDestroy() {
        super.onDestroy()
        barReflow.dismiss(); barPage.dismiss()
        if (::selection.isInitialized) selection.dismissPopup()
        speaker?.shutdown()
        attach.release()
        if (isFinishing) {
            pages.queue.release()
            for (s in docs.toList()) { s.listener = null; Sessions.remove(s.source.uri.toString()); s.close() }
            docs.clear()
        }
    }

    companion object {
        /** V27/V28: Menüeinträge im Markierungsmenü */
        val TO_VOCAB: String get() = tr("Zu Vokabel umwandeln")
        val TO_ORIGINAL: String get() = tr("In Originaltext umwandeln")
        const val EXTRA_SOURCE = "source"
        /** V5: Werkzeug, das nach dem Öffnen gestartet wird (aus dem Werkzeugkasten der Startseite). */
        const val EXTRA_ACTION = "action"
        const val PAYLOAD_MARKS = ParaAdapter.PAYLOAD_MARKS
        /** Zwischenablage für Anmerkungen (Formen). */
        var clipboardShape: Shape? = null
    }
}

/** Offene Sitzungen (überleben Konfigurationswechsel). */
object Sessions {
    private val map = HashMap<String, DocSession>()
    fun get(k: String) = map[k]
    fun put(k: String, s: DocSession) { map[k] = s }
    fun remove(k: String) { map.remove(k) }
    /** V14: Anzahl offener Dokumente (Registerkarten-Kästchen auf dem Startbildschirm). */
    val size get() = map.size
    fun all() = map.values.toList()
}

@Suppress("unused") private fun unusedRect(r: RectF) = r
