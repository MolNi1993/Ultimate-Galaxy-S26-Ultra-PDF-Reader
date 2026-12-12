package open.pdfreader.ultimate.core

import java.util.UUID

enum class MarkType(val subtype: String) {
    HIGHLIGHT("Highlight"), UNDERLINE("Underline"), STRIKEOUT("StrikeOut"), SQUIGGLY("Squiggly");

    companion object {
        fun of(subtype: String?): MarkType? = entries.firstOrNull { it.subtype.equals(subtype, ignoreCase = true) }
    }
}

/** Textbereich [start, end) im Lesemodus-Text. */
data class Span(val start: Int, val end: Int) {
    val length get() = end - start
    fun overlapsOrTouches(o: Span) = start <= o.end && o.start <= end
    fun overlaps(o: Span) = start < o.end && o.start < end
    operator fun contains(offset: Int) = offset in start until end
}

/**
 * Eine Markierung (Textmarker, Unterstreichung, Durchstreichung). [id] entspricht /NM der PDF-Anmerkung.
 * [noteAuto] = Notiz ist der markierte Text (wird bei Änderungen des Bereichs mitgeführt).
 */
data class Mark(
    val id: String,
    val type: MarkType,
    val color: Int,
    val opacity: Float,
    val spans: List<Span>,
    val note: String,
    val noteAuto: Boolean,
    val author: String,
    val created: Long,
    val modified: Long,
) {
    val start get() = spans.minOf { it.start }
    val end get() = spans.maxOf { it.end }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}

object MarkText {

    /** Markierter Text, Absätze durch '\n', Leerraum vereinheitlicht. */
    fun of(rd: ReflowDoc, m: Mark): String = of(rd, m.spans)

    fun of(rd: ReflowDoc, spans: List<Span>): String =
        spans.sortedBy { it.start }.joinToString(" … ") { s ->
            rd.text.substring(s.start.coerceIn(0, rd.length), s.end.coerceIn(0, rd.length))
                .split('\n').joinToString("\n") { it.replace(Regex("\\s+"), " ").trim() }.trim()
        }

    fun normalize(s: String) = s.replace(Regex("[\\s\\u00AD]+"), " ").replace("-", "").trim().lowercase()

    /** Notiz für den PDF-Eintrag (/Contents). */
    fun noteFor(rd: ReflowDoc, m: Mark, copyText: Boolean): String =
        if (m.noteAuto) (if (copyText) of(rd, m) else "") else m.note

    /** Bereiche vereinigen und sortieren. */
    fun union(spans: List<Span>): List<Span> {
        val sorted = spans.filter { it.end > it.start }.sortedBy { it.start }
        val out = ArrayList<Span>()
        for (s in sorted) {
            val last = out.lastOrNull()
            if (last != null && s.start <= last.end) out[out.size - 1] = Span(last.start, maxOf(last.end, s.end)) else out.add(s)
        }
        return out
    }

    /** Benachbarte Bereiche verbinden, wenn dazwischen nur Leerraum/Absatzumbruch liegt. */
    fun bridge(text: String, spans: List<Span>): List<Span> {
        val out = ArrayList<Span>()
        for (s in spans.sortedBy { it.start }) {
            val last = out.lastOrNull()
            if (last != null && s.start >= last.end && (last.end until s.start).all { text[it].isWhitespace() }) {
                out[out.size - 1] = Span(last.start, maxOf(last.end, s.end))
            } else out.add(s)
        }
        return out
    }

    /** Buchstaben, Ziffern (auch hochgestellte wie in „m²“), Akzentzeichen, weiches Trennzeichen. */
    fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '\u00AD' || when (c.category) {
        CharCategory.OTHER_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.NON_SPACING_MARK,
        CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK -> true
        else -> false
    }
    private val closing = ".!?…“”\"»’')]}"
    private val opening = "„“\"«»‘'([{"
    /** Zeichen, die zwei Wortteile nie verbinden (Klammern, Anführungszeichen, Gleichheitszeichen …). */
    private const val NO_JOIN = "\"„“”«»‹›()[]{}<>=|•—"

    /**
     * V25: Einzelnes Zeichen zwischen zwei Wortteilen, das sie zu einem Wort verbindet –
     * l'hôpital, aujourd’hui, peut-être, 3.000, 14:15, und/oder.
     */
    fun isJoiner(c: Char) = !c.isWhitespace() && !isWordChar(c) && c !in NO_JOIN && !c.isISOControl()

    /** Liegt die Grenze i (zwischen text[i-1] und text[i]) innerhalb eines Wortes? */
    fun inWord(text: CharSequence, i: Int): Boolean {
        if (i <= 0 || i >= text.length) return false
        val a = text[i - 1]; val b = text[i]
        if (isWordChar(a) && isWordChar(b)) return true
        if (isWordChar(a) && isJoiner(b) && i + 1 < text.length && isWordChar(text[i + 1])) return true
        if (isJoiner(a) && isWordChar(b) && i >= 2 && isWordChar(text[i - 2])) return true
        return false
    }

    /**
     * V25: Wort an einer angetippten Stelle (Grenze [offset]). Liegt dort kein Wort (Buchstaben/Ziffern), sondern ein
     * einzeln stehendes Sonderzeichen wie „=“, „§“ oder „→“, wird dieses markiert. Null bei Leerraum.
     */
    fun wordAt(text: String, offset: Int, punctuation: Boolean): Span? {
        val o = offset.coerceIn(0, text.length)
        val right = o < text.length && isWordChar(text[o])
        val left = o > 0 && isWordChar(text[o - 1])
        if (right || left) {
            val p = if (right) o else o - 1
            return snap(text, p, p + 1, true, punctuation).takeIf { it.length > 0 }
        }
        fun sym(c: Char) = !c.isWhitespace() && !c.isISOControl() && !isWordChar(c)
        var s: Int; var e: Int
        when {
            o < text.length && sym(text[o]) -> { s = o; e = o + 1 }
            o > 0 && sym(text[o - 1]) -> { s = o - 1; e = o }
            else -> return null
        }
        while (s > 0 && sym(text[s - 1])) s--
        while (e < text.length && sym(text[e])) e++
        // hängt das Zeichen an einem Wort (Komma, Klammer …), gilt weiter das Wort – nur frei stehende Zeichen einzeln
        if (s > 0 && isWordChar(text[s - 1])) return snap(text, s - 1, s, true, punctuation).takeIf { it.length > 0 }
        if (e < text.length && isWordChar(text[e])) return snap(text, e, e + 1, true, punctuation).takeIf { it.length > 0 }
        return Span(s, e)
    }

    /**
     * Bereich an Wortgrenzen ausrichten, Leerraum an den Rändern entfernen und – wenn gewünscht –
     * angrenzende Satzzeichen (Punkt, Komma, Anführungszeichen …) einschließen.
     * V25: Wörter mit einem verbindenden Zeichen (l'hôpital) zählen als ein Wort.
     */
    fun snap(text: String, start: Int, end: Int, words: Boolean, punctuation: Boolean): Span {
        var s = start.coerceIn(0, text.length)
        var e = end.coerceIn(0, text.length)
        if (s > e) { val t = s; s = e; e = t }
        if (words) {
            // Anfang: innerhalb eines Wortes → an den Wortanfang
            while (s > 0 && inWord(text, s)) s--
            // Ende: innerhalb eines Wortes → an das Wortende
            while (e < text.length && inWord(text, e)) e++
        }
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        if (punctuation && e > s) {
            while (e < text.length && text[e] in closing && text[e] != '\n') e++
            while (s > 0 && text[s - 1] in opening) s--
        }
        return Span(s, e)
    }
}
