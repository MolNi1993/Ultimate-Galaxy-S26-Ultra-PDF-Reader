package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.BuildConfig
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.io.DebugLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * V49 (Punkt 17): Bildschirmaufnahme wie die des Systems (MediaProjection): Abfrage des Systems (ganzer Bildschirm oder
 * eine App), Aufnahme als MP4 (H.264, auf Wunsch mit Mikrofon), Benachrichtigung mit „Beenden“. Gespeichert wird nach
 * Einstellungen › Speicherorte festlegen (Standard: Filme/<App-Ordner>).
 */
class ScreenRecordService : Service() {
    companion object {
        const val ACTION_STOP = "stop"
        private const val CHANNEL = "screen_record"
        private const val NOTE_ID = 4049
        @Volatile var running = false
            private set
        @Volatile var startedAt = 0L
            private set
        /** Fertige Aufnahme an die Oberfläche (Datei im App-Speicher) – sonst speichert der Dienst selbst. */
        var onFinished: ((File) -> Unit)? = null
        /** Zuletzt gespeicherter Ort (für Meldungen). */
        var lastSaved: Uri? = null
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var out: File? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopRecording(); return START_NOT_STICKY }
        val code = intent?.getIntExtra("code", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION") val data = intent?.getParcelableExtra<Intent>("data")
        val mic = intent?.getBooleanExtra("mic", false) == true && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (data == null || running) { stopSelf(); return START_NOT_STICKY }
        try {
            val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            startForeground(NOTE_ID, note(), type)
            start(code, data, mic)
        } catch (e: Exception) {
            DebugLog.e("Bildschirmaufnahme", e)
            main.post { Toast.makeText(this, tr("Bildschirmaufnahme nicht möglich: {1}", e.message ?: e.toString()), Toast.LENGTH_LONG).show() }
            cleanup(); stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun note(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, tr("Bildschirmaufnahme"), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, ScreenRecordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 2, it, PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_rec)
            .setContentTitle(tr("Bildschirmaufnahme läuft"))
            .setContentText(tr("Tippen auf „Beenden“ speichert das Video."))
            .setOngoing(true).setUsesChronometer(true).setWhen(System.currentTimeMillis())
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, tr("Beenden"), stop).build())
            .build()
    }

    private fun start(code: Int, data: Intent, mic: Boolean) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = mpm.getMediaProjection(code, data) ?: throw IllegalStateException(tr("keine Freigabe"))
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { main.post { stopRecording() } } }, main)
        val bounds = if (Build.VERSION.SDK_INT >= 30) getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
            else android.util.DisplayMetrics().let { dm -> @Suppress("DEPRECATION") getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(dm); android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels) }
        val dpi = resources.displayMetrics.densityDpi
        // längste Seite höchstens 1920 Pixel (sicher für die H.264-Kodierer), gerade Werte
        val scale = minOf(1f, 1920f / maxOf(bounds.width(), bounds.height()))
        val w = ((bounds.width() * scale).toInt() / 2) * 2
        val h = ((bounds.height() * scale).toInt() / 2) * 2
        val f = File(File(cacheDir, "bildschirmaufnahme").apply { mkdirs() }, "aufnahme_${System.currentTimeMillis()}.mp4")
        out = f
        val mr = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        if (mic) mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setOutputFile(f.path)
        mr.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (mic) { mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC); mr.setAudioEncodingBitRate(128_000); mr.setAudioSamplingRate(44_100) }
        mr.setVideoSize(w, h)
        mr.setVideoFrameRate(30)
        mr.setVideoEncodingBitRate(8_000_000)
        mr.prepare()
        recorder = mr
        display = p.createVirtualDisplay(tr("Bildschirmaufnahme"), w, h, (dpi * scale).toInt().coerceAtLeast(120), DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, mr.surface, null, null)
        mr.start()
        running = true; startedAt = System.currentTimeMillis()
        DebugLog.i("Bildschirmaufnahme gestartet: ${w}×$h, Mikrofon ${if (mic) "an" else "aus"}")
    }

    private fun stopRecording() {
        if (!running) { cleanup(); stopSelf(); return }
        running = false
        val ok = try { recorder?.stop(); true } catch (e: Exception) { DebugLog.w("Bildschirmaufnahme beenden: $e"); false }
        cleanup()
        val f = out
        out = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (ok && f != null && f.length() > 0) {
            DebugLog.i("Bildschirmaufnahme beendet: ${f.length() / 1024} KB")
            val cb = onFinished
            if (cb != null) main.post { cb(f) } else saveDirect(this, f)
        } else {
            f?.delete()
            main.post { Toast.makeText(this, tr("Die Bildschirmaufnahme ist leer (zu kurz?)."), Toast.LENGTH_LONG).show() }
        }
        stopSelf()
    }

    private fun cleanup() {
        try { display?.release() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        display = null; recorder = null; projection = null
    }

    override fun onDestroy() { if (running) stopRecording(); super.onDestroy() }
}

