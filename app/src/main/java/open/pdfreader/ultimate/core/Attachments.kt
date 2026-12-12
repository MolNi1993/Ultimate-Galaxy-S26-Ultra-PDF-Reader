package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import java.io.OutputStream
import java.util.Collections
import java.util.IdentityHashMap

/**
 * V33 (Punkte 2 und 3): Anhänge einer PDF – eingebettete Dateien des Dokuments (Namensbaum „EmbeddedFiles“, z. B. die
 * MP3-Tracks eines Lehrbuchs), Dateianhang-Anmerkungen (Büroklammer auf der Seite), Ton-Anmerkungen (Sound, als WAV)
 * und Medien von Bildschirm-/RichMedia-Anmerkungen. Nur eingebettete Daten – nichts wird aus dem Netz geladen.
 */
object Attachments {

    enum class Kind { FILE, ANNOT, SOUND, MEDIA }

    class Item internal constructor(
        /** stabil innerhalb einer geöffneten Datei: „ef:3“, „an:5:2“, „an:5:2:0“ */
        val id: String,
        val name: String,
        val desc: String,
        /** MIME-Typ laut PDF (z. B. „audio/mpeg“), sonst aus der Endung. */
        val mime: String?,
        /** Größe in Byte (laut PDF), −1 = unbekannt. */
        val size: Long,
        /** Seite der Anmerkung; −1 = Anhang des ganzen Dokuments. */
        val page: Int,
        /** Rechteck der Anmerkung in PDF-Koordinaten (llx, lly, urx, ury). */
        val rect: FloatArray?,
        val kind: Kind,
        internal val data: COSStream,
    ) {
        /** V38: Herkunft – Anmerkung (mit Untertyp) bzw. Dateispezifikation im Namensbaum – zum Löschen. */
        internal var annot: COSDictionary? = null
        internal var annotSub: String? = null
        internal var spec: COSDictionary? = null
        /** V38 (PDF 7): löschbar (eingebettete Datei, Anhang-, Ton- oder Medien-Anmerkung; nicht Links/Formularfelder). */
        val deletable: Boolean get() = spec != null || (annot != null && annotSub !in setOf("Link", "Widget"))
        /** Seite, auf die die Beschreibung verweist („Piste 01 - p. 8 - …“, „S. 12“); −1 = keine. */
        var refPage: Int = -1
            internal set
        val ext: String get() = name.substringAfterLast('.', "").lowercase()
        val isAudio: Boolean get() = kind == Kind.SOUND || mime?.startsWith("audio/") == true || ext in AUDIO_EXT
        val isVideo: Boolean get() = mime?.startsWith("video/") == true || ext in VIDEO_EXT
        /** Seite, zu der der Anhang gehört (Anmerkung oder Verweis in der Beschreibung). */
        val anyPage: Int get() = if (page >= 0) page else refPage
        /** Dateiname für Export/Öffnen (Ton-Anmerkungen werden als WAV geschrieben). */
        val fileName: String get() = if (kind == Kind.SOUND && ext != "wav") "$name.wav" else name
        val mimeType: String get() = when {
            kind == Kind.SOUND -> "audio/wav"
            !mime.isNullOrBlank() && mime.contains('/') -> mime
            else -> MIME_BY_EXT[ext] ?: "application/octet-stream"
        }
    }

