package open.pdfreader.ultimate.core

import java.text.Normalizer

/**
 * V27: „Zu Vokabel umwandeln“ – markiertes französisches Wort in seine Grundform (Lemma):
 * „S'étale“ → „s'étaler“, „relayé“ → „relayer“, „attributions“ → „attribution“.
 *
 * Offline-Wörterbuch (assets/vocab/fr_lemmas.tsv, ~250 000 Formen): sortierte UTF-8-Zeilen
 * „Form\tGrundform1|Grundform2“. Quellen: „Lemmatization Lists“ von Michal Boleslav Měchura (ODbL)
 * und das Wörterbuch von simplemma (MIT). Mehrdeutige Formen („lave“ → laver/lave) werden über das
 * Wort davor entschieden: s'/se, il, ne … → Verb; Artikel/Begleiter → Nomen.
 */
object Vocab {
    const val ASSET = "vocab/fr_lemmas.tsv"

    /** Sortiertes Wörterbuch im Speicher (Bytes + Zeilenanfänge, binäre Suche). */
    class Dict(private val data: ByteArray) {
        private val starts: IntArray
        init {
            var n = 0
            for (b in data) if (b == '\n'.code.toByte()) n++
            if (data.isNotEmpty() && data.last() != '\n'.code.toByte()) n++
            val st = IntArray(n); var k = 0; var lineStart = 0
            for (i in data.indices) if (data[i] == '\n'.code.toByte()) { if (i > lineStart) st[k++] = lineStart; lineStart = i + 1 }
            if (lineStart < data.size) st[k++] = lineStart
            starts = if (k == n) st else st.copyOf(k)
        }
        val size get() = starts.size

        private fun compareKey(line: Int, key: ByteArray): Int {
            var p = starts[line]; var i = 0
            while (true) {
                val b = if (p < data.size && data[p] != '\t'.code.toByte() && data[p] != '\n'.code.toByte()) data[p].toInt() and 0xFF else -1
                val c = if (i < key.size) key[i].toInt() and 0xFF else -1
                if (b != c) return b - c
                if (b == -1) return 0
                p++; i++
            }
        }