/** Speichert die fertige Aufnahme ohne Dateiauswahl (fester Ordner, neben der PDF, sonst Galerie). */
internal fun saveDirect(ctx: Context, f: File, besidePath: String? = null): Uri? {
    val name = tr("Bildschirmaufnahme") + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date()) + ".mp4"
    val uri = StorePlaces.direct(ctx, Tool.SCREEN_REC, name, "video/mp4", besidePath) ?: try { StorePlaces.media(ctx, name, "video/mp4") } catch (_: Exception) { null }
    if (uri == null) { DebugLog.w("Bildschirmaufnahme: kein Speicherort"); return null }
    return try {
        ctx.contentResolver.openOutputStream(uri, "w")!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        f.delete()
        ScreenRecordService.lastSaved = uri
        DebugLog.i("Bildschirmaufnahme gespeichert: $name")
        uri
    } catch (e: Exception) { DebugLog.e("Bildschirmaufnahme speichern", e); null }
}

/** Oberfläche im Leser: Start (Mikrofon ja/nein, Abfrage des Systems), roter Punkt mit Zeit, Beenden, Speichern. */
class ScreenRecordUi(private val a: ReaderActivity) {
    private var chip: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var mic = false
    private val tick = object : Runnable {
        override fun run() {
            val c = chip ?: return
            if (!ScreenRecordService.running) { if (System.currentTimeMillis() - shownAt > 4000) hideChip() else handler.postDelayed(this, 500); return }
            val secs = ((System.currentTimeMillis() - ScreenRecordService.startedAt) / 1000).toInt()
            c.text = String.format(Locale.GERMANY, "●  %02d:%02d", secs / 60, secs % 60)
            handler.postDelayed(this, 500)
        }
    }
    private var shownAt = 0L

    val recording get() = ScreenRecordService.running

    /** Werkzeug antippen: starten bzw. beenden. */
    fun toggle() { if (ScreenRecordService.running) stop() else ask() }

