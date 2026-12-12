package open.pdfreader.ultimate.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * V46: Gliederung automatisch erstellen.
 *
 * Stufe 1 (offline): Überschriften aus dem Lesemodus-Text erkennen – Schriftgröße, Fettdruck, Nummerierung
 * („1.2“, „Unité 3“, „Chapitre“). Kopf- und Fußzeilen (auf vielen Seiten gleich) und Inhaltsverzeichniszeilen
 * („Kapitel 1 ....... 12“) fallen weg. Ebenen nach Schriftgröße bzw. Nummerierungstiefe.
 *
 * Stufe 2 (optional, KI): Nur die Kandidatenzeilen gehen an die KI ([prompt]); sie wählt echte Überschriften, ordnet
 * Ebenen und verwirft Fortsetzungshinweise. Ergebnis über [applyKi]; Anker bleiben immer die erkannten Textstellen.
 */
object AutoOutline {

    /** Kandidat: Überschrift an Textstelle [offset] (Absatzanfang) auf Seite [page], [yFromTop] = Oberkante in pt. */
    data class Cand(
        val id: Int,
        val title: String,
        val page: Int,
        val offset: Int,
        val yFromTop: Float,
        val size: Float,
        val bold: Boolean,
        /** Nummerierungstiefe („2.3“ = 2), 0 = keine. */
        val numbered: Int,
        /** Schrift deutlich größer als der Fließtext. */
        val strong: Boolean,
        val next: String,
        val level: Int = 1,
    )

    data class Entry(val title: String, val level: Int, val page: Int, val offset: Int, val yFromTop: Float)

    private val NUM = Regex("^((?:\\d{1,3}\\.){1,4}\\d{0,3}|\\d{1,3}\\)|[IVXLC]{1,6}\\.|[A-H]\\.)\\s+\\S")
    private val KEY = Regex("^(chapitre|chapter|kapitel|teil|partie|part|unité|unite|unit|leçon|lecon|lektion|lesson|section|abschnitt|module|dossier|séquence|sequence|annexe|anhang|appendix|épisode|episode|thème|theme|thema)\\b",
        RegexOption.IGNORE_CASE)
    private val TOC = Regex("(\\.{3,}|…{2,}|\\s{3,}|\\t)\\s*\\d{1,4}\\s*$")
    private val PAGE_ONLY = Regex("^(seite|page|p\\.|s\\.)?\\s*\\d{1,4}(\\s*/\\s*\\d{1,4})?$", RegexOption.IGNORE_CASE)

    private fun clean(s: String) = s.replace(Regex("[\\u00AD]"), "").replace(Regex("-\\s*\\n\\s*(?=\\p{Ll})"), "")
        .replace(Regex("\\s+"), " ").trim()

