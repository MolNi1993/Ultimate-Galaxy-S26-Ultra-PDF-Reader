package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.core.Attachments
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSession
import java.io.File
import java.util.Locale

/**
 * V33 (Punkte 2 und 3): Anhänge im Leser – Audio direkt abspielen (kleine Wiedergabeleiste, läuft beim Weiterlesen
 * weiter), andere Anhänge mit einer passenden App öffnen, alle oder ausgewählte Anhänge in einen Ordner exportieren.
 * Gehört ein Audio-Anhang zu einer Seite (Anmerkung auf der Seite oder Verweis wie „p. 8“ in der Beschreibung),
 * erscheint auf dieser Seite unten links ein Knopf zum Abspielen.
 */
internal class AttachmentsUi(private val a: ReaderActivity) {
    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var prepared = false
    var playing: Attachments.Item? = null
        private set
    private var playingSession: DocSession? = null
    private var seeking = false

    private val bar: View get() = a.findViewById(R.id.audioBar)
    private val playBtn: ImageButton get() = a.findViewById(R.id.audioPlay)
    private val title: TextView get() = a.findViewById(R.id.audioTitle)
    private val time: TextView get() = a.findViewById(R.id.audioTime)
    private val seek: SeekBar get() = a.findViewById(R.id.audioSeek)
    private val chip: TextView get() = a.findViewById(R.id.attachChip)

    private val tick = object : Runnable {
        override fun run() {
            updateProgress()
            if (player?.isPlaying == true) handler.postDelayed(this, 400)
        }
    }

