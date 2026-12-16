package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind
import open.pdfreader.ultimate.io.Blobs
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.Whisper
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * V49 (Punkt 14): „Text per Sprache einfügen“ und „Text per Sprache direkt einfügen“ – Kopien der beiden Textwerkzeuge,
 * der Text kommt aber aus der Spracheingabe. Nach dem Antippen erscheint unten die Aufnahmeleiste (nimmt sofort auf):
 * ■ beendet, die Sprache (DE · FR · EN · Auto) ist umschaltbar, ✕ verwirft. Erkannt wird offline (whisper.cpp, Modell
 * „base“); der Text erscheint dann wie bei „Text einfügen“ bzw. direkt auf der Seite. Die Aufnahme wird als
 * Audio-Anhang (AAC, .m4a) links neben dem Text in die PDF eingebettet.
 */
internal class VoiceTextUi(private val a: ReaderActivity) {

    companion object {
        const val RATE = Whisper.RATE
        const val MAX_SECONDS = 300
        private const val KEY_LANG = "voice_lang"
        /** Für Tests: eigene Quelle statt Mikrofon. */
        var sourceFactory: (() -> AudioRecorderUi.PcmSource)? = null
        /** Für Tests: Mikrofon gilt als erlaubt. */
        var assumePermission = false
        /** Zuletzt eingebetteter Anhang (für Tests). */
        var lastAttachment: Shape? = null

        fun langLabel(l: String) = when (l) { "de" -> "DE"; "fr" -> "FR"; "en" -> "EN"; else -> tr("Auto") }
    }

    private class MicSource(private val rate: Int) : AudioRecorderUi.PcmSource {
        private var rec: AudioRecord? = null
        @SuppressLint("MissingPermission")
        override fun start(): Boolean {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
            val r = try { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2) }
                catch (_: Exception) { return false }
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
            r.startRecording(); rec = r; return true
        }
        override fun read(buf: ByteArray): Int = rec?.read(buf, 0, buf.size) ?: -1
        override fun stop() { rec?.let { try { it.stop() } catch (_: Exception) {}; it.release() }; rec = null }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var bar: View? = null
    private lateinit var recBtn: ImageView
    private lateinit var time: TextView
    private lateinit var langBtn: TextView
    private lateinit var progress: ProgressBar
    private var shape: Shape? = null
    private var inline = false
    private val pcm = ByteArrayOutputStream()
    @Volatile private var recording = false
    private var worker: Thread? = null
    private var startedAt = 0L
    private var recognizing = false

    val showing get() = bar != null
    val isRecording get() = recording

    var lang: String
        get() = PreferenceManager.getDefaultSharedPreferences(a).getString(KEY_LANG, null)?.takeIf { it in Whisper.LANGS }
            ?: open.pdfreader.ultimate.i18n.I18n.lang.takeIf { it in setOf("de", "fr", "en") } ?: "auto"
        set(v) { PreferenceManager.getDefaultSharedPreferences(a).edit().putString(KEY_LANG, v).apply() }

    private val tick = object : Runnable {
        override fun run() {
            updateTime()
            if (recording) {
                if (System.currentTimeMillis() - startedAt > MAX_SECONDS * 1000L) finish()
                else handler.postDelayed(this, 200)
            }
        }
    }

    /** Neues (noch leeres) Textfeld [sh]: aufnehmen, erkennen, dann wie „Text einfügen“ weiter. */
    fun start(sh: Shape, inline: Boolean) {
        val granted = assumePermission || ContextCompat.checkSelfPermission(a, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            a.micGranted = { ok ->
                if (ok) start(sh, inline)
                else { dropShape(sh); Toast.makeText(a, tr("Ohne Mikrofon-Erlaubnis keine Spracheingabe."), Toast.LENGTH_LONG).show() }
            }
            a.askMic.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!Whisper.available(a)) {
            Toast.makeText(a, tr("Spracherkennung auf diesem Gerät nicht verfügbar – bitte tippen."), Toast.LENGTH_LONG).show()
            a.dialogs.textDialog(sh, true, inline = inline, remember = false)
            return
        }
        cancel()
        shape = sh; this.inline = inline
        synchronized(pcm) { pcm.reset() }
        show()
        startRecording()
    }

