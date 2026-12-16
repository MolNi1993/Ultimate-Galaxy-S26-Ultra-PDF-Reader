package open.pdfreader.ultimate.io

import android.content.Context
import java.io.File

/**
 * V49 (Punkt 14): Spracherkennung offline mit whisper.cpp (libwhisper40) und dem mitgelieferten mehrsprachigen Modell
 * „base“ (q5_1). Sprachen der Spracheingabe: Deutsch, Französisch, Englisch (oder automatisch erkennen).
 * Das Modell liegt unkomprimiert in den Assets und wird beim ersten Gebrauch in den App-Speicher kopiert.
 */
object Whisper {
    const val RATE = 16000
    const val ASSET = "whisper/ggml-base-q5_1.bin"
    val LANGS = listOf("de", "fr", "en", "auto")

    /** Für Tests: Erkennung ersetzen (Abtastwerte, Sprache) → Text. */
    var testRecognizer: ((FloatArray, String) -> String?)? = null

    private var lib: Boolean? = null
    private var handle = 0L
    /** Zuletzt genutzte Rechenzeit in ms (Protokoll). */
    var lastMs = 0L
        private set

    @JvmStatic private external fun nInit(path: String): Long
    @JvmStatic private external fun nFree(handle: Long)
    @JvmStatic private external fun nCancel()
    @JvmStatic private external fun nTranscribe(handle: Long, pcm: FloatArray, lang: String, threads: Int, prompt: String?): ByteArray?
    @JvmStatic private external fun nInfo(): String

    private fun loadLib(): Boolean = lib ?: (try { System.loadLibrary("whisper40"); true } catch (e: Throwable) { DebugLog.w("Spracherkennung nicht verfügbar: $e"); false }).also { lib = it }

    /** Ist die Spracherkennung in dieser Installation vorhanden? */
    fun available(ctx: Context): Boolean = testRecognizer != null || (loadLib() && hasModel(ctx))

    private fun hasModel(ctx: Context) = try { ctx.assets.openFd(ASSET).use { it.length > 0 } } catch (_: Exception) {
        try { ctx.assets.open(ASSET).use { true } } catch (_: Exception) { false }
    }

    /** Modell im App-Speicher (einmal aus den Assets kopiert). */
    @Synchronized
    private fun modelFile(ctx: Context): File? {
        val f = File(File(ctx.noBackupFilesDir, "whisper").apply { mkdirs() }, ASSET.substringAfterLast('/'))
        val size = try { ctx.assets.openFd(ASSET).use { it.length } } catch (_: Exception) { -1L }
        if (f.exists() && (size < 0 || f.length() == size)) return f
        return try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            ctx.assets.open(ASSET).use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 16) } }
            if (!tmp.renameTo(f)) { tmp.delete(); null } else f.also { DebugLog.i("Sprachmodell bereitgestellt (${it.length() / 1_048_576} MB)") }
        } catch (e: Exception) { DebugLog.e("Sprachmodell kopieren", e); null }
    }

    /** 16-Bit-PCM (little-endian, 16 kHz mono) → Float-Abtastwerte. */
    fun floats(pcm16le: ByteArray): FloatArray {
        val n = pcm16le.size / 2
        return FloatArray(n) { i -> ((pcm16le[2 * i].toInt() and 0xFF) or (pcm16le[2 * i + 1].toInt() shl 8)).toShort() / 32768f }
    }

    /**
     * Erkennt [pcm16le] in der Sprache [lang] („de“, „fr“, „en“, „auto“). Blockiert – im Hintergrund aufrufen.
     * Liefert den Text (ohne führende Leerzeichen) oder null.
     */
    fun transcribe(ctx: Context, pcm16le: ByteArray, lang: String): String? {
        val pcm = floats(pcm16le)
        testRecognizer?.let { return it(pcm, lang)?.trim() }
        if (!loadLib()) return null
        val t0 = System.currentTimeMillis()
        val out = synchronized(this) {
            if (handle == 0L) {
                val f = modelFile(ctx) ?: return null
                handle = nInit(f.path)
                if (handle == 0L) { DebugLog.w("Sprachmodell konnte nicht geladen werden"); return null }
                DebugLog.i("Spracherkennung: ${nInfo()}")
            }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            nTranscribe(handle, pcm, if (lang in LANGS) lang else "auto", threads, null)
        } ?: return null
        lastMs = System.currentTimeMillis() - t0
        return String(out, Charsets.UTF_8).trim()
    }

    /** Laufende Erkennung abbrechen. */
    fun cancel() { if (lib == true) try { nCancel() } catch (_: Throwable) {} }

    /** Modell aus dem Speicher nehmen (z. B. bei wenig Arbeitsspeicher). */
    @Synchronized
    fun release() { if (handle != 0L) { nFree(handle); handle = 0L } }
}