    val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "amr", "mid", "midi", "wma", "3gp")
    val VIDEO_EXT = setOf("mp4", "m4v", "webm", "mkv", "mov", "avi")
    internal val MIME_BY_EXT = mapOf(
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "wav" to "audio/wav", "ogg" to "audio/ogg",
        "oga" to "audio/ogg", "opus" to "audio/opus", "flac" to "audio/flac", "amr" to "audio/amr", "mid" to "audio/midi",
        "midi" to "audio/midi", "mp4" to "video/mp4", "m4v" to "video/mp4", "webm" to "video/webm", "mkv" to "video/x-matroska",
        "mov" to "video/quicktime", "pdf" to "application/pdf", "txt" to "text/plain", "csv" to "text/csv", "html" to "text/html",
        "htm" to "text/html", "xml" to "text/xml", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
        "gif" to "image/gif", "webp" to "image/webp", "doc" to "application/msword", "xls" to "application/vnd.ms-excel",
        "ppt" to "application/vnd.ms-powerpoint", "zip" to "application/zip",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odt" to "application/vnd.oasis.opendocument.text", "epub" to "application/epub+zip",
    )

    private val EF = COSName.getPDFName("EF")
    private val UF = COSName.getPDFName("UF")
    private val DOS = COSName.getPDFName("DOS")
    private val MAC = COSName.getPDFName("Mac")
    private val UNIX = COSName.getPDFName("Unix")
    private val FS = COSName.getPDFName("FS")
    private val SOUND = COSName.getPDFName("Sound")
    private val EMBEDDED = COSName.getPDFName("EmbeddedFiles")
    private val DESC = COSName.getPDFName("Desc")
    private val KIDS = COSName.getPDFName("Kids")
    private val NAMES = COSName.getPDFName("Names")
    private val PARAMS = COSName.getPDFName("Params")
    private val SIZE = COSName.getPDFName("Size")

    /** Alle Anhänge; [labels] = Seitenbezeichnungen (für Verweise wie „p. 8“ auf gedruckte Seitenzahlen). */
    fun list(doc: PDDocument, labels: Array<String>? = null, log: (String) -> Unit = {}): List<Item> {
        val out = ArrayList<Item>()
        val seen = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
        // 1) Anhänge des Dokuments
        try {
            val names = deref(doc.documentCatalog.cosObject.getItem(NAMES)) as? COSDictionary
            val tree = names?.let { deref(it.getItem(EMBEDDED)) } as? COSDictionary
            val specs = ArrayList<Pair<String, COSDictionary>>()
            if (tree != null) walkNameTree(tree, specs, Collections.newSetFromMap(IdentityHashMap()), 0)
            for ((key, spec) in specs) {
                if (!seen.add(spec)) continue
                fromSpec("ef:${out.size}", spec, key, -1, null, Kind.FILE)?.also { it.spec = spec }?.let(out::add)
            }
        } catch (e: Exception) { log("Anhänge des Dokuments unlesbar: $e") }
        // 2) Anmerkungen mit Dateien oder Ton
        val pageCount = doc.numberOfPages
        for (pi in 0 until pageCount) {
            val annots = try { deref(doc.getPage(pi).cosObject.getItem(COSName.ANNOTS)) as? COSArray } catch (_: Exception) { null } ?: continue
            for (ai in 0 until annots.size()) {
                val a = deref(annots.get(ai)) as? COSDictionary ?: continue
                try {
                    val sub = a.getNameAsString(COSName.SUBTYPE) ?: continue
                    val rect = rectOf(a)
                    val contents = a.getString(COSName.CONTENTS).orEmpty()
                    when (sub) {
                        "FileAttachment" -> {
                            val spec = deref(a.getItem(FS)) as? COSDictionary ?: continue
                            if (!seen.add(spec)) continue
                            fromSpec("an:$pi:$ai", spec, null, pi, rect, Kind.ANNOT, contents)?.also { it.annot = a; it.annotSub = sub }?.let(out::add)
                        }
                        "Sound" -> {
                            val st = deref(a.getItem(SOUND)) as? COSStream ?: continue
                            if (!seen.add(st)) continue
                            out.add(Item("an:$pi:$ai", contents.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.take(60)?.let { safe(it) } ?: tr("Ton Seite {1}", pi + 1),
                                contents, "audio/wav", -1, pi, rect, Kind.SOUND, st).also { it.annot = a; it.annotSub = sub })
                        }
                        "Screen", "RichMedia", "Movie", "Link", "Widget" -> {
                            // Medien in Aktionen (Wiedergabe-Aktion, Ton-Aktion) und RichMedia-Inhalten
                            val found = ArrayList<COSDictionary>()
                            val sounds = ArrayList<COSStream>()
                            findMedia(a, found, sounds, Collections.newSetFromMap(IdentityHashMap()), 0)
                            for ((k, spec) in found.withIndex()) {
                                if (!seen.add(spec)) continue
                                fromSpec("an:$pi:$ai:$k", spec, null, pi, rect, Kind.MEDIA, contents)?.also { it.annot = a; it.annotSub = sub }?.let(out::add)
                            }
                            for ((k, st) in sounds.withIndex()) {
                                if (!seen.add(st)) continue
                                out.add(Item("an:$pi:$ai:s$k", tr("Ton Seite {1}{2}", pi + 1, if (sounds.size > 1) " (${k + 1})" else ""), contents, "audio/wav", -1, pi, rect, Kind.SOUND, st).also { it.annot = a; it.annotSub = sub })
                            }
                        }
                    }
                } catch (e: Exception) { log("Anhang Seite ${pi + 1}: $e") }
            }
        }
        for (it in out) if (it.page < 0) it.refPage = pageRef(it.desc, labels, pageCount)
        return out
    }

    private fun walkNameTree(node: COSDictionary, out: MutableList<Pair<String, COSDictionary>>, seen: MutableSet<COSBase>, depth: Int) {
        if (depth > 32 || !seen.add(node)) return
        (deref(node.getItem(NAMES)) as? COSArray)?.let { arr ->
            var i = 0
            while (i + 1 < arr.size()) {
                val key = (deref(arr.get(i)) as? COSString)?.string.orEmpty()
                (deref(arr.get(i + 1)) as? COSDictionary)?.let { out.add(key to it) }
                i += 2
            }
        }
        (deref(node.getItem(KIDS)) as? COSArray)?.let { kids ->
            for (k in 0 until kids.size()) (deref(kids.get(k)) as? COSDictionary)?.let { walkNameTree(it, out, seen, depth + 1) }
        }
    }

    private fun findMedia(o: COSBase?, specs: MutableList<COSDictionary>, sounds: MutableList<COSStream>, seen: MutableSet<COSBase>, depth: Int) {
        val v = deref(o) ?: return
        if (depth > 10 || !seen.add(v)) return
        when (v) {
            is COSStream -> {
                // Ton-Objekt (Ton-Aktion): Abtastrate /R
                if (v.getNameAsString(COSName.TYPE) == "Sound" || v.containsKey(COSName.R) && depth > 0) sounds.add(v)
            }
            is COSDictionary -> {
                if (v.containsKey(EF)) { specs.add(v); return }
                for (k in v.keySet()) {
                    if (k == COSName.P || k == COSName.PARENT || k == COSName.AP || k == COSName.getPDFName("Popup") || k == COSName.getPDFName("IRT") ||
                        k == COSName.getPDFName("Dest") || k == COSName.getPDFName("D") && v.getNameAsString(COSName.S) == "GoTo") continue
                    findMedia(v.getItem(k), specs, sounds, seen, depth + 1)
                }
            }
            is COSArray -> for (i in 0 until v.size()) findMedia(v.get(i), specs, sounds, seen, depth + 1)
            else -> {}
        }
    }

    private fun fromSpec(id: String, spec: COSDictionary, treeKey: String?, page: Int, rect: FloatArray?, kind: Kind, contents: String = ""): Item? {
        val ef = deref(spec.getItem(EF)) as? COSDictionary ?: return null
        val st = listOf(UF, COSName.F, DOS, MAC, UNIX).firstNotNullOfOrNull { deref(ef.getItem(it)) as? COSStream } ?: return null
        val raw = spec.getString(UF) ?: spec.getString(COSName.F) ?: spec.getString(DOS) ?: spec.getString(UNIX) ?: spec.getString(MAC)
            ?: treeKey ?: tr("Anhang")
        val name = safe(raw.replace('\\', '/').substringAfterLast('/').ifBlank { treeKey ?: tr("Anhang") })
        val desc = spec.getString(DESC)?.trim()?.takeIf { it.isNotEmpty() } ?: contents.trim()
        val mime = st.getNameAsString(COSName.SUBTYPE)?.replace("#2F", "/")?.lowercase()
        val size = (deref(st.getItem(PARAMS)) as? COSDictionary)?.let { (deref(it.getItem(SIZE)) as? COSNumber)?.longValue() } ?: -1L
        return Item(id, name, desc, mime, size, page, rect, kind, st)
    }

    /** Verweis auf eine Seite in der Beschreibung („p. 8“, „S. 12“, „Seite 3“, „page 40“) – zuerst als Seitenbezeichnung. */
    fun pageRef(desc: String, labels: Array<String>?, pageCount: Int): Int {
        val m = PAGE_REF.find(desc) ?: return -1
        val num = m.groupValues[1]
        labels?.indexOfFirst { it == num }?.takeIf { it >= 0 }?.let { return it }
        val n = num.toIntOrNull() ?: return -1
        return if (n in 1..pageCount) n - 1 else -1
    }

    private val PAGE_REF = Regex("(?i)(?<![\\p{L}\\d])(?:p|pp|pg|pag|page|pages|s|seite|seiten)\\.?\\s?(\\d{1,4})(?!\\d)")

    private fun rectOf(a: COSDictionary): FloatArray? {
        val r = deref(a.getItem(COSName.RECT)) as? COSArray ?: return null
        if (r.size() < 4) return null
        val v = FloatArray(4) { (deref(r.get(it)) as? COSNumber)?.floatValue() ?: 0f }
        return floatArrayOf(minOf(v[0], v[2]), minOf(v[1], v[3]), maxOf(v[0], v[2]), maxOf(v[1], v[3]))
    }

    private fun deref(b: COSBase?): COSBase? = if (b is COSObject) b.getObject() else b

    /** Für Dateinamen ungeeignete Zeichen ersetzen. */
    fun safe(name: String): String = name.replace(Regex("[\\u0000-\\u001f/\\\\:*?\"<>|]"), "_").trim().trim('.').ifBlank { tr("Anhang") }.take(150)

    /** Inhalt schreiben (Ton-Anmerkungen als WAV). Auf dem PdfBox-Thread aufrufen. */
    /**
     * V38 (PDF 7): Anhänge aus der PDF löschen – eingebettete Dateien aus dem Namensbaum, Anhang-, Ton- und
     * Medien-Anmerkungen von der Seite. [ids] wie von [list]. Rückgabe: Anzahl gelöschter Anhänge.
     */
    fun delete(doc: PDDocument, ids: Set<String>): Int {
        var n = 0
        for (it in list(doc).filter { i -> i.id in ids && i.deletable }) {
            val an = it.annot
            val sp = it.spec
            if (an != null && it.page >= 0) {
                val p = doc.getPage(it.page)
                val annots = p.annotations
                val keep = annots.filter { x -> x.cosObject !== an && !(x.subtype == "Popup" && x.cosObject.getDictionaryObject(COSName.PARENT) === an) }
                if (keep.size != annots.size) { p.annotations = keep; n++ }
            } else if (sp != null) {
                val names = deref(doc.documentCatalog.cosObject.getItem(NAMES)) as? COSDictionary
                val tree = names?.let { deref(it.getItem(EMBEDDED)) } as? COSDictionary
                if (tree != null && removeFromTree(tree, sp, Collections.newSetFromMap(IdentityHashMap()), 0)) n++
            }
        }
        return n
    }

    /** V39 (PDF 4, „Bearbeiten“): eine Änderung an einem vorhandenen Anhang bzw. ein neuer Anhang des Dokuments. */
    sealed class Edit {
        /** Vorhandener Anhang [id] (wie von [list]); null = unverändert. */
        data class Keep(val id: String, val name: String? = null, val desc: String? = null) : Edit()
        /** Neue Datei als Anhang des Dokuments. */
        data class Add(val file: java.io.File, val name: String, val mime: String, val desc: String = "") : Edit()
    }

    /**
     * V39: Anhänge in einem Schritt bearbeiten. [edits] = gewünschte Liste in neuer Reihenfolge (Anhänge des Dokuments
     * werden in dieser Reihenfolge in den Namensbaum geschrieben; Seiten-Anhänge bleiben an ihrer Stelle und werden
     * nur umbenannt bzw. beschrieben). Fehlende vorhandene Anhänge werden gelöscht. Rückgabe: (gelöscht, neu, geändert).
     */
    fun applyEdits(doc: PDDocument, edits: List<Edit>): Triple<Int, Int, Int> {
        val items = list(doc)
        val keepIds = edits.filterIsInstance<Edit.Keep>().map { it.id }.toSet()
        val del = items.filter { it.id !in keepIds && it.deletable }.map { it.id }.toSet()
        var changed = 0
        val byId = items.associateBy { it.id }
        // Namen und Beschreibungen
        for (e in edits.filterIsInstance<Edit.Keep>()) {
            val it = byId[e.id] ?: continue
            val spec = it.spec ?: (it.annot?.let { an -> deref(an.getItem(FS)) as? COSDictionary })
            if (e.name != null && e.name != it.name && spec != null) {
                val n = safe(e.name)
                spec.setString(COSName.F, n); spec.setString(UF, n); changed++
            }
            if (e.desc != null && e.desc != it.desc) {
                if (spec != null) { if (e.desc.isBlank()) spec.removeItem(DESC) else spec.setString(DESC, e.desc) }
                it.annot?.let { an -> if (e.desc.isBlank()) an.removeItem(COSName.CONTENTS) else an.setString(COSName.CONTENTS, e.desc) }
                changed++
            }
        }
        // Namensbaum neu: Reihenfolge der Liste, neue Dateien an ihrer Stelle
        val order = ArrayList<Pair<String, COSDictionary>>()
        var added = 0
        for (e in edits) when (e) {
            is Edit.Keep -> {
                val it = byId[e.id] ?: continue; val sp = it.spec ?: continue
                if (it.page < 0) {
                    val n = safe(e.name ?: it.name)
                    if (sp.getString(COSName.F) == null && sp.getString(UF) == null) { sp.setString(COSName.F, n); sp.setString(UF, n) }
                    order.add(n to sp)
                }
            }
            is Edit.Add -> {
                val ef = com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile(doc, e.file.inputStream())
                ef.subtype = e.mime; ef.size = e.file.length().toInt()
                ef.creationDate = java.util.Calendar.getInstance(); ef.modDate = java.util.Calendar.getInstance()
                val spec = com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification()
                val n = safe(e.name)
                spec.file = n; spec.fileUnicode = n
                spec.embeddedFile = ef; spec.embeddedFileUnicode = ef
                if (e.desc.isNotBlank()) spec.fileDescription = e.desc
                order.add(n to spec.cosObject); added++
            }
        }
        val removed = delete(doc, del)
        val oldDocIds = items.filter { it.page < 0 && it.spec != null }.map { it.id }
        val newDocIds = edits.mapNotNull { e -> (e as? Edit.Keep)?.id?.takeIf { id -> byId[id]?.let { it.page < 0 && it.spec != null } == true } }
        if (added > 0 || oldDocIds.filter { it !in del } != newDocIds || changed > 0) {
            val cat = doc.documentCatalog.cosObject
            val names = deref(cat.getItem(NAMES)) as? COSDictionary ?: COSDictionary().also { cat.setItem(NAMES, it) }
            if (order.isEmpty()) names.removeItem(EMBEDDED)
            else {
                val arr = COSArray()
                val w = order.size.toString().length.coerceAtLeast(3)
                for ((i, pair) in order.withIndex()) {
                    // Schlüssel sortieren sich in der gewünschten Reihenfolge (Namensbäume sind nach Schlüssel geordnet)
                    arr.add(COSString(String.format("%0${w}d %s", i + 1, pair.first)))
                    arr.add(pair.second)
                }
                names.setItem(EMBEDDED, COSDictionary().apply { setItem(NAMES, arr) })
            }
        }
        return Triple(removed, added, changed)
    }

    private fun removeFromTree(node: COSDictionary, spec: COSDictionary, seen: MutableSet<COSBase>, depth: Int): Boolean {
        if (depth > 32 || !seen.add(node)) return false
        var removed = false
        (deref(node.getItem(NAMES)) as? COSArray)?.let { arr ->
            var i = arr.size() - 2
            while (i >= 0) {
                if (deref(arr.get(i + 1)) === spec) { arr.remove(i + 1); arr.remove(i); removed = true }
                i -= 2
            }
        }
        (deref(node.getItem(KIDS)) as? COSArray)?.let { kids -> for (k in 0 until kids.size()) (deref(kids.get(k)) as? COSDictionary)?.let { if (removeFromTree(it, spec, seen, depth + 1)) removed = true } }
        return removed
    }

    /** V38: Anhang bzw. Aufnahme einer eigenen Form (Büroklammer, Lautsprecher) als Eintrag zum Abspielen/Öffnen/Exportieren. */
    fun forShape(id: String, sound: Boolean, page: Int, rect: FloatArray, name: String?, media: COSBase): Item? {
        val o = deref(media)
        if (sound) return (o as? COSStream)?.let { Item(id, name ?: tr("Aufnahme Seite {1}", page + 1), "", "audio/wav", -1, page, rect, Kind.SOUND, it) }
        return (o as? COSDictionary)?.let { fromSpec(id, it, null, page, rect, Kind.ANNOT) }
    }

    fun write(item: Item, out: OutputStream) {
        if (item.kind == Kind.SOUND) { wav(item.data, out); return }
        item.data.createInputStream().use { it.copyTo(out, 64 * 1024) }
    }

    /** PDF-Tonobjekt (Abtastwerte, meist 8 Bit vorzeichenlos oder 16 Bit big-endian) als WAV-Datei. */
    private fun wav(sound: COSStream, out: OutputStream) {
        val rate = ((deref(sound.getItem(COSName.R)) as? COSNumber)?.floatValue() ?: 8000f).toInt().coerceIn(1000, 192000)
        val channels = sound.getInt(COSName.getPDFName("C"), 1).coerceIn(1, 8)
        val bits = sound.getInt(COSName.getPDFName("B"), 8)
        val enc = sound.getNameAsString(COSName.getPDFName("E")) ?: "Raw"
        val data = sound.createInputStream().use { it.readBytes() }
        val format: Int
        val bps: Int
        val pcm: ByteArray
        when {
            enc == "muLaw" -> { format = 7; bps = 8; pcm = data }
            enc == "ALaw" -> { format = 6; bps = 8; pcm = data }
            bits == 16 -> {
                format = 1; bps = 16
                pcm = ByteArray(data.size and 1.inv())
                var i = 0
                while (i + 1 < data.size) {
                    var hi = data[i].toInt() and 0xFF
                    if (enc == "Raw") hi = hi xor 0x80   // vorzeichenlos → mit Vorzeichen
                    pcm[i] = data[i + 1]; pcm[i + 1] = hi.toByte()
                    i += 2
                }
            }
            else -> { format = 1; bps = 8; pcm = if (enc == "Signed") ByteArray(data.size) { (data[it] + 128).toByte() } else data }
        }
        val blockAlign = channels * bps / 8
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(format.toShort()); putShort(channels.toShort())
            putInt(rate); putInt(rate * blockAlign); putShort(blockAlign.toShort()); putShort(bps.toShort())
            put("data".toByteArray()); putInt(pcm.size)
        }
        out.write(header.array()); out.write(pcm)
    }

    /** „3,1 MB“, „612 KB“ */
    fun sizeText(size: Long): String = when {
        size < 0 -> ""
        size < 1024 -> "$size B"
        size < 1024 * 1024 -> "${(size + 512) / 1024} KB"
        else -> String.format(java.util.Locale.GERMANY, "%.1f MB", size / 1048576.0)
    }
}
