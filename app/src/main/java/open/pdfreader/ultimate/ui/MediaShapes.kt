package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.tr
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import open.pdfreader.ultimate.core.Attachments
import open.pdfreader.ultimate.core.Shape
import open.pdfreader.ultimate.core.ShapeData
import open.pdfreader.ultimate.core.ShapeKind

/**
 * V38 (Videos 8 und 9): Schnellmenü-Aktionen für eigene Anhänge (Büroklammer) und Aufnahmen (Lautsprecher) –
 * Abspielen bzw. Öffnen und Exportieren über die vorhandene Anhang-Wiedergabe (Leiste unten, „Öffnen mit …“).
 */
internal class MediaShapes(private val a: ReaderActivity) {

    fun isAudio(sh: Shape) = sh.kind == ShapeKind.SOUND ||
        ShapeData.str(sh.data, "mime")?.startsWith("audio/") == true ||
        ShapeData.str(sh.data, "file")?.substringAfterLast('.', "")?.lowercase() in Attachments.AUDIO_EXT

    private fun withItem(sh: Shape, run: (Attachments.Item) -> Unit) {
        val s = a.session ?: return
        a.lifecycleScope.launch {
            val item = try { s.mediaItem(sh) } catch (_: Exception) { null }
            if (item == null) { Toast.makeText(a, tr("Datei des Anhangs nicht gefunden."), Toast.LENGTH_LONG).show(); return@launch }
            last = item
            run(item)
        }
    }

    fun play(sh: Shape) = withItem(sh) { a.session?.let { s -> a.attach.play(s, it) } }
    fun open(sh: Shape) = withItem(sh) { a.session?.let { s -> a.attach.open(s, it) } }
    fun export(sh: Shape) = withItem(sh) { a.session?.let { s -> a.attach.export(s, listOf(it)) } }

    companion object {
        /** Für Tests. */
        var last: Attachments.Item? = null
    }
}
