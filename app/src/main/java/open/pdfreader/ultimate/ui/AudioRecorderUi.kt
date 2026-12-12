package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.io.Blobs
import open.pdfreader.ultimate.io.DebugLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/**
 * V38 (Video 9): Audio aufnehmen wie Xodo – Stelle antippen, unten erscheint eine Aufnahmeleiste
 * (● aufnehmen / ■ beenden, ▶ abspielen, Zeit, ✓ einfügen, ✕ verwerfen). Eingefügt wird ein Lautsprecher, in der PDF
 * eine Ton-Anmerkung (16 Bit PCM mono, 22,05 kHz). Mikrofon nur nach Erlaubnis; nichts verlässt das Gerät.
 */
internal class AudioRecorderUi(private val a: ReaderActivity) {

    /** Quelle der Abtastwerte (16 Bit, little-endian) – austauschbar für Tests. */
    interface PcmSource { fun start(): Boolean; fun read(buf: ByteArray): Int; fun stop() }

    private class MicSource(private val rate: Int) : PcmSource {
        private var rec: AudioRecord? = null
        @SuppressLint("MissingPermission")
        override fun start(): Boolean {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
            val r = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
            r.startRecording(); rec = r; return true
        }
        override fun read(buf: ByteArray): Int = rec?.read(buf, 0, buf.size) ?: -1
        override fun stop() { rec?.let { try { it.stop() } catch (_: Exception) {}; it.release() }; rec = null }
    }

    companion object {
        const val RATE = 22050
        const val MAX_SECONDS = 600
        /** Für Tests: eigene Quelle statt Mikrofon. */
        var sourceFactory: (() -> PcmSource)? = null
        /** Für Tests: Mikrofon gilt als erlaubt. */
        var assumePermission = false
    }

    private val handler = Handler(Looper.getMainLooper())
    private var bar: View? = null
    private lateinit var recBtn: ImageView
    private lateinit var playBtn: ImageView
    private lateinit var okBtn: ImageView
    private lateinit var time: TextView
    private var page = 0
    private var at = floatArrayOf(0f, 0f)
    private val pcm = ByteArrayOutputStream()
    @Volatile private var recording = false
    private var worker: Thread? = null
    private var player: MediaPlayer? = null
    private var startedAt = 0L

    val showing get() = bar != null
    val isRecording get() = recording
    /** Aufgenommene Länge in Sekunden. */
    val seconds: Float get() = synchronized(pcm) { pcm.size() } / 2f / RATE

    private val tick = object : Runnable {
        override fun run() {
            updateTime()
            if (recording) {
                if (System.currentTimeMillis() - startedAt > MAX_SECONDS * 1000L) stopRecording()
                else handler.postDelayed(this, 200)
            }
        }
    }