    /** Erkannte Kandidaten in Textreihenfolge (noch ohne Ebenen). */
    fun candidates(rd: ReflowDoc): List<Cand> {
        val paras = rd.paras
        if (paras.isEmpty()) return emptyList()
        data class Raw(val pi: Int, val title: String, val size: Float, val bold: Boolean, val numbered: Int, val strong: Boolean, val endPi: Int = pi)
        val raws = ArrayList<Raw>()
        for ((pi, p) in paras.withIndex()) {
            if (p.kind == ParaKind.SMALL) continue
            val len = p.end - p.start
            if (len < 2 || len > 220) continue
            val t = clean(rd.text.substring(p.start, p.end))
            if (t.length < 2 || t.length > 180 || t.none { it.isLetter() }) continue
            if (PAGE_ONLY.matches(t) || TOC.containsMatchIn(t)) continue
            if (t.endsWith(",") || t.endsWith(";")) continue
            val words = t.split(' ').size
            if (words > 24) continue
            var boldChars = 0
            for (r in p.runs) if (r.bold) boldChars += (minOf(r.end, p.end) - maxOf(r.start, p.start)).coerceAtLeast(0)
            val letters = rd.text.substring(p.start, p.end).count { !it.isWhitespace() }.coerceAtLeast(1)
            val boldFrac = boldChars.toFloat() / letters
            val num = NUM.find(t)?.let { m -> m.groupValues[1].trimEnd('.', ')').split('.').count { it.isNotEmpty() }.coerceIn(1, 4) }
                ?: if (KEY.containsMatchIn(t)) 1 else 0
            val strong = p.kind == ParaKind.HEADING
            val boldLine = boldFrac >= 0.8f && t.length <= 110 && !t.endsWith(".")
            val nextBody = paras.getOrNull(pi + 1)?.let { it.kind == ParaKind.BODY && (it.end - it.start) > t.length } ?: false
            val ok = strong || (boldLine && (num > 0 || nextBody)) || (num > 0 && t.length <= 100 && boldFrac >= 0.5f)
            if (!ok) continue
            // lange „Überschriften“ in normaler Größe ohne Nummer sind eher hervorgehobene Sätze
            if (!strong && num == 0 && words > 14) continue
            raws.add(Raw(pi, t, p.sizeRatio, boldFrac >= 0.6f, num, strong))
        }
        if (raws.isEmpty()) return emptyList()
        // Kopf- und Fußzeilen: gleicher Text (ohne Ziffern) auf vielen Seiten
        fun norm(s: String) = s.lowercase().replace(Regex("[\\d\\s\\p{P}]+"), " ").trim()
        val pagesOf = HashMap<String, MutableSet<Int>>()
        for (r in raws) pagesOf.getOrPut(norm(r.title)) { HashSet() }.add(paras[r.pi].page)
        val pageCount = rd.pageCount.coerceAtLeast(1)
        val running = pagesOf.filter { (k, v) -> k.isNotEmpty() && v.size >= 3 && v.size >= pageCount * 0.15 }.keys
        val kept = raws.filter { norm(it.title) !in running }
        // mehrzeilige Überschriften (aufeinanderfolgende Absätze gleicher Größe auf derselben Seite) zusammenfassen
        val merged = ArrayList<Raw>()
        for (r in kept) {
            val last = merged.lastOrNull()
            if (last != null && r.pi == last.endPi + 1 && paras[r.pi].page == paras[last.pi].page && abs(r.size - last.size) < 0.06f &&
                r.strong == last.strong && r.numbered == 0 && last.title.length + r.title.length <= 170 &&
                !last.title.endsWith(".") && !last.title.endsWith("!") && !last.title.endsWith("?") && !last.title.endsWith(":")) {
                merged[merged.lastIndex] = last.copy(title = last.title + " " + r.title, endPi = r.pi)
            } else merged.add(r)
        }
        return merged.mapIndexed { i, r ->
            val p = paras[r.pi]
            // Anfang des folgenden Fließtexts (für die KI: Überschrift oder nicht?)
            val nx = paras.drop(r.endPi + 1).firstOrNull { it.kind == ParaKind.BODY }
                ?.let { clean(rd.text.substring(it.start, minOf(it.end, it.start + 90))) }.orEmpty()
            Cand(i, r.title, p.page, p.start, p.topY, r.size, r.bold, r.numbered, r.strong, nx)
        }
    }

