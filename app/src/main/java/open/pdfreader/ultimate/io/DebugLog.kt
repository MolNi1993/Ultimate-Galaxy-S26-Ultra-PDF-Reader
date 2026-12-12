package open.pdfreader.ultimate.io

import open.pdfreader.ultimate.i18n.tr
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import open.pdfreader.ultimate.BuildConfig
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug-Protokoll: pro Nutzung (App-Start) eine eigene .txt-Datei, die letzten 30 bleiben erhalten.
 * V25: abschaltbar (Einstellungen › Debug-Protokoll); Standard „auto“ = nur in den ersten 24 Stunden nach der Erstinstallation.
 */
object DebugLog {
    private const val KEEP = 30
    const val KEY_MODE = "debug_log_mode"
    const val WINDOW_MS = 24L * 60 * 60 * 1000
    private var file: File? = null
    private var writer: FileWriter? = null
    /** Protokolliert gerade? (aus = weder Datei noch Logcat) */
    @Volatile var enabled = false
        private set
    /** Automatik: Ende des 24-Stunden-Fensters. */
    @Volatile private var until = Long.MAX_VALUE
    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.GERMANY)
    val PUBLIC_DIR: String get() = BuildConfig.FOLDER_NAME
    /** Kennung in logcat. */
    const val LOG_TAG = "PDFReader"

    fun dir(ctx: Context) = File(ctx.filesDir, "logs").apply { mkdirs() }

    fun mode(ctx: Context): String =
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).getString(KEY_MODE, "auto") ?: "auto"

    /** Zeitpunkt der Erstinstallation (bleibt bei Updates gleich). */
    fun firstInstall(ctx: Context): Long = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).firstInstallTime
    } catch (_: Exception) { 0L }

    /** Soll bei diesem Modus jetzt protokolliert werden? */
    fun activeFor(mode: String, installedAt: Long, now: Long = System.currentTimeMillis()) = when (mode) {
        "on" -> true
        "off" -> false
        else -> installedAt > 0 && now < installedAt + WINDOW_MS
    }

    /** Zustand für die Einstellungen. */
    fun stateText(ctx: Context): String {
        val m = mode(ctx)
        val end = firstInstall(ctx) + WINDOW_MS
        val f = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY)
        return when {
            m == "on" -> tr("Läuft (immer an).")
            m == "off" -> tr("Ausgeschaltet – es wird nichts protokolliert. Vorhandene Protokolle bleiben einsehbar.")
            activeFor(m, firstInstall(ctx)) -> tr("Läuft automatisch bis {1} (24 Stunden nach der Erstinstallation).", f.format(Date(end)))
            else -> tr("Automatik abgelaufen (24 Stunden nach der Erstinstallation) – es wird nichts protokolliert. Für die Fehlersuche „Immer an“ wählen.")
        }
    }

    /** V25: Modus sofort anwenden (aus den Einstellungen). */
    @Synchronized
    fun applyMode(ctx: Context, mode: String) {
        if (enabled) write("I", "Protokollierung: $mode")
        stop()
        start(ctx, mode)
    }

    @Synchronized
    fun stop() {
        try { writer?.close() } catch (_: Exception) {}
        writer = null; file = null; enabled = false
    }

    @Synchronized
    fun start(ctx: Context, mode: String = mode(ctx)) {
        if (file != null) return
        val installed = firstInstall(ctx)
        until = if (mode == "auto") installed + WINDOW_MS else Long.MAX_VALUE
        enabled = activeFor(mode, installed)
        if (!enabled) { Log.i(LOG_TAG, "Debug-Protokoll aus ($mode)"); return }
        val d = dir(ctx)
        val name = "protokoll_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.GERMANY).format(Date()) + ".txt"
        file = File(d, name)
        writer = try { FileWriter(file!!, true) } catch (_: Exception) { null }
        d.listFiles { f -> f.name.startsWith("protokoll_") }?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
        val rt = Runtime.getRuntime()
        val dm = ctx.resources.displayMetrics
        i("=== ${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ===")
        i("Gerät: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT}")
        i("Display: ${dm.widthPixels}×${dm.heightPixels} px, ${dm.densityDpi} dpi; Speicher max ${rt.maxMemory() / 1048576} MB")
        i("Alle-Dateien-Zugriff: ${DocSource.hasAllFiles()}")
        i("Protokollierung: $mode" + if (mode == "auto") " (bis ${SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY).format(Date(until))})" else "")
    }

    fun i(msg: String) = write("I", msg)
    fun w(msg: String) = write("W", msg)
    fun e(msg: String, t: Throwable? = null) = write("E", msg + (t?.let { "\n" + stack(it) } ?: ""))

    fun stack(t: Throwable): String = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString()

    @Synchronized
    private fun write(level: String, msg: String) {
        if (!enabled) return
        if (System.currentTimeMillis() >= until) {
            try { writer?.apply { write("${ts.format(Date())} I Automatik: 24 Stunden nach der Erstinstallation abgelaufen – Protokoll endet.\n"); flush() } } catch (_: Exception) {}
            stop(); return
        }
        Log.println(if (level == "E") Log.ERROR else if (level == "W") Log.WARN else Log.INFO, LOG_TAG, msg)
        try {
            writer?.apply { write("${ts.format(Date())} $level $msg\n"); flush() }
        } catch (_: Exception) {}
    }

    fun current(): File? = file

    fun all(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.endsWith(".txt") }?.sortedByDescending { it.name } ?: emptyList()

    /** Kopie nach Download/<Ordner der App>/ (MediaStore, ohne Berechtigung). */
    fun saveToDownloads(ctx: Context, src: File, mime: String = "text/plain"): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, src.name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + PUBLIC_DIR)
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        ctx.contentResolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } }
        return uri
    }

    /** Absturzbericht schreiben (wird beim nächsten Start angezeigt). */
    fun installCrashHandler(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        val app = ctx.applicationContext
        Thread.setDefaultUncaughtExceptionHandler { th, ex ->
            try {
                e("ABSTURZ in Thread ${th.name}", ex)
                // Absturzbericht auch bei ausgeschaltetem Protokoll (nur Fehlermeldung, kein Ablauf)
                val f = File(dir(app), "absturz_" + SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.GERMANY).format(Date()) + ".txt")
                f.writeText("${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME}\n${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n\n" +
                    stack(ex) + "\n\n--- Protokoll ---\n" + (current()?.readText()?.takeLast(20000) ?: ""))
                app.getSharedPreferences("crash", Context.MODE_PRIVATE).edit().putString("pending", f.absolutePath).commit()
            } catch (_: Throwable) {}
            prev?.uncaughtException(th, ex)
        }
    }
}
