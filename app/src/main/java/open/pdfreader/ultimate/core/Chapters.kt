package open.pdfreader.ultimate.core

/**
 * V20: „Seiten aus Kapitel löschen“ – welche Seiten gehören zu den gewählten Gliederungspunkten?
 *
 * Ein Gliederungspunkt reicht von seiner Stelle im Text bis zum nächsten Gliederungspunkt, der nicht sein
 * Unterpunkt ist; Unterpunkte werden mitgelöscht. Gelöscht wird eine Seite nur, wenn ihr ganzer Text zu
 * gewählten Kapiteln gehört. Eine Seite, auf der ein anderes Kapitel endet oder beginnt, bleibt erhalten
 * ([Plan.shared]) – so wird nie Text eines nicht gewählten Kapitels gelöscht. Seiten ohne Text (Bilder)
 * gehören zu dem Kapitel, das auf oder vor ihnen beginnt.
 */
object Chapters {

    data class Plan(
        /** zu löschende Seiten (0-basiert, aufsteigend) */
        val pages: List<Int>,
        /** zu entfernende Gliederungspunkte (Indizes in der Gliederung, inkl. Unterpunkten) */
        val entries: Set<Int>,
        /** Seiten mit Text gewählter und nicht gewählter Kapitel – bleiben erhalten */
        val shared: List<Int>,
    )

    /** Gewählte Punkte samt aller Unterpunkte (die Gliederung ist in Vorordnung: Unterpunkte folgen direkt). */
    fun withDescendants(outline: List<OutlineEntry>, selected: Set<Int>): Set<Int> {
        val out = HashSet<Int>()
        for (i in selected) {
            if (i !in outline.indices) continue
            out.add(i)
            var j = i + 1
            while (j < outline.size && outline[j].level > outline[i].level) { out.add(j); j++ }
        }
        return out
    }

    /** [descendants] = false: [selected] enthält bereits alle mitzulöschenden Punkte (V26: Gliederungs-Editor). */
    fun plan(rd: ReflowDoc, outline: List<OutlineEntry>, pageCount: Int, selected: Set<Int>, descendants: Boolean = true): Plan {
        val chosen = if (descendants) withDescendants(outline, selected) else selected.filterTo(HashSet()) { it in outline.indices }
        if (chosen.isEmpty()) return Plan(emptyList(), emptySet(), emptyList())
        // Anker: Gliederungspunkte mit Ziel, nach Textstelle geordnet (bei gleicher Stelle gilt der spätere/tiefere)
        val anchors = outline.indices.filter { outline[it].offset >= 0 && outline[it].page >= 0 }
            .sortedWith(compareBy<Int> { outline[it].offset }.thenBy { it })
        if (anchors.isEmpty()) return Plan(emptyList(), chosen, emptyList())
        val offs = IntArray(anchors.size) { outline[anchors[it]].offset }
        fun ownerOf(i: Int): Int {
            var lo = 0; var hi = offs.size - 1; var best = -1
            while (lo <= hi) { val mid = (lo + hi) ushr 1; if (offs[mid] <= i) { best = mid; lo = mid + 1 } else hi = mid - 1 }
            return if (best < 0) -1 else anchors[best]
        }
        val hasText = BooleanArray(pageCount)
        val anyChosen = BooleanArray(pageCount)
        val anyOther = BooleanArray(pageCount)
        val n = minOf(rd.length, rd.charPage.size)
        for (i in 0 until n) {
            val p = rd.charPage[i]
            if (p !in 0 until pageCount || rd.text[i].isWhitespace()) continue
            hasText[p] = true
            if (ownerOf(i).let { it >= 0 && it in chosen }) anyChosen[p] = true else anyOther[p] = true
        }
        // Seiten ohne Text: Kapitel, das zuletzt auf oder vor der Seite beginnt
        val byPage = anchors.sortedWith(compareBy<Int> { outline[it].page }.thenBy { outline[it].offset }.thenBy { it })
        val pages = ArrayList<Int>()
        val shared = ArrayList<Int>()
        for (p in 0 until pageCount) {
            if (hasText[p]) {
                if (anyChosen[p] && !anyOther[p]) pages.add(p) else if (anyChosen[p]) shared.add(p)
            } else {
                val owner = byPage.lastOrNull { outline[it].page <= p } ?: continue
                if (owner in chosen) pages.add(p)
            }
        }
        return Plan(pages, chosen, shared)
    }
}

/** V26: Seitenangaben kompakt („3–7, 9“, 1-basiert). */
fun pagesText(list: List<Int>): String {
    val parts = ArrayList<String>(); var i = 0
    while (i < list.size) { var j = i; while (j + 1 < list.size && list[j + 1] == list[j] + 1) j++; parts.add(if (j > i) "${list[i] + 1}–${list[j] + 1}" else "${list[i] + 1}"); i = j + 1 }
    return parts.joinToString(", ")
}