    private fun ask() {
        val sp = PreferenceManager.getDefaultSharedPreferences(a)
        val cb = CheckBox(a).apply { text = tr("Mikrofon mit aufnehmen"); isChecked = sp.getBoolean("screenrec_mic", false); setTextColor(Xo.TEXT) }
        val d = a.resources.displayMetrics.density
        val col = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0)
            addView(Xo.text(a, tr("Das System fragt gleich, ob der ganze Bildschirm oder nur eine App aufgenommen wird. Beenden: roten Punkt oben antippen, das Werkzeug erneut antippen oder „Beenden“ in der Benachrichtigung."), 15f, Xo.TEXT2, lines = 8))
            addView(cb)
        }
        MaterialAlertDialogBuilder(a).setTitle(tr("Bildschirmaufnahme")).setView(col)
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Starten")) { _, _ ->
                mic = cb.isChecked; sp.edit().putBoolean("screenrec_mic", mic).apply()
                if (mic && ContextCompat.checkSelfPermission(a, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    a.micGranted = { ok -> mic = ok; notifyThenStart() }
                    a.askMic.launch(Manifest.permission.RECORD_AUDIO)
                } else notifyThenStart()
            }.show()
    }

    private fun notifyThenStart() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(a, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !PreferenceManager.getDefaultSharedPreferences(a).getBoolean("screenrec_notify_asked", false)) {
            PreferenceManager.getDefaultSharedPreferences(a).edit().putBoolean("screenrec_notify_asked", true).apply()
            a.askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else afterNotifyAsk()
    }

    /** Nach der Frage nach Benachrichtigungen: Abfrage des Systems öffnen. */
    fun afterNotifyAsk() {
        val mpm = a.getSystemService(MediaProjectionManager::class.java)
        try { a.screenCapture.launch(mpm.createScreenCaptureIntent()) }
        catch (e: Exception) { DebugLog.e("Bildschirmaufnahme", e); Toast.makeText(a, tr("Bildschirmaufnahme nicht möglich: {1}", e.message ?: e.toString()), Toast.LENGTH_LONG).show() }
    }

    /** Ergebnis der Abfrage des Systems. */
    fun onPermission(code: Int, data: Intent?) {
        if (code != Activity.RESULT_OK || data == null) { DebugLog.i("Bildschirmaufnahme: abgelehnt"); return }
        ScreenRecordService.onFinished = { f -> finished(f) }
        ContextCompat.startForegroundService(a, Intent(a, ScreenRecordService::class.java).putExtra("code", code).putExtra("data", data).putExtra("mic", mic))
        showChip()
    }

    fun stop() { a.startService(Intent(a, ScreenRecordService::class.java).setAction(ScreenRecordService.ACTION_STOP)) }

    private fun finished(f: File) {
        ScreenRecordService.onFinished = null
        val name = tr("Bildschirmaufnahme") + "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date()) + ".mp4"
        val anchor = if (a.pageMode) a.pages else a.reader
        if (a.isFinishing || a.isDestroyed) { saveDirect(a.applicationContext, f); return }
        StorePlaces.create(a, Tool.SCREEN_REC, name, "video/mp4") { uri ->
            a.lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try { a.contentResolver.openOutputStream(uri, "w")!!.use { o -> f.inputStream().use { it.copyTo(o) } }; f.delete(); true }
                    catch (e: Exception) { DebugLog.e("Bildschirmaufnahme speichern", e); false }
                }
                ScreenRecordService.lastSaved = if (ok) uri else null
                a.readerNotice(anchor, if (ok) tr("Bildschirmaufnahme gespeichert: {1}", StorePlaces.where(a, Tool.SCREEN_REC).ifEmpty { name }) else tr("Speichern nicht möglich."), 5000) {
                    if (ok) setAction(tr("Öffnen")) {
                        try { a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (_: Exception) {}
                    }
                }
            }
        }
        hideChip()
    }

    private fun showChip() {
        val area = a.findViewById<FrameLayout>(R.id.documentArea) ?: return
        hideChip()
        val d = a.resources.displayMetrics.density
        val c = TextView(a).apply {
            text = "●  00:00"; setTextColor(0xFFFFFFFF.toInt()); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding((14 * d).toInt(), (6 * d).toInt(), (14 * d).toInt(), (6 * d).toInt())
            background = GradientDrawable().apply { setColor(0xE6E44234.toInt()); cornerRadius = 16 * d }
            elevation = 8 * d
            contentDescription = tr("Bildschirmaufnahme beenden"); tooltipText = tr("Bildschirmaufnahme beenden")
            setOnClickListener { stop() }
        }
        area.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (10 * d).toInt() })
        chip = c; shownAt = System.currentTimeMillis()
        handler.post(tick)
    }

    private fun hideChip() { handler.removeCallbacks(tick); chip?.let { (it.parent as? ViewGroup)?.removeView(it) }; chip = null }

    /** Leser kommt wieder in den Vordergrund: laufende Aufnahme anzeigen. */
    fun onResume() { if (ScreenRecordService.running && chip == null) { ScreenRecordService.onFinished = { f -> finished(f) }; showChip() } }
}