    private fun show() {
        val area = a.findViewById<FrameLayout>(R.id.documentArea)
        val d = a.resources.displayMetrics.density
        recBtn = ImageView(a).apply {
            contentDescription = tr("Aufnahme beenden"); tooltipText = tr("Aufnahme beenden"); scaleType = ImageView.ScaleType.CENTER
            background = Xo.ripple(a, borderless = true); setOnClickListener { if (recording) finish() else startRecording() }
        }
        time = TextView(a).apply { setTextColor(Xo.TEXT); textSize = 16f; setPadding((8 * d).toInt(), 0, (8 * d).toInt(), 0); text = "00:00" }
        langBtn = TextView(a).apply {
            setTextColor(Xo.ACCENT); textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0); background = Xo.ripple(a, radiusDp = 14f)
            contentDescription = tr("Sprache der Spracheingabe"); tooltipText = tr("Sprache der Spracheingabe")
            setOnClickListener { val l = Whisper.LANGS; lang = l[(l.indexOf(lang) + 1) % l.size]; refresh() }
        }
        progress = ProgressBar(a).apply { isIndeterminate = true; visibility = View.GONE }
        val ok = Xo.iconButton(a, LineIcon(a, Ic.CHECK, Xo.TEXT, 22f), tr("Fertig – Text erkennen"), 44f) { finish() }
        val cancel = Xo.iconButton(a, LineIcon(a, Ic.CLOSE, Xo.TEXT, 22f), tr("Verwerfen"), 44f) { discard() }
        val hint = TextView(a).apply { setTextColor(Xo.TEXT2); textSize = 13f; text = tr("Sprechen …"); id = android.R.id.text2; setPadding(0, 0, (6 * d).toInt(), 0) }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (2 * d).toInt())
            background = GradientDrawable().apply { setColor(ActionPopup.QUICK_BG); cornerRadius = 28 * d }
            elevation = 8 * d
            addView(recBtn, LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt()))
            addView(time); addView(hint)
            addView(progress, LinearLayout.LayoutParams((26 * d).toInt(), (26 * d).toInt()).apply { marginEnd = (6 * d).toInt() })
            addView(langBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (36 * d).toInt()))
            addView(ok); addView(cancel)
            contentDescription = tr("Spracheingabe")
            isClickable = true
        }
        area.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (28 * d).toInt() })
        bar = row
        refresh()
    }

    private fun refresh() {
        val b = bar ?: return
        val d = a.resources.displayMetrics.density
        recBtn.setImageDrawable(if (recording) GradientDrawable().apply { setColor(0xFFE44234.toInt()); cornerRadius = 3 * d; setSize((16 * d).toInt(), (16 * d).toInt()) }
            else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE44234.toInt()); setSize((18 * d).toInt(), (18 * d).toInt()) })
        recBtn.contentDescription = if (recording) tr("Aufnahme beenden") else tr("Aufnehmen")
        langBtn.text = langLabel(lang)
        progress.visibility = if (recognizing) View.VISIBLE else View.GONE
        b.findViewById<TextView>(android.R.id.text2)?.text = when { recognizing -> tr("Wird erkannt …"); recording -> tr("Sprechen …"); else -> "" }
        updateTime()
    }

    private fun updateTime() {
        if (bar == null) return
        val secs = if (recording) ((System.currentTimeMillis() - startedAt) / 1000).toInt() else (synchronized(pcm) { pcm.size() } / 2 / RATE)
        time.text = String.format(Locale.GERMANY, "%02d:%02d", secs / 60, secs % 60)
    }

    private fun startRecording() {
        val src = sourceFactory?.invoke() ?: MicSource(RATE)
        if (!src.start()) { Toast.makeText(a, tr("Mikrofon nicht verfügbar."), Toast.LENGTH_LONG).show(); discard(); return }
        synchronized(pcm) { pcm.reset() }
        recording = true
        startedAt = System.currentTimeMillis()
        worker = thread(name = "Spracheingabe") {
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
        DebugLog.i("Spracheingabe: Aufnahme gestartet ($lang)")
    }

    private fun stopRecording() {
        if (!recording) return
        recording = false
        worker?.join(1500); worker = null
        handler.removeCallbacks(tick)
    }

    /** ■ bzw. ✓: Aufnahme beenden, erkennen, Text einsetzen und die Aufnahme einbetten. */
    fun finish() {
        if (recognizing) return
        stopRecording()
        val sh = shape ?: return close()
        val audio = synchronized(pcm) { pcm.toByteArray() }
        if (audio.size < RATE / 2) { Toast.makeText(a, tr("Keine Aufnahme – nichts gesprochen?"), Toast.LENGTH_SHORT).show(); discard(); return }
        recognizing = true; refresh()
        val language = lang
        a.lifecycleScope.launch {
            val text = withContext(Dispatchers.Default) { try { Whisper.transcribe(a.applicationContext, audio, language) } catch (e: Throwable) { DebugLog.e("Spracherkennung", e); null } }
            recognizing = false
            DebugLog.i("Spracheingabe: ${audio.size / 2 / RATE} s → ${text?.length ?: -1} Zeichen (${Whisper.lastMs} ms)")
            val s = a.session
            if (s == null || bar == null) { close(); return@launch }
            close()
            embedAudio(sh, audio)
            if (text.isNullOrBlank()) Toast.makeText(a, tr("Nichts erkannt – der Text kann getippt werden."), Toast.LENGTH_LONG).show()
            a.dialogs.textDialog(s.shape(sh.id) ?: sh, true, inline = inline, initial = text.orEmpty(), remember = false)
        }
    }

    /** Aufnahme als Audio-Anhang (Büroklammer mit Lautsprecher) links neben dem Textfeld einbetten. */
    private fun embedAudio(sh: Shape, pcm16le: ByteArray) {
        val s = a.session ?: return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.GERMANY).format(Date())
        var name = tr("Spracheingabe") + "_$stamp.m4a"
        var mime = "audio/mp4"
        val blob = try {
            Blobs.create(a, "m4a") { f -> if (!toM4a(pcm16le, RATE, f)) throw IllegalStateException("AAC") }
        } catch (_: Exception) {
            name = name.removeSuffix(".m4a") + ".wav"; mime = "audio/wav"
            Blobs.create(a, "wav") { f -> f.outputStream().use { o -> writeWav(o, pcm16le) } }
        }
        val b = sh.bounds()
        val box = s.pageBoxes[sh.page]
        val sz = 16f
        val x0 = (b[0] - sz - 3f).coerceIn(box.llx, maxOf(box.llx, box.urx - sz))
        val y0 = (b[3] - sz).coerceIn(box.lly, maxOf(box.lly, box.ury - sz))
        val st = a.styles.get(Tool.ATTACH)
        val now = System.currentTimeMillis()
        val att = Shape(PageView.newId(), ShapeKind.ATTACH, sh.page, listOf(floatArrayOf(x0, y0, x0 + sz, y0 + sz)), st.color, opacity = st.opacity, width = 1f,
            text = name, author = a.prefs.author, created = now, modified = now,
            data = ShapeData.with("", "lmk" to "attach", "blob" to blob, "file" to name, "mime" to mime, "voice" to 1))
        s.addShape(att)
        lastAttachment = att
        DebugLog.i("Spracheingabe: Aufnahme eingebettet ($name)")
    }

    /** ✕: verwerfen – das leere Textfeld verschwindet wieder. */
    fun discard() {
        stopRecording()
        shape?.let { dropShape(it) }
        close()
    }

    /** Werkzeugwechsel o. Ä.: laufende Aufnahme verwerfen. */
    fun cancel() { if (bar != null || recording) discard() }

    private fun dropShape(sh: Shape) {
        val s = a.session ?: return
        s.shape(sh.id)?.let { if (it.text.isBlank()) { s.deleteShape(it); a.clearPageSelection() } }
    }

    private fun close() {
        Whisper.cancel()
        handler.removeCallbacks(tick)
        bar?.let { (it.parent as? ViewGroup)?.removeView(it) }
        bar = null
        recognizing = false
        shape = null
        synchronized(pcm) { pcm.reset() }
    }

    private fun writeWav(out: java.io.OutputStream, data: ByteArray) {
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + data.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.size)
        }
        out.write(h.array()); out.write(data)
    }

    /** 16-Bit-PCM (mono) → AAC-LC in MPEG-4 (.m4a), 64 kbit/s. */
    private fun toM4a(pcm: ByteArray, rate: Int, out: File): Boolean {
        var codec: MediaCodec? = null
        var mux: MediaMuxer? = null
        var started = false
        return try {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 64000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { codec = it }
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start()
            val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { mux = it }
            var track = -1; var pos = 0; var inputDone = false
            val info = MediaCodec.BufferInfo()
            val deadline = System.currentTimeMillis() + 60_000L
            while (System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i)!!; buf.clear()
                        val n = minOf(buf.remaining() and 1.inv(), pcm.size - pos)
                        val pts = pos.toLong() / 2 * 1_000_000L / rate
                        if (n <= 0) { c.queueInputBuffer(i, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { buf.put(pcm, pos, n); pos += n; c.queueInputBuffer(i, 0, n, pts, 0) }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = m.addTrack(c.outputFormat); m.start(); started = true }
                else if (o >= 0) {
                    val ob = c.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) { ob.position(info.offset); ob.limit(info.offset + info.size); m.writeSampleData(track, ob, info) }
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            started && out.length() > 0
        } catch (e: Throwable) { DebugLog.w("AAC: $e"); false }
        finally {
            try { codec?.stop() } catch (_: Throwable) {}; try { codec?.release() } catch (_: Throwable) {}
            try { if (started) mux?.stop() } catch (_: Throwable) {}; try { mux?.release() } catch (_: Throwable) {}
        }
    }
}
