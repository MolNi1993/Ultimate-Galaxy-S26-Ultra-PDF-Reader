package open.pdfreader.ultimate.core

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Lesemodus-Fassung eines PDFs: fortlaufender Text (Absätze durch '\n' getrennt) und zu jedem Zeichen
 * seine Lage in der PDF (Seite, Grundlinie, Breite, Zeile) – damit lassen sich Markierungen im Lesemodus
 * exakt in PDF-Markierungen (QuadPoints) umrechnen und umgekehrt.
 */
class ReflowDoc(
    val text: String,
    /** Seite je Zeichen (0-basiert), -1 = eingefügtes Zeichen ohne Lage (Leerzeichen zwischen Zeilen, Absatzumbruch). */
    val charPage: IntArray,
    /** Zeilennummer je Zeichen (global), -1 bei eingefügten Zeichen. */
    val charLine: IntArray,
    /** Grundlinien-Anfang (PDF-Benutzerraum, Ursprung unten links) und Vorschubbreite. */
    val charX: FloatArray,
    val charY: FloatArray,
    val charW: FloatArray,
    /** Index in [geoms] (Schreibrichtung, Oberlänge, Unterlänge). */
    val charGeom: IntArray,
    val geoms: List<Geom>,
    val paras: List<Para>,
    var outline: List<OutlineEntry>,
    val links: List<LinkRange>,
    val pageCount: Int,
    /** Häufigste Schriftgröße (Fließtext) in pt. */
    val bodySize: Float,
) {
    val length get() = text.length

    /** Absatz, der den globalen Offset enthält (bei '\n' der vorige). */
    fun paraIndexAt(offset: Int): Int {
        var lo = 0
        var hi = paras.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (paras[mid].start <= offset) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Erste Seite, auf der ein echtes Zeichen im Bereich liegt (sonst Seite des Absatzes). */
    fun pageAt(offset: Int): Int {
        val o = offset.coerceIn(0, (length - 1).coerceAtLeast(0))
        for (i in o until minOf(length, o + 400)) if (charPage[i] >= 0) return charPage[i]
        for (i in o downTo maxOf(0, o - 400)) if (charPage[i] >= 0) return charPage[i]
        return paras.getOrNull(paraIndexAt(o))?.page ?: 0
    }

    data class Geom(val dx: Float, val dy: Float, val ux: Float, val uy: Float, val asc: Float, val desc: Float)

    fun write(out: DataOutputStream) {
        out.writeInt(FORMAT)
        writeLongString(out, text)
        out.writeInt(pageCount)
        out.writeFloat(bodySize)
        val n = text.length
        for (i in 0 until n) {
            out.writeInt(charPage[i]); out.writeInt(charLine[i]); out.writeFloat(charX[i]); out.writeFloat(charY[i])
            out.writeFloat(charW[i]); out.writeInt(charGeom[i])
        }
        out.writeInt(geoms.size)
        for (g in geoms) { out.writeFloat(g.dx); out.writeFloat(g.dy); out.writeFloat(g.ux); out.writeFloat(g.uy); out.writeFloat(g.asc); out.writeFloat(g.desc) }
        out.writeInt(paras.size)
        for (p in paras) {
            out.writeInt(p.start); out.writeInt(p.end); out.writeInt(p.kind.ordinal); out.writeFloat(p.sizeRatio)
            out.writeInt(p.page); out.writeFloat(p.topY)
            out.writeInt(p.bg); out.writeInt(p.border); out.writeInt(p.box)
            out.writeInt(p.runs.size)
            for (r in p.runs) { out.writeInt(r.start); out.writeInt(r.end); out.writeBoolean(r.bold); out.writeBoolean(r.italic); out.writeFloat(r.sizeRatio); out.writeInt(r.color); out.writeBoolean(r.strike) }
        }
        out.writeInt(outline.size)
        for (o in outline) { out.writeUTF(o.title.take(20000)); out.writeInt(o.level); out.writeInt(o.page); out.writeInt(o.offset) }
        out.writeInt(links.size)
        for (l in links) { out.writeInt(l.start); out.writeInt(l.end); out.writeUTF(l.url.take(20000)) }
    }

    companion object {
        /** V43: 7 – Läufe mit „durchgestrichen“; V44: 8 – zusätzliche Wortgrenzen (ältere Zwischenspeicher werden neu aufgebaut). */
        const val FORMAT = 8

        /** V30: Lesemodus ohne Text (z. B. wenn der Arbeitsspeicher für die Vorbereitung nicht reicht) – nur Seitenansicht. */
        fun empty(pageCount: Int) = ReflowDoc("", IntArray(0), IntArray(0), FloatArray(0), FloatArray(0), FloatArray(0), IntArray(0),
            emptyList(), emptyList(), emptyList(), emptyList(), pageCount, 12f)

        fun read(inp: DataInputStream): ReflowDoc? {
            if (inp.readInt() != FORMAT) return null
            val text = readLongString(inp)
            val pageCount = inp.readInt()
            val body = inp.readFloat()
            val n = text.length
            val page = IntArray(n); val line = IntArray(n); val x = FloatArray(n); val y = FloatArray(n); val w = FloatArray(n); val g = IntArray(n)
            for (i in 0 until n) { page[i] = inp.readInt(); line[i] = inp.readInt(); x[i] = inp.readFloat(); y[i] = inp.readFloat(); w[i] = inp.readFloat(); g[i] = inp.readInt() }
            val geoms = List(inp.readInt()) { Geom(inp.readFloat(), inp.readFloat(), inp.readFloat(), inp.readFloat(), inp.readFloat(), inp.readFloat()) }
            val paras = List(inp.readInt()) {
                val s = inp.readInt(); val e = inp.readInt(); val k = ParaKind.entries[inp.readInt()]; val sr = inp.readFloat()
                val pg = inp.readInt(); val top = inp.readFloat()
                val bg = inp.readInt(); val border = inp.readInt(); val box = inp.readInt()
                val runs = List(inp.readInt()) { StyleRun(inp.readInt(), inp.readInt(), inp.readBoolean(), inp.readBoolean(), inp.readFloat(), inp.readInt(), inp.readBoolean()) }
                Para(s, e, k, sr, pg, top, runs, bg, border, box)
            }
            val outline = List(inp.readInt()) { OutlineEntry(inp.readUTF(), inp.readInt(), inp.readInt(), inp.readInt()) }
            val links = List(inp.readInt()) { LinkRange(inp.readInt(), inp.readInt(), inp.readUTF()) }
            return ReflowDoc(text, page, line, x, y, w, g, geoms, paras, outline, links, pageCount, body)
        }

        private fun writeLongString(out: DataOutputStream, s: String) {
            val b = s.toByteArray(Charsets.UTF_8); out.writeInt(b.size); out.write(b)
        }

        private fun readLongString(inp: DataInputStream): String {
            val b = ByteArray(inp.readInt()); inp.readFully(b); return String(b, Charsets.UTF_8)
        }
    }
}

enum class ParaKind { BODY, HEADING, SMALL }

/** Absatz [start, end) im Gesamttext. sizeRatio = Schriftgröße / Fließtextgröße. topY = Oberkante (von oben gemessen, pt). */
data class Para(
    val start: Int,
    val end: Int,
    val kind: ParaKind,
    val sizeRatio: Float,
    val page: Int,
    val topY: Float,
    val runs: List<StyleRun>,
    /** V15: Hintergrundfarbe des Kastens, in dem der Absatz in der PDF steht (ARGB, 0 = keiner). */
    val bg: Int = 0,
    /** V15: Randfarbe dieses Kastens (0 = keiner). */
    val border: Int = 0,
    /** V15: Kennung des Kastens – aufeinanderfolgende Absätze im selben Kasten werden als ein Kasten gezeichnet (-1 = keiner). */
    val box: Int = -1,
)

/** Auszeichnung innerhalb eines Absatzes (globale Offsets). */
data class StyleRun(val start: Int, val end: Int, val bold: Boolean, val italic: Boolean, val sizeRatio: Float,
    /** V15: Textfarbe aus der PDF (ARGB), 0 = normale Textfarbe. */
    val color: Int = 0,
    /** V43 (B): durchgestrichen (Linie durch die Mitte der Zeichen in der PDF). */
    val strike: Boolean = false)

/** Gliederungspunkt (Lesezeichen). page = -1, offset = -1, wenn das Ziel fehlt. */
data class OutlineEntry(val title: String, val level: Int, val page: Int, val offset: Int)

data class LinkRange(val start: Int, val end: Int, val url: String)