    /** Ebenen 1…[maxDepth] vergeben: Nummerierungstiefe, sonst Schriftgrößen-Stufen; fett in Textgröße = tiefste Ebene. */
    fun levels(cands: List<Cand>, maxDepth: Int): List<Cand> {
        if (cands.isEmpty()) return cands
        val depth = maxDepth.coerceIn(1, 4)
        val sizes = cands.filter { it.strong }.map { (it.size * 10).roundToInt() / 10f }.distinct().sortedDescending()
        // nur Größenstufen, die mehrfach vorkommen oder deutlich verschieden sind
        val tiers = ArrayList<Float>()
        for (sz in sizes) if (tiers.none { abs(it - sz) < 0.12f }) tiers.add(sz)
        val usedTiers = tiers.take(depth)
        fun bySize(c: Cand): Int {
            if (!c.strong) return minOf(depth, usedTiers.size + 1)
            val idx = usedTiers.indices.minByOrNull { abs(usedTiers[it] - c.size) } ?: 0
            return (idx + 1).coerceAtMost(depth)
        }
        val anyNum = cands.count { it.numbered > 0 } >= 2
        var out = cands.map { c ->
            val lv = if (anyNum && c.numbered > 0) c.numbered.coerceAtMost(depth) else bySize(c)
            c.copy(level = lv)
        }
        // zu viele Punkte: tiefste Ebene weglassen (höchstens etwa 2,5 je Seite bzw. 60)
        val pages = (out.maxOf { it.page } + 1).coerceAtLeast(1)
        val limit = maxOf(60, (pages * 2.5).toInt())
        while (out.size > limit && out.map { it.level }.distinct().size > 1) {
            val deepest = out.maxOf { it.level }
            out = out.filter { it.level < deepest }
        }
        return normalize(out)
    }

    /** Ebenen ohne Sprünge (Unterpunkt höchstens eine Ebene tiefer als der vorige Punkt), kleinste Ebene = 1. */
    fun normalize(cands: List<Cand>): List<Cand> {
        if (cands.isEmpty()) return cands
        val minL = cands.minOf { it.level }
        var prev = 0
        return cands.map { c ->
            val l = (c.level - minL + 1).coerceAtMost(prev + 1).coerceAtLeast(1)
            prev = l
            c.copy(level = l)
        }
    }

    fun entries(cands: List<Cand>) = cands.map { Entry(it.title, it.level, it.page, it.offset, it.yFromTop) }

    // ------------------------------------------------------------------ KI

    /** Kandidatenliste für die KI (eine Zeile je Kandidat, kompakt). Bei sehr vielen Kandidaten fallen die schwächsten weg. */
    fun prompt(cands: List<Cand>, maxChars: Int = 60_000): Pair<String, List<Cand>> {
        var list = cands
        fun line(c: Cand) = "${c.id}|S.${c.page + 1}|${"%.1f".format(java.util.Locale.ROOT, c.size)}|${if (c.bold) "F" else "-"}|" +
            "${if (c.numbered > 0) "N${c.numbered}" else "-"}|${c.title.take(140)}||${c.next.take(70)}"
        var text = list.joinToString("\n", transform = ::line)
        if (text.length > maxChars) {
            list = list.filter { it.strong || it.numbered > 0 }
            text = list.joinToString("\n", transform = ::line)
        }
        if (text.length > maxChars) {
            list = list.filter { it.strong }.sortedByDescending { it.size }.take(maxChars / 110).sortedBy { it.offset }
            text = list.joinToString("\n", transform = ::line)
        }
        return text to list
    }

    fun systemPrompt(maxDepth: Int) = """
Du erstellst die Gliederung (Lesezeichen) einer PDF. Du bekommst mögliche Überschriften, eine je Zeile:
id|Seite|Schriftgröße relativ zum Fließtext|F = fett|N = Nummerierungstiefe|Text||Anfang des folgenden Absatzes
Wähle nur echte Überschriften von Teilen, Kapiteln, Abschnitten, Lektionen oder Artikeln.
Verwirf Kopf- und Fußzeilen, Bildunterschriften, Autorenzeilen, Datumszeilen, Zwischentitel ohne eigenen Abschnitt, Zitate, Inhaltsverzeichniszeilen und Fortsetzungshinweise wie „Suite page 5“ oder „Fortsetzung auf Seite 3“.
Vergib Ebenen von 1 bis $maxDepth (1 = oberste Ebene). Bei Zeitungen und Zeitschriften: Rubrik bzw. Ressort = Ebene 1 und Artikel = Ebene 2, wenn die Rubrik als eigene Zeile vorkommt; sonst ist jeder Artikel Ebene 1.
Ändere Titel nur, wenn sie offensichtlich zerstückelt sind (Trennstriche, Leerzeichen) oder ganz in GROSSBUCHSTABEN stehen (dann normale Schreibung). Übersetze nichts, kürze nichts.
Antworte nur mit JSON: {"keep":[[id,ebene],…],"titles":{"id":"geänderter Titel"}}
""".trim()