    /** Werkzeug „Audio aufnehmen“: an dieser Stelle aufnehmen (fragt beim ersten Mal nach dem Mikrofon). */
    fun start(page: Int, at: FloatArray) {
        val granted = assumePermission || ContextCompat.checkSelfPermission(a, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            a.micGranted = { ok -> if (ok) start(page, at) else Toast.makeText(a, tr("Ohne Mikrofon-Erlaubnis keine Aufnahme."), Toast.LENGTH_LONG).show() }
            a.askMic.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        discard()
        this.page = page; this.at = at
        synchronized(pcm) { pcm.reset() }
        show()
    }

    private fun icon(ic: Ic, desc: String, click: () -> Unit) = Xo.iconButton(a, LineIcon(a, ic, Xo.TEXT, 22f), desc, 44f) { click() }

    private fun show() {
        val area = a.findViewById<FrameLayout>(R.id.documentArea)
        val d = a.resources.displayMetrics.density
        recBtn = ImageView(a).apply {
            contentDescription = tr("Aufnehmen"); tooltipText = tr("Aufnehmen"); scaleType = ImageView.ScaleType.CENTER
            background = Xo.ripple(a, borderless = true); setOnClickListener { if (recording) stopRecording() else startRecording() }
        }
        playBtn = ImageView(a).apply {
            setImageResource(R.drawable.ic_play); setColorFilter(Xo.TEXT); contentDescription = tr("Abspielen"); tooltipText = tr("Abspielen")
            scaleType = ImageView.ScaleType.CENTER; background = Xo.ripple(a, borderless = true); setOnClickListener { togglePlay() }
            layoutParams = LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt())
        }
        okBtn = icon(Ic.CHECK, tr("Einfügen")) { commit() } as ImageView
        val cancel = icon(Ic.CLOSE, tr("Verwerfen")) { discard() }
        time = TextView(a).apply { setTextColor(Xo.TEXT); textSize = 16f; setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0); text = "00:00" }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (2 * d).toInt())
            background = GradientDrawable().apply { setColor(ActionPopup.QUICK_BG); cornerRadius = 28 * d }
            elevation = 8 * d
            addView(recBtn, LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt()))
            addView(playBtn); addView(time); addView(okBtn); addView(cancel)
            contentDescription = tr("Aufnahmeleiste")
            isClickable = true
        }
        area.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (28 * d).toInt() })
        bar = row
        refresh()
    }

    private fun refresh() {
        if (bar == null) return
        val d = a.resources.displayMetrics.density
        recBtn.setImageDrawable(if (recording) GradientDrawable().apply { setColor(0xFFE44234.toInt()); cornerRadius = 3 * d; setSize((16 * d).toInt(), (16 * d).toInt()) }
            else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE44234.toInt()); setSize((18 * d).toInt(), (18 * d).toInt()) })
        recBtn.contentDescription = if (recording) tr("Aufnahme beenden") else tr("Aufnehmen")
        val has = seconds > 0.05f
        playBtn.alpha = if (has && !recording) 1f else 0.35f; playBtn.isEnabled = has && !recording
        okBtn.alpha = if (has || recording) 1f else 0.35f; okBtn.isEnabled = has || recording
        updateTime()
    }

    private fun updateTime() {
        if (bar == null) return
        val secs = if (recording) ((System.currentTimeMillis() - startedAt) / 1000).toInt() else seconds.toInt()
        time.text = String.format(Locale.GERMANY, "%02d:%02d", secs / 60, secs % 60)
    }

    fun startRecording() {
        stopPlay()
        val src = sourceFactory?.invoke() ?: MicSource(RATE)
        if (!src.start()) { Toast.makeText(a, tr("Mikrofon nicht verfügbar."), Toast.LENGTH_LONG).show(); return }
        synchronized(pcm) { pcm.reset() }
        recording = true
        startedAt = System.currentTimeMillis()
        worker = thread(name = tr("Audioaufnahme")) {
            val buf = ByteArray(4096)
            try {
                while (recording) {
                    val n = src.read(buf)
                    if (n > 0) synchronized(pcm) { pcm.write(buf, 0, n) } else if (n < 0) break
                }
            } finally { src.stop() }
        }
        handler.post(tick)
        refresh()
        DebugLog.i("Audioaufnahme gestartet")
    }

    fun stopRecording() {
        if (!recording) return
        recording = false
        worker?.join(1500); worker = null
        handler.removeCallbacks(tick)
        refresh()
        DebugLog.i("Audioaufnahme beendet: ${"%.1f".format(Locale.US, seconds)} s")
    }

    private fun togglePlay() {
        if (player != null) { stopPlay(); return }
        val f = File(a.cacheDir, "aufnahme_vorschau.wav")
        try {
            f.outputStream().use { out -> writeWav(out) }
            val mp = MediaPlayer()
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { stopPlay() }
            mp.prepare(); mp.start()
            player = mp
        } catch (e: Exception) { DebugLog.w("Vorschau nicht abspielbar: $e"); stopPlay() }
    }

    private fun stopPlay() { player?.let { try { it.release() } catch (_: Exception) {} }; player = null }

    private fun writeWav(out: java.io.OutputStream) {
        val data = synchronized(pcm) { pcm.toByteArray() }
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.size)
        }
        out.write(h.array()); out.write(data)
    }

    /** ✓: Aufnahme als Lautsprecher an der angetippten Stelle einfügen. */
    fun commit() {
        if (recording) stopRecording()
        val s = a.session ?: return discard()
        val le = synchronized(pcm) { pcm.toByteArray() }
        if (le.size < 2) { discard(); return }
        // PDF-Tonobjekte: 16 Bit mit Vorzeichen, big-endian
        val blob = Blobs.create(a, "pcm") { f ->
            f.outputStream().buffered().use { out -> var i = 0; while (i + 1 < le.size) { out.write(le[i + 1].toInt()); out.write(le[i].toInt()); i += 2 } }
        }
        val secs = seconds
        close()
        a.v38.addMedia(s, Tool.SOUND, page, at, ShapeData.with("", "lmk" to "sound", "blob" to blob, "rate" to RATE, "secs" to Math.round(secs * 10) / 10.0))
    }

    /** ✕: verwerfen und schließen. */
    fun discard() {
        if (recording) stopRecording()
        close()
    }

    private fun close() {
        stopPlay()
        handler.removeCallbacks(tick)
        bar?.let { (it.parent as? ViewGroup)?.removeView(it) }
        bar = null
        synchronized(pcm) { pcm.reset() }
    }
}