        /** Grundformen zu einer Form (genaue Schreibweise), wichtigste zuerst; leer = unbekannt. */
        fun lookup(form: String): List<String> {
            if (form.isEmpty()) return emptyList()
            val key = form.toByteArray(Charsets.UTF_8)
            var lo = 0; var hi = starts.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val c = compareKey(mid, key)
                when {
                    c < 0 -> lo = mid + 1
                    c > 0 -> hi = mid - 1
                    else -> {
                        val s = starts[mid] + key.size + 1
                        var e = s
                        while (e < data.size && data[e] != '\n'.code.toByte()) e++
                        return String(data, s, e - s, Charsets.UTF_8).split('|').filter { it.isNotEmpty() }
                    }
                }
            }
            return emptyList()
        }
    }

    @Volatile var loaded: Dict? = null
        private set

    /** Wörterbuch laden (einmalig, ~5 MB); [read] liefert die Datei. */
    @Synchronized fun dict(read: () -> ByteArray): Dict = loaded ?: Dict(read()).also { loaded = it }
    /** Für Tests: Wörterbuch wieder entladen. */
    @Synchronized fun unload() { loaded = null }
    fun dict(ctx: android.content.Context): Dict = loaded ?: dict { ctx.assets.open(ASSET).use { it.readBytes() } }

    /**
     * Ergebnis: [text] = neue Anmerkung; [found] = Grundform gefunden; [word] = das nachzuschlagende Einzelwort
     * (für den Online-Rückgriff), null bei Wortgruppen.
     */
    class Result(val text: String, val found: Boolean, val word: String?, private val reflexive: Boolean = false,
                 private val hAspire: Boolean = false, private val article: String? = null) {
        /** Grundform (z. B. aus dem Online-Wörterbuch) mit „s'/se“ bzw. Artikel zusammensetzen. */
        fun compose(lemma: String): String = Vocab.compose(lemma, reflexive, hAspire, article)
    }

    private val ELIDED = setOf("l", "d", "j", "m", "t", "s", "n", "qu", "c", "jusqu", "lorsqu", "puisqu", "quoiqu")
    private val SUBJECT = setOf("je", "j'", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles", "qui")
    private val REFLEXIVE = setOf("se", "s'", "me", "m'", "te", "t'", "nous", "vous")
    private val NEGATION = setOf("ne", "n'")
    private val AUX = setOf(
        "suis", "es", "est", "sommes", "êtes", "sont", "étais", "était", "étions", "étiez", "étaient", "serai", "sera", "serons",
        "serez", "seront", "serait", "seraient", "soit", "soient", "ai", "as", "a", "avons", "avez", "ont", "avais", "avait",
        "avions", "aviez", "avaient", "aurai", "aura", "aurons", "aurez", "auront", "aurait", "auraient", "ait", "aient", "eu", "été",
    )
    /** Begleiter mit Geschlecht – bleiben vor dem Nomen stehen („la policlinique“). */
    private val ARTICLE_KEEP = setOf("le", "la", "un", "une")
    /** Begleiter ohne Geschlechtsangabe – fallen weg („les attributions“ → „attribution“). */
    private val DETERMINER = setOf(
        "l'", "les", "des", "du", "de", "d'", "au", "aux", "ces", "ce", "cet", "cette", "mon", "ton", "son", "ma", "ta", "sa", "mes",
        "tes", "ses", "notre", "votre", "leur", "leurs", "nos", "vos", "chaque", "plusieurs", "quelques", "certains", "certaines",
    )
    private val NOUN_CONTEXT = ARTICLE_KEEP + DETERMINER + setOf("les", "l'")
    private val TRIM_START = "«»\"“”„‚‘'([{<¿¡-–—•·*"
    private val TRIM_END = ",.;:!?…»\"“”)]}>-–—•·*"

    private enum class Mode { NONE, VERB, NOUN }

    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
        .replace('’', '\'').replace('ʼ', '\'').replace('‘', '\'').replace('´', '\'').replace('­', ' ')
        // V29: geschützte und schmale Leerzeichen (« frugaux ») wie normale Leerzeichen behandeln
        .replace(Regex("[\\s\\u00A0\\u2000-\\u200B\\u202F\\u205F\\u3000]+"), " ").trim()

    private fun isInfinitive(w: String) = w.endsWith("er") || w.endsWith("ir") || w.endsWith("re") || w.endsWith("oir") || w.endsWith("ïr")

    /** Token aufteilen, Apostroph-Vorsilben („s'“, „l'“, „qu'“) abtrennen. */
    private fun tokens(text: String): List<String> {
        val out = ArrayList<String>()
        for (raw in text.split(' ')) {
            val t = raw.trimStart { it in TRIM_START && it != '\'' }.trimEnd { it in TRIM_END }
            if (t.isEmpty()) continue
            val a = t.indexOf('\'')
            if (a in 1 until t.length - 1 && t.substring(0, a).lowercase() in ELIDED) {
                out.add(t.substring(0, a + 1)); out.add(t.substring(a + 1))
            } else out.add(if (t.endsWith("'") && t.dropLast(1).lowercase() in ELIDED) t else t.trimEnd('\''))
        }
        return out
    }

    /** Wortart aus dem Text davor erraten. */
    private fun contextMode(before: String): Mode {
        val w = tokens(norm(before).takeLast(60)).map { it.lowercase() }
        val last = w.lastOrNull() ?: return Mode.NONE
        val prev = w.getOrNull(w.size - 2)
        return when {
            last in REFLEXIVE || last in SUBJECT || last in NEGATION || last in AUX -> Mode.VERB
            (last == "le" || last == "la" || last == "les" || last == "l'") && (prev in SUBJECT || prev in NEGATION) -> Mode.VERB
            last in NOUN_CONTEXT -> Mode.NOUN
            else -> Mode.NONE
        }
    }

    /** „oeil|œil“ → „œil“ (richtige Schreibung bevorzugen); Datenfehler „aujourd'hui“ → „aujourd'huie“ verwerfen. */
    private fun ligatures(l: List<String>, w: String): List<String> {
        val out = l.filter { c -> !(c.contains("oe") && c.replace("oe", "œ") in l) && !(c.contains("ae") && c.replace("ae", "æ") in l) }
            .filter { c -> !(c == w + "e" && l.size > 1) }
        return out.ifEmpty { l }
    }

    private fun candidates(d: Dict, word: String): Pair<List<String>, Boolean> {
        val lower = word.lowercase()
        d.lookup(lower).takeIf { it.isNotEmpty() }?.let { return ligatures(it, lower) to false }
        if (word != lower) d.lookup(word).takeIf { it.isNotEmpty() }?.let { return it to true }   // Eigenname
        for (v in listOf(lower.replace("œ", "oe"), lower.replace("oe", "œ"), lower.replace("æ", "ae"))) if (v != lower)
            d.lookup(v).takeIf { it.isNotEmpty() }?.let { return it to false }
        return emptyList<String>() to false
    }

    private fun choose(cands: List<String>, word: String, mode: Mode): String {
        val w = word.lowercase()
        return when (mode) {
            Mode.VERB -> cands.firstOrNull { it != w && isInfinitive(it) } ?: cands.firstOrNull { isInfinitive(it) } ?: cands.first()
            Mode.NOUN -> cands.firstOrNull { it == w }
                ?: cands.firstOrNull { (w.endsWith("s") || w.endsWith("x")) && it == w.dropLast(1) }   // „les communes“ → commune
                ?: cands.firstOrNull { !isInfinitive(it) } ?: cands.first()
            Mode.NONE -> cands.first()
        }
    }

    /** „s'“ vor Vokal und stummem h („s'étaler“, „s'habiller“), sonst „se “ („se laver“, „se hâter“). */
    internal fun compose(lemma: String, reflexive: Boolean, hAspire: Boolean, article: String?): String {
        val first = lemma.firstOrNull()?.lowercaseChar()
        return when {
            reflexive -> if (first != null && (first in "aeiouyâàäéèêëîïôöûùüœæ" || (first == 'h' && !hAspire))) "s'$lemma" else "se $lemma"
            article != null -> "$article $lemma"
            else -> lemma
        }
    }

    /**
     * Markierten Text in eine Vokabel umwandeln. [before] = Text unmittelbar vor der Markierung (für die Wortart).
     * Null bei leerem Text. Wortgruppen (mehr als ein Wort außer Begleiter, „se“, Hilfsverb) bleiben – nur der
     * Satzanfang wird kleingeschrieben.
     */
    fun convert(d: Dict, marked: String, before: String = ""): Result? {
        val text = norm(marked)
        var t = tokens(text).toMutableList()
        if (t.isEmpty()) return null
        t.removeAll { it.lowercase() in NEGATION }
        if (t.size >= 2 && t.last().lowercase() in setOf("pas", "plus", "jamais", "point")) t.removeAt(t.lastIndex)
        if (t.isEmpty()) return null
        var mode = contextMode(before)
        var reflexive = false
        var hAspire = false
        var article: String? = null
        fun low(i: Int) = t[i].lowercase()
        // Subjekt: „il relaie“, „nous nous lavons“ (erstes „nous“ = Subjekt, zweites = reflexiv)
        if (t.size >= 2 && low(0) in SUBJECT && (low(0) !in REFLEXIVE || t.size == 2 || low(1) in REFLEXIVE)) { t.removeAt(0); mode = Mode.VERB }
        if (t.size >= 2 && low(0) in REFLEXIVE) {
            // „se hâte“: „se“ direkt vor h → h aspiré
            hAspire = low(0) == "se" && low(1).startsWith("h")
            reflexive = true; t.removeAt(0); mode = Mode.VERB
        }
        while (t.size >= 2 && low(0) in AUX) { t.removeAt(0); mode = Mode.VERB; hAspire = false }   // „a été relayé“
        if (t.size >= 2 && low(0) in ARTICLE_KEEP) { article = low(0); t.removeAt(0); mode = Mode.NOUN }
        else if (t.size >= 2 && low(0) in DETERMINER) { t.removeAt(0); mode = Mode.NOUN }
        if (t.size != 1) {
            // Wortgruppe: unverändert, Satzanfang klein
            val phrase = text.trim { it in TRIM_END || it in TRIM_START && it != '\'' }
            val out = if (phrase.length > 1 && phrase[0].isUpperCase() && phrase[1].isLowerCase()) phrase[0].lowercaseChar() + phrase.substring(1) else phrase
            return Result(out, false, null)
        }
        val word = t.single()
        if (word.none { it.isLetter() }) return Result(word, false, null)
        val (cands, proper) = candidates(d, word)
        if (cands.isEmpty()) return Result(compose(word.lowercase(), reflexive, hAspire, article), false, word, reflexive, hAspire, article)
        val lemma = choose(cands, word, mode).let { if (proper) it else it.lowercase() }
        return Result(compose(lemma, reflexive, hAspire, article), true, word, reflexive, hAspire, article)
    }
}
