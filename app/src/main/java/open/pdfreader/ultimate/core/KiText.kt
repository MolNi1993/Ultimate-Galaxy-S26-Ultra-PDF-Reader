package open.pdfreader.ultimate.core

import java.text.Normalizer
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * V46: Text der PDF für den KI-Assistenten aufbereiten – Kapitel aus der Gliederung, Text mit Seitenmarken („[S. 12]“),
 * Stellensuche für große Dokumente (BM25 über Abschnitte), Seitenbelege in Antworten.
 *
 * Grundlage ist der Lesemodus-Text ([ReflowDoc]): derselbe Text, den Suche, Vorlesen und Markieren verwenden.
 */
object KiText {

    /** Gliederungspunkt mit seinem Textbereich [start, end) – reicht bis zum nächsten Punkt gleicher oder höherer Ebene. */
    data class Section(val index: Int, val title: String, val level: Int, val start: Int, val end: Int, val page: Int) {
        val length get() = end - start
    }

    /** Alle Gliederungspunkte mit Ziel im Text, in Textreihenfolge. */
    fun sections(rd: ReflowDoc, outline: List<OutlineEntry> = rd.outline): List<Section> {
        val anchors = outline.indices.filter { outline[it].offset in 0 until rd.length && outline[it].page >= 0 }
            .sortedWith(compareBy<Int> { outline[it].offset }.thenBy { it })
        val out = ArrayList<Section>(anchors.size)
        for ((k, i) in anchors.withIndex()) {
            val e = outline[i]
            var end = rd.length
            for (j in k + 1 until anchors.size) {
                val o = outline[anchors[j]]
                if (o.level <= e.level && o.offset > e.offset) { end = o.offset; break }
            }
            out.add(Section(i, e.title.trim(), e.level, e.offset, end, e.page))
        }
        return out
    }

    /** Tiefster Gliederungspunkt, der die Textstelle enthält (bei Zeitungen: der Artikel, nicht das Ressort). */
    fun sectionAt(rd: ReflowDoc, offset: Int, outline: List<OutlineEntry> = rd.outline): Section? =
        sections(rd, outline).filter { offset >= it.start && offset < it.end }.maxWithOrNull(compareBy<Section> { it.level }.thenBy { it.start })

    /** Erste Textstelle auf (oder nach) der Seite. */
    fun pageStart(rd: ReflowDoc, page: Int): Int {
        val pi = rd.paras.indexOfFirst { it.page >= page }
        return if (pi < 0) rd.length else rd.paras[pi].start
    }

    /** Textbereich einer Seite [start, end). */
    fun pageRange(rd: ReflowDoc, page: Int): IntRange {
        val s = pageStart(rd, page)
        val e = pageStart(rd, page + 1)
        return s until max(s, e)
    }