    /** Antwort der KI anwenden; ungültige Angaben werden ignoriert. null = Antwort unbrauchbar. */
    fun applyKi(cands: List<Cand>, json: String, maxDepth: Int): List<Cand>? = try {
        // V47: auch mit Text oder Codeblock um das JSON (Gemini erzwingt kein reines JSON)
        val t = json.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val a = t.indexOf('{'); val b = t.lastIndexOf('}')
        val o = JSONObject(if (a >= 0 && b > a) t.substring(a, b + 1) else t)
        val keep = o.optJSONArray("keep") ?: JSONArray()
        val titles = o.optJSONObject("titles")
        val byId = cands.associateBy { it.id }
        val out = ArrayList<Cand>()
        for (i in 0 until keep.length()) {
            val item = keep.opt(i)
            val (id, lv) = when (item) {
                is JSONArray -> item.optInt(0, -1) to item.optInt(1, 1)
                is JSONObject -> item.optInt("id", -1) to item.optInt("level", item.optInt("ebene", 1))
                is Number -> item.toInt() to 1
                else -> -1 to 1
            }
            val c = byId[id] ?: continue
            val t = titles?.optString(id.toString())?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 } ?: c.title
            out.add(c.copy(title = t, level = lv.coerceIn(1, maxDepth.coerceIn(1, 4))))
        }
        if (out.isEmpty() && keep.length() > 0) null else normalize(out.distinctBy { it.id }.sortedBy { it.offset })
    } catch (_: Exception) { null }

    // ------------------------------------------------------------------ in die Gliederung übernehmen

    enum class Mode { REPLACE, APPEND, GAPS }

    /** Einträge als Baum (Ebene 1 = oberste Ebene). */
    fun toNodes(entries: List<Entry>): MutableList<PageOps.ONode> {
        val roots = ArrayList<PageOps.ONode>()
        val stack = ArrayList<Pair<Int, PageOps.ONode>>()
        for (e in entries) {
            val n = PageOps.ONode(e.title, e.page, yFromTop = e.yFromTop)
            while (stack.isNotEmpty() && stack.last().first >= e.level) stack.removeAt(stack.lastIndex)
            if (stack.isEmpty()) roots.add(n) else stack.last().second.children.add(n)
            stack.add(e.level to n)
        }
        return roots
    }

    /**
     * Ergebnis mit der vorhandenen Gliederung zusammenführen.
     * [Mode.REPLACE] ersetzt sie, [Mode.APPEND] hängt die neuen Punkte an,
     * [Mode.GAPS] übernimmt nur neue Punkte (samt Unterpunkten) auf Seiten, auf denen die vorhandene Gliederung keinen Punkt hat.
     */
    fun merge(existing: List<PageOps.ONode>, created: List<PageOps.ONode>, mode: Mode): MutableList<PageOps.ONode> = when (mode) {
        Mode.REPLACE -> created.toMutableList()
        Mode.APPEND -> (existing + created).toMutableList()
        Mode.GAPS -> {
            val used = HashSet<Int>()
            fun walk(l: List<PageOps.ONode>) { for (n in l) { if (n.page >= 0) used.add(n.page); walk(n.children) } }
            walk(existing)
            val out = existing.toMutableList()
            // neue Punkte hinter dem letzten vorhandenen Punkt der obersten Ebene mit kleinerer oder gleicher Seite einfügen
            for (n in created.filter { it.page !in used }) {
                val at = out.indexOfLast { it.page in 0..n.page }
                val after = if (at < 0) 0 else at + 1
                // hinter bereits eingefügte neue Punkte derselben Stelle (Reihenfolge bleibt)
                var k = after
                while (k < out.size && out[k].originalIndex < 0 && out[k].page in 0..n.page && out[k] !in existing) k++
                out.add(k, n)
            }
            out
        }
    }
}