    fun init() {
        playBtn.setOnClickListener { toggle() }
        a.findViewById<ImageButton>(R.id.audioStop).setOnClickListener { stop() }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) { if (fromUser) time.text = timeText(progress, sb.max) }
            override fun onStartTrackingTouch(sb: SeekBar) { seeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                seeking = false
                if (prepared) try { player?.seekTo(sb.progress) } catch (_: Exception) {}
            }
        })
    }

    /** Titel für Leiste und Knopf: Beschreibung („Piste 01 - p. 8 - La nomophobie“), sonst der Dateiname. */
    fun label(item: Attachments.Item) = item.desc.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
        ?: item.name.substringBeforeLast('.').ifBlank { item.name }

    // ------------------------------------------------------------------ Öffnen

    /** Antippen eines Anhangs: Audio abspielen, sonst mit einer anderen App öffnen. */
    fun open(s: DocSession, item: Attachments.Item) = if (item.isAudio) play(s, item) else openWith(s, item)

    fun play(s: DocSession, item: Attachments.Item, whenDone: (() -> Unit)? = null) {
        a.lifecycleScope.launch {
            val f = try { s.attachmentFile(item) } catch (e: Exception) {
                DebugLog.e("Anhang lesen", e); toast(tr("Anhang nicht lesbar: {1}", e.message ?: e.javaClass.simpleName)); return@launch
            }
            if (a.isFinishing) return@launch
            release()
            onEnd = whenDone
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                mp.setDataSource(f.absolutePath)
                mp.setOnPreparedListener { p ->
                    if (player !== p) return@setOnPreparedListener
                    prepared = true
                    seek.max = p.duration.coerceAtLeast(1)
                    p.start()
                    refreshButton(); handler.post(tick)
                }
                mp.setOnCompletionListener { refreshButton(); updateProgress(); ended() }
                mp.setOnErrorListener { _, what, extra ->
                    DebugLog.w("Wiedergabe-Fehler $what/$extra: ${item.name}")
                    toast(tr("„{1}“ lässt sich hier nicht abspielen – „Öffnen mit …“ versuchen.", item.name))
                    stop(); true
                }
                player = mp; prepared = false; playing = item; playingSession = s
                mp.prepareAsync()
            } catch (e: Exception) {
                DebugLog.w("Wiedergabe nicht möglich (${item.name}): $e")
                try { mp.release() } catch (_: Exception) {}
                player = null; playing = null; playingSession = null; ended()
                toast(tr("„{1}“ lässt sich hier nicht abspielen – „Öffnen mit …“ versuchen.", item.name))
                return@launch
            }
            DebugLog.i("Audio-Anhang: ${item.name} (${Attachments.sizeText(f.length())})")
            title.text = label(item)
            seek.progress = 0; seek.max = 1
            time.text = "0:00"
            bar.visibility = View.VISIBLE
            refreshButton()
            chip.visibility = View.GONE
        }
    }

    fun toggle() {
        val p = player ?: return
        if (!prepared) return
        try {
            if (p.isPlaying) p.pause() else { if (p.currentPosition >= p.duration - 200) p.seekTo(0); p.start(); handler.post(tick) }
        } catch (_: Exception) {}
        refreshButton()
    }

    /** Beim Verlassen des Lesers anhalten (kein Abspielen im Hintergrund). */
    fun pause() {
        try { if (prepared && player?.isPlaying == true) player?.pause() } catch (_: Exception) {}
        if (player != null) refreshButton()
    }

    fun stop() {
        release()
        bar.visibility = View.GONE
        a.session?.let { onPage(it, a.currentPage()) }
    }

    /** V40: Ende der Wiedergabe (fertig, angehalten, andere Datei) – für den Audio-Button (■ → ▶). */
    var onEnd: (() -> Unit)? = null
    private fun ended() { val e = onEnd; onEnd = null; e?.invoke() }
    val isPlaying: Boolean get() = try { prepared && player?.isPlaying == true } catch (_: Exception) { false }

    fun release() {
        ended()
        handler.removeCallbacks(tick)
        player?.let { try { it.release() } catch (_: Exception) {} }
        player = null; prepared = false; playing = null; playingSession = null
    }

    /** Wiedergabe gehört zu einer geschlossenen Registerkarte → beenden. */
    fun sessionClosed(s: DocSession) { if (playingSession === s) stop() }

    private fun refreshButton() {
        val on = try { player?.isPlaying == true } catch (_: Exception) { false }
        playBtn.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun updateProgress() {
        val p = player ?: return
        if (!prepared || seeking) return
        val pos = try { p.currentPosition } catch (_: Exception) { return }
        seek.progress = pos
        time.text = timeText(pos, seek.max)
    }

    private fun timeText(pos: Int, total: Int): String {
        fun t(ms: Int) = (ms / 1000).let { String.format(Locale.GERMANY, "%d:%02d", it / 60, it % 60) }
        return if (total > 1) "${t(pos)} / ${t(total)}" else t(pos)
    }

    fun openWith(s: DocSession, item: Attachments.Item) {
        a.lifecycleScope.launch {
            val f = try { s.attachmentFile(item) } catch (e: Exception) { toast(tr("Anhang nicht lesbar: {1}", e.message)); return@launch }
            try {
                val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                a.startActivity(Intent.createChooser(i, tr("„{1}“ öffnen mit", item.name)))
            } catch (e: Exception) {
                DebugLog.w("Anhang öffnen: $e")
                toast(tr("Keine App zum Öffnen von „{1}“ gefunden – „Exportieren“ speichert die Datei.", item.name))
            }
        }
    }

    fun menu(anchor: View, s: DocSession, item: Attachments.Item, before: () -> Unit = {}) {
        val pm = PopupMenu(a, anchor)
        if (item.isAudio) pm.menu.add(0, 0, 0, tr("Abspielen"))
        pm.menu.add(0, 1, 1, tr("Öffnen mit …"))
        pm.menu.add(0, 2, 2, tr("Exportieren …"))
        if (item.anyPage >= 0) pm.menu.add(0, 3, 3, tr("Zur Seite {1}", s.pageLabel(item.anyPage)))
        // V38 (PDF 7): Anhang aus der PDF löschen
        if (item.deletable) pm.menu.add(0, 4, 4, tr("Löschen …"))
        pm.setOnMenuItemClickListener {
            before()
            when (it.itemId) {
                0 -> play(s, item)
                1 -> openWith(s, item)
                2 -> export(s, listOf(item))
                3 -> a.goToPage(item.anyPage)
                4 -> confirmDelete(s, listOf(item))
            }
            true
        }
        pm.show()
    }

    // ------------------------------------------------------------------ Antippen auf der Seite, Knopf zur Seite

    /** Anhang-Anmerkung (Büroklammer, Lautsprecher, Medienfeld) an dieser Stelle der Seite. */
    fun hit(s: DocSession, page: Int, ux: Float, uy: Float, tol: Float): Attachments.Item? =
        s.attachmentsLoaded?.firstOrNull { it.page == page && it.rect?.let { r -> ux in r[0] - tol..r[2] + tol && uy in r[1] - tol..r[3] + tol } == true }

    /** Knopf „▶ …“ unten links, wenn zur sichtbaren Seite ein Audio-Anhang gehört. */
    fun onPage(s: DocSession, page: Int) {
        val items = s.attachmentsLoaded
        val here = items?.filter { it.isAudio && it.anyPage == page }.orEmpty()
        if (here.isEmpty() || (playingSession === s && here.any { it.id == playing?.id }) || a.isFinishing) { chip.visibility = View.GONE; return }
        chip.text = if (here.size == 1) "▶  ${label(here[0])}" else tr("▶  {1} Audiodateien zu dieser Seite", here.size)
        chip.setOnClickListener {
            if (here.size == 1) play(s, here[0])
            else {
                val labels = here.map { label(it) }.toTypedArray()
                MaterialAlertDialogBuilder(a).setTitle(tr("Audio zu Seite {1}", s.pageLabel(page)))
                    .setItems(labels) { _, i -> play(s, here[i]) }.setNegativeButton(tr("Abbrechen"), null).show()
            }
        }
        chip.visibility = View.VISIBLE
    }

    /** Nach dem Öffnen: Anhänge lesen, einmalig darauf hinweisen. */
    fun afterOpen(s: DocSession) {
        a.lifecycleScope.launch {
            val items = s.attachments()
            if (a.session !== s || a.isFinishing) return@launch
            onPage(s, a.currentPage())
            if (items.isEmpty() || s.attachmentsHinted) return@launch
            s.attachmentsHinted = true
            // V43 (D): Hinweis nur noch, wenn in den Einstellungen eingeschaltet
            if (!a.prefs.attachmentsHint) { DebugLog.i("Anhänge: ${items.size}, Hinweis aus"); return@launch }
            val audio = items.count { it.isAudio }
            val what = when {
                items.size == 1 && audio == 1 -> tr("eine Audiodatei")
                items.size == 1 -> tr("einen Anhang")
                audio == items.size -> tr("{1} Audiodateien", items.size)
                audio > 0 -> tr("{1} Anhänge, davon {2} Audio", items.size, audio)
                else -> tr("{1} Anhänge", items.size)
            }
            val anchor: View = if (a.pageMode) a.findViewById(R.id.pages) else a.reader
            Snackbar.make(anchor, tr("Diese PDF enthält {1}.", what), 6000)
                .setAction(tr("Anzeigen")) { a.chrome.panel(DocumentPanel.TAB_ATTACHMENTS) }.show()
        }
    }

    // ------------------------------------------------------------------ Exportieren

    /** Punkt 3: Anhänge exportieren – Auswahl (alle vorausgewählt), dann Speicherort. */
    fun exportDialog(s: DocSession) {
        a.lifecycleScope.launch {
            val items = s.attachments()
            if (a.isFinishing) return@launch
            if (items.isEmpty()) {
                MaterialAlertDialogBuilder(a).setTitle(tr("Anhänge exportieren")).setMessage(tr("Diese PDF enthält keine Anhänge."))
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            if (items.size == 1) { export(s, items); return@launch }
            val checked = BooleanArray(items.size) { true }
            val labels = items.map { i -> buildString {
                append(i.fileName)
                Attachments.sizeText(i.size).takeIf { it.isNotEmpty() }?.let { append(" · ").append(it) }
            } }.toTypedArray()
            lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("Anhänge exportieren ({1})", items.size))
                .setMultiChoiceItems(labels, checked) { _, i, on -> checked[i] = on }
                .setNegativeButton(tr("Abbrechen"), null)
                // V38 (PDF 7): ausgewählte Anhänge löschen
                .setNeutralButton(tr("Löschen …")) { _, _ ->
                    val chosen = items.filterIndexed { i, _ -> checked[i] }.filter { it.deletable }
                    if (chosen.isNotEmpty()) confirmDelete(s, chosen)
                }
                .setPositiveButton(tr("Exportieren")) { _, _ ->
                    val chosen = items.filterIndexed { i, _ -> checked[i] }
                    if (chosen.isNotEmpty()) export(s, chosen)
                }.show()
        }
    }

    /**
     * V38 (PDF 7): ausgewählte Anhänge aus der PDF löschen (nach Rückfrage). Die Datei wird umgebaut und neu geöffnet;
     * Rückgängig über den Pfeil bzw. ⋮ › „Rückgängig: Anhang gelöscht“.
     */
    fun confirmDelete(s: DocSession, items: List<Attachments.Item>, done: () -> Unit = {}) {
        if (items.isEmpty()) return
        val what = if (items.size == 1) "„${items[0].fileName}“" else tr("{1} Anhänge", items.size)
        lastDialog = MaterialAlertDialogBuilder(a).setTitle(tr("Anhang löschen?"))
            .setMessage(tr("{1} aus dieser PDF löschen? Rückgängig ist über den Pfeil möglich, solange die Datei geöffnet ist.", what))
            .setNegativeButton(tr("Abbrechen"), null)
            .setPositiveButton(tr("Löschen")) { _, _ -> delete(s, items, done) }
            .show()
    }

    fun delete(s: DocSession, items: List<Attachments.Item>, done: () -> Unit = {}) {
        if (playing?.let { p -> items.any { it.id == p.id } } == true) stop()
        a.lifecycleScope.launch {
            var n = 0
            val ok = s.restructure(if (items.size == 1) tr("Anhang gelöscht") else tr("{1} Anhänge gelöscht", items.size)) { doc -> n = Attachments.delete(doc, items.map { it.id }.toSet()) }
            DebugLog.i("Anhänge gelöscht: $n von ${items.size}")
            lastDeleted = if (ok) n else -1
            if (ok) toast(if (n == 1) tr("Anhang gelöscht.") else tr("{1} Anhänge gelöscht.", n))
            done()
        }
    }

    /** In den Standardordner (Einstellungen › Speicherort neuer Dateien) bzw. einen gewählten Ordner schreiben. */
    fun export(s: DocSession, items: List<Attachments.Item>) {
        SaveTarget.directDir(a, s.source.path)?.let { exportInto(s, items, it); return }
        a.folderPicked = { tree -> DocumentFile.fromTreeUri(a, tree)?.let { exportInto(s, items, it) } }
        a.pickFolder.launch(null)
    }

    fun exportInto(s: DocSession, items: List<Attachments.Item>, dir: DocumentFile) {
        a.lifecycleScope.launch {
            var n = 0
            val failed = ArrayList<String>()
            for (item in items) {
                try {
                    val name = withContext(Dispatchers.IO) { unique(dir, item.fileName) }
                    val target = if (dir.uri.scheme == "file") DocumentFile.fromFile(File(dir.uri.path!!, name).apply { createNewFile() })
                        else withContext(Dispatchers.IO) { dir.createFile(item.mimeType, name) } ?: throw java.io.IOException(tr("Datei nicht anlegbar"))
                    val out = withContext(Dispatchers.IO) { a.contentResolver.openOutputStream(target.uri, "wt") } ?: throw java.io.IOException(tr("nicht beschreibbar"))
                    out.buffered().use { s.writeAttachment(item, it) }
                    n++
                } catch (e: Exception) {
                    DebugLog.e("Anhang exportieren: ${item.name}", e)
                    failed.add(item.fileName)
                }
            }
            DebugLog.i("Anhänge exportiert: $n von ${items.size} nach ${dir.uri}")
            val where = dir.name?.let { tr(" in „{1}“", it) } ?: ""
            if (failed.isEmpty()) toast(if (n == 1) tr("Anhang gespeichert{1}.", where) else tr("{1} Anhänge gespeichert{2}.", n, where))
            else MaterialAlertDialogBuilder(a).setTitle(tr("Nicht alle Anhänge exportiert"))
                .setMessage(tr("Gespeichert: {1}{2}\nFehlgeschlagen: {3}", n, where, failed.joinToString(", "))).setPositiveButton("OK", null).show()
            lastExport = n
        }
    }

    private fun unique(dir: DocumentFile, name: String): String {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty() || it == name) "" else ".$it" }
        fun exists(n: String) = if (dir.uri.scheme == "file") File(dir.uri.path!!, n).exists() else dir.findFile(n) != null
        var n = name; var k = 2
        while (exists(n)) { n = "$base ($k)$ext"; k++ }
        return n
    }

    private fun toast(msg: String) { if (!a.isFinishing) Toast.makeText(a, msg, Toast.LENGTH_LONG).show() }

    companion object {
        /** für Tests */
        var lastDialog: androidx.appcompat.app.AlertDialog? = null
        var lastExport = -1
        var lastDeleted = -2
    }
}
