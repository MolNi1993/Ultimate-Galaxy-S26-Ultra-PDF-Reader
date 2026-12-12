package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr

/** V46: Anweisungen an die KI (Zusammenfassen, Fragen an das Dokument). */
object KiPrompts {

    val LANGS = listOf("de" to tr("Deutsch"), "fr" to tr("Französisch"), "en" to tr("Englisch"), "doc" to tr("Sprache des Dokuments"),
        "es" to tr("Spanisch"), "pt" to tr("Portugiesisch"), "it" to tr("Italienisch"), "nl" to tr("Niederländisch"),
        "zh" to tr("Chinesisch"), "hi" to tr("Hindi"), "ar" to tr("Arabisch"), "bn" to tr("Bengalisch"), "ru" to tr("Russisch"), "ur" to tr("Urdu"), "lb" to tr("Luxemburgisch"))

    fun langRule(lang: String) = when (lang) {
        "fr" -> "Antworte auf Französisch."
        "en" -> "Antworte auf Englisch."
        "lb" -> "Antworte auf Luxemburgisch."
        "doc" -> "Antworte in der Sprache des Dokuments."
        "es" -> "Antworte auf Spanisch."
        "pt" -> "Antworte auf Portugiesisch."
        "it" -> "Antworte auf Italienisch."
        "nl" -> "Antworte auf Niederländisch."
        "zh" -> "Antworte auf Chinesisch (vereinfachte Schriftzeichen)."
        "hi" -> "Antworte auf Hindi."
        "ar" -> "Antworte auf Arabisch."
        "bn" -> "Antworte auf Bengalisch."
        "ru" -> "Antworte auf Russisch."
        "ur" -> "Antworte auf Urdu."
        else -> "Antworte auf Deutsch."
    }

    val LENGTHS = listOf("short" to tr("3 Sätze"), "bullets" to tr("Stichpunkte"), "long" to tr("Ausführlich"))

    fun lengthRule(len: String) = when (len) {
        "short" -> "Höchstens drei Sätze."
        "long" -> "Ausführlich in mehreren kurzen Absätzen (etwa 150 bis 300 Wörter) mit den wichtigsten Einzelheiten, Namen und Zahlen."
        else -> "Drei bis sieben knappe Stichpunkte, jeder in einer eigenen Zeile und mit „• “ am Anfang."
    }

    fun summarySystem(lang: String, len: String, extra: String) = buildString {
        append("Du fasst einen Abschnitt aus einer PDF zusammen (ein Kapitel, einen Artikel oder eine markierte Textstelle). ")
        append(langRule(lang)).append(' ').append(lengthRule(len)).append(' ')
        append("Gib nur die Zusammenfassung aus: keine Einleitung wie „Hier ist …“, keine Überschrift, keine Seitenangaben, kein Markdown außer den Stichpunkten. ")
        append("Bleib beim Inhalt des Textes und erfinde nichts dazu. ")
        append("Ist der Text ein Lehrbuch- oder Übungsteil, nenne Thema, Lernziele und wichtige Wendungen oder Grammatik. ")
        append("Ist der Text ein Zeitungsartikel, nenne zuerst, worum es geht, dann die wichtigsten Fakten.")
        if (extra.isNotBlank()) append("\nZusätzliche Anweisung: ").append(extra.trim())
    }

    fun summaryUser(title: String, pages: String, text: String, shortened: Boolean) = buildString {
        if (title.isNotBlank()) append("Titel: ").append(title).append('\n')
        if (pages.isNotBlank()) append("Seiten: ").append(pages).append('\n')
        if (shortened) append("(Der Abschnitt ist sehr lang; es folgen gleichmäßig verteilte Auszüge.)\n")
        append("\nText:\n").append(text)
    }

    /** Anweisung für „Fragen an das Dokument“ mit den Auszügen als Grundlage. */
    fun askSystem(docName: String, scope: String, lang: String, outline: String, excerpts: String, partial: Boolean) = buildString {
        append("Du beantwortest Fragen zu einem Dokument (Datei „").append(docName).append("“). ")
        append("Grundlage sind ausschließlich die Texte unten").append(if (partial) " – passende Auszüge aus einem längeren Dokument" else "").append(". ")
        append("Seitenwechsel sind mit [S. n] markiert. Belege jede inhaltliche Aussage mit der Seite in eckigen Klammern im Format [S. n] ")
        append("(mehrere Seiten: [S. 3, 7]; Bereich: [S. 3–5]). Verwende nur Seitenzahlen, die in den Texten vorkommen. ")
        append("Steht die Antwort nicht in den Texten, sage das klar und rate nicht; allgemeines Wissen darfst du dann nur ausdrücklich als solches gekennzeichnet ergänzen. ")
        append(langRule(lang)).append(" Antworte knapp und sachlich; Aufzählungen nur, wenn sie helfen.\n\n")
        append("Bereich: ").append(scope).append('\n')
        if (outline.isNotBlank()) append("\nGliederung des Dokuments (Titel – Seite):\n").append(outline).append('\n')
        append("\nTexte:\n").append(excerpts)
    }

    /** Gliederung als kompakte Liste für die Frage-Anweisung. */
    fun outlineText(rd: ReflowDoc, max: Int = 4000): String {
        val sb = StringBuilder()
        for (o in rd.outline) {
            val line = "  ".repeat((o.level).coerceIn(0, 4)) + o.title.trim() + (if (o.page >= 0) " – ${o.page + 1}" else "") + "\n"
            if (sb.length + line.length > max) { sb.append("…\n"); break }
            sb.append(line)
        }
        return sb.toString().trimEnd()
    }

    /** Übergabe an ChatGPT/Claude (eigene App): Auftrag mit Frage und Textgrundlage. */
    fun handoff(docName: String, question: String, excerpts: String) = buildString {
        append("Beantworte die folgende Frage zum Dokument „").append(docName).append("“ nur anhand der Auszüge darunter und nenne die Seiten ([S. n]).\n\n")
        append("Frage: ").append(question.ifBlank { "(bitte hier eingeben)" }).append("\n\nAuszüge:\n").append(excerpts)
    }
}