    /**
     * Text mit Seitenmarken: vor dem ersten Zeichen jeder Seite steht „[S. n]“ (n = Seitenzahl 1-basiert, wie in der
     * Seitenanzeige der App). Absätze bleiben als Zeilenumbrüche erhalten.
     */
    fun marked(rd: ReflowDoc, start: Int, end: Int, label: (Int) -> String = { "${it + 1}" }): String {
        val s = start.coerceIn(0, rd.length); val e = end.coerceIn(s, rd.length)
        val sb = StringBuilder(e - s + 64)
        var page = -2
        for (i in s until e) {
            val p = rd.charPage.getOrElse(i) { -1 }
            if (p >= 0 && p != page) {
                if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                sb.append("[S. ").append(label(p)).append("]\n")
                page = p
            }
            sb.append(rd.text[i])
        }
        return sb.toString().replace(Regex("[ \\t]+\\n"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    // ------------------------------------------------------------------ Stellensuche (große Dokumente)

    data class Chunk(val start: Int, val end: Int, val page: Int)

    /** Abschnitte von etwa [size] Zeichen an Absatzgrenzen, nie über einen Seitenwechsel hinweg. */
    fun chunks(rd: ReflowDoc, start: Int = 0, end: Int = rd.length, size: Int = 1600): List<Chunk> {
        val out = ArrayList<Chunk>()
        var cs = -1; var cp = -1; var ce = -1
        for (p in rd.paras) {
            if (p.end <= start || p.start >= end) continue
            val ps = max(p.start, start); val pe = min(p.end, end)
            if (cs >= 0 && (p.page != cp || pe - cs > size)) { out.add(Chunk(cs, ce, cp)); cs = -1 }
            if (cs < 0) { cs = ps; cp = p.page }
            ce = pe
            // sehr lange Absätze teilen
            while (ce - cs > size * 2) { val cut = cs + size; out.add(Chunk(cs, cut, cp)); cs = cut }
        }
        if (cs >= 0 && ce > cs) out.add(Chunk(cs, ce, cp))
        return out
    }

    private val STOP = setOf(
        // de
        "der", "die", "das", "und", "oder", "aber", "ist", "sind", "war", "ein", "eine", "einen", "einem", "einer", "eines", "den", "dem", "des",
        "mit", "von", "für", "auf", "aus", "bei", "nach", "über", "unter", "wie", "was", "wer", "wann", "warum", "wieso", "welche", "welcher",
        "welches", "nicht", "auch", "noch", "nur", "sich", "sie", "ich", "wir", "ihr", "hat", "haben", "wird", "werden", "kann", "dass", "als",
        "zum", "zur", "im", "in", "an", "es", "er", "man", "dies", "diese", "dieser", "dieses", "gibt", "steht", "dokument", "text", "seite",
        // fr
        "les", "des", "une", "est", "sont", "pour", "dans", "par", "sur", "avec", "que", "qui", "quoi", "pas", "plus", "aux", "son", "ses",
        "leur", "leurs", "elle", "ils", "elles", "nous", "vous", "mais", "comme", "cette", "ces", "cet", "été", "être", "avoir", "fait",
        // en
        "the", "and", "for", "are", "was", "were", "with", "from", "this", "that", "what", "which", "who", "how", "why", "when", "does", "about",
    )

    /** Wörter für die Suche: klein, ohne Akzente, mindestens 3 Zeichen, ohne häufige Füllwörter. */
    fun terms(s: String): List<String> {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return n.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && it !in STOP }.map { stem(it) }
    }

    /** Sehr einfache Wortstamm-Kürzung (Plural/Flexion), damit „Kapitel/Kapiteln“, „élève/élèves“ zusammenfallen. */
    private fun stem(w: String): String {
        if (w.length <= 4) return w
        for (suf in listOf("ungen", "ung", "en", "es", "er", "e", "s")) if (w.length - suf.length >= 4 && w.endsWith(suf)) return w.dropLast(suf.length)
        return w
    }

    /**
     * Die zur Frage passenden Abschnitte innerhalb von [start, end) bis zu [budget] Zeichen, in Textreihenfolge.
     * Findet die Frage keine Wörter im Text (z. B. „Worum geht es?“), werden Abschnitte gleichmäßig über den Bereich verteilt.
     */
    fun select(rd: ReflowDoc, start: Int, end: Int, query: String, budget: Int): List<Chunk> {
        val all = chunks(rd, start, end)
        if (all.isEmpty()) return all
        if (all.sumOf { it.end - it.start } <= budget) return all
        val q = terms(query).distinct()
        val docs = all.map { c -> terms(rd.text.substring(c.start, c.end)) }
        val df = HashMap<String, Int>()
        for (d in docs) for (t in d.toSet()) if (t in q) df[t] = (df[t] ?: 0) + 1
        val avg = docs.sumOf { it.size }.toDouble() / docs.size
        val n = docs.size.toDouble()
        val scores = DoubleArray(all.size) { i ->
            val d = docs[i]
            if (q.isEmpty()) 0.0 else {
                val tf = d.groupingBy { it }.eachCount()
                var sc = 0.0
                for (t in q) {
                    val f = tf[t] ?: continue
                    val idf = ln(1 + (n - (df[t] ?: 0) + 0.5) / ((df[t] ?: 0) + 0.5))
                    sc += idf * (f * 2.2) / (f + 1.2 * (0.25 + 0.75 * d.size / avg.coerceAtLeast(1.0)))
                }
                sc
            }
        }
        val picked = LinkedHashSet<Int>()
        var used = 0
        if (scores.any { it > 0.0 }) {
            for (i in scores.indices.sortedByDescending { scores[it] }) {
                if (scores[i] <= 0.0) break
                val len = all[i].end - all[i].start
                if (used + len > budget) continue
                picked.add(i); used += len
                // Nachbarabschnitt mitnehmen (Zusammenhang), solange Platz ist
                val nb = i + 1
                if (nb < all.size && nb !in picked && used + (all[nb].end - all[nb].start) <= budget * 0.9) {
                    picked.add(nb); used += all[nb].end - all[nb].start
                }
                if (used >= budget * 0.95) break
            }
        }
        if (picked.isEmpty()) {
            // gleichmäßig verteilt
            val step = max(1, (all.size * 1600.0 / budget).toInt())
            for (i in all.indices step step) { val len = all[i].end - all[i].start; if (used + len > budget) break; picked.add(i); used += len }
        }
        return picked.sorted().map { all[it] }
    }

    /** Text mehrerer Abschnitte mit Seitenmarken und „…“ zwischen nicht zusammenhängenden Stellen. */
    fun markedChunks(rd: ReflowDoc, chunks: List<Chunk>, label: (Int) -> String = { "${it + 1}" }): String {
        val sb = StringBuilder()
        var lastEnd = -1
        for (c in chunks) {
            if (sb.isNotEmpty()) sb.append(if (c.start <= lastEnd + 2) "\n" else "\n[…]\n")
            sb.append(marked(rd, c.start, c.end, label))
            lastEnd = c.end
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ Seitenbelege in Antworten

    /** Beleg „[S. 12]“, „[S. 12, 14]“, „[S. 12–13]“ in einer Antwort: Bereich im Antworttext und Seiten (0-basiert). */
    data class Cite(val start: Int, val end: Int, val pages: List<Int>)

    private val CITE = Regex("\\[(?:S\\.|Seite|Seiten|p\\.|pp\\.|page|pages)\\s*(\\d{1,5}(?:\\s*[–-]\\s*\\d{1,5})?(?:\\s*[,;]\\s*(?:S\\.\\s*)?\\d{1,5}(?:\\s*[–-]\\s*\\d{1,5})?)*)\\]", RegexOption.IGNORE_CASE)

    fun cites(answer: String, pageCount: Int): List<Cite> = CITE.findAll(answer).mapNotNull { m ->
        val pages = ArrayList<Int>()
        for (part in m.groupValues[1].split(Regex("[,;]"))) {
            val nums = Regex("\\d{1,5}").findAll(part).map { it.value.toInt() }.toList()
            if (nums.size >= 2 && part.contains(Regex("[–-]"))) for (p in nums[0]..min(nums[1], nums[0] + 30)) pages.add(p - 1)
            else nums.firstOrNull()?.let { pages.add(it - 1) }
        }
        val ok = pages.filter { it in 0 until pageCount }.distinct()
        if (ok.isEmpty()) null else Cite(m.range.first, m.range.last + 1, ok)
    }.toList()

    /** Aussage vor einem Beleg (der Satz, zu dem „[S. n]“ gehört). */
    fun claimBefore(answer: String, citeStart: Int): String {
        val head = answer.substring(0, citeStart.coerceIn(0, answer.length))
        val cut = maxOf(head.lastIndexOf(". ", head.length - 3), head.lastIndexOf('\n'), head.lastIndexOf("! "), head.lastIndexOf("? "))
        return head.substring(if (cut < 0) 0 else cut + 1).trim()
    }

    /** Satz auf der Seite, der am besten zur Aussage passt (für das kurze Aufleuchten), oder null. */
    fun bestSentence(rd: ReflowDoc, page: Int, claim: String): IntRange? {
        val r = pageRange(rd, page)
        if (r.isEmpty()) return null
        val want = terms(claim).toSet()
        if (want.isEmpty()) return null
        var best: IntRange? = null; var bestScore = 0
        var s = r.first
        var i = r.first
        while (i <= r.last) {
            val ch = rd.text[i]
            val endHere = ch == '.' || ch == '!' || ch == '?' || ch == '\n' || i == r.last
            if (endHere) {
                val e = i + 1
                if (e - s >= 12) {
                    val got = terms(rd.text.substring(s, e)).toSet()
                    val sc = got.count { it in want }
                    if (sc > bestScore) { bestScore = sc; best = s until e }
                }
                s = e
            }
            i++
        }
        // führende Leerzeichen abschneiden
        return best?.takeIf { bestScore >= min(2, want.size) }?.let { b ->
            var a = b.first; while (a < b.last && rd.text[a].isWhitespace()) a++
            a..b.last
        }
    }
}
