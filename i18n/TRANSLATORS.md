# Translating the user interface of “PDF Reader Ultimate”

You translate user-interface strings of an Android PDF reader and annotation app from **German** into one target language.
The app is for the general public. Write the way good, native-quality software in the target language is written
(think of the wording used by Adobe Acrobat, Google apps or the Android system in that language): natural, short, consistent.

## What the app is
A PDF reader with two views of every document:
- **Lesemodus** = *reading mode*: the text is re-flowed like in an e-book. Unique feature: a stylus highlights text directly in this mode.
- **Seitenansicht** = *page view*: the original pages, with tools for annotating, drawing, filling in forms, signing, redacting, measuring.

It also organises pages, edits the outline (bookmarks tree), merges and converts PDFs, translates selected text, and has an
optional AI assistant (the user enters their own API key for Mistral or Google Gemini).

## File format
Input file `src_NN.tsv`, one string per line, fields separated by a TAB:

    id <TAB> context <TAB> German text [<TAB> English reference translation]

- `context` names the source file(s) the string comes from (e.g. `Organizer` = page organiser, `OutlineEditor`, `SettingsActivity`/`settings` = settings screen,
  `ToolHelp` = help texts explaining a tool, `Tools` = tool names, `KiAssist`/`KiClient` = AI assistant, `ConvertUi` = conversion, `arrays:...` = option lists).
  `[PDF]` means the text is printed into a PDF page.
- If a fourth field is present, it is an English translation that was already reviewed. Use it together with the German text to
  understand the meaning and to stay consistent – but translate into your target language, do not copy the English.

Write the output file `out_NN.tsv` (same number, same folder) with exactly one line per input line:

    id <TAB> translation

Nothing else: no header, no comments, no blank lines, no quotes around the text, the same order as the input.

A German text may end with a note in double brackets, e.g. `Stift   ⟦pen (drawing tool), not the stylus device⟧`.
The note explains the meaning; translate only the text before it and do not put the note or the brackets into the translation.

## Hard rules (a checker script enforces them)
1. **Placeholders stay exactly as they are**: `{1}`, `{2}`, `{3}` …; `%d`, `%s`, `%.1f`, `%1$s`; and word placeholders in braces such as
   `{nr}`, `{nr2}`, `{seite}`, `{ueberschrift}`, `{datum}`, `{zeit}`, `{autor}` (the app replaces these exact German words – never translate them).
   You may move placeholders to where the target language needs them.
2. **`\n` is a line break** written as backslash + n. Keep the same number of `\n` in the same logical places. Never produce a real line break inside a string.
3. **Keep leading and trailing spaces** exactly (some strings are fragments that the app joins, e.g. ` in {1} Abschnitten` or `Notiz: `).
4. Keep symbols and special characters: `…` `›` `→` `⋮` `✓` `✕` `●` `▶` `■` `≡` `▾` `·` `–`, emoji, and markers like `(⋮)`.
   Menu paths such as `Einstellungen › Anmerkungen › „…“` keep the `›` and translate the names.
5. Do not translate: product and brand names (ChatGPT, Claude, Gemini, Mistral, DeepL, Google, Wiktionary, Acrobat, Samsung, S Pen, Air Command, Android, PdfBox),
   file extensions and formats (PDF, PDF/A, DjVu, .docx, JPG, PNG, HTML, TTF/OTF), technical PDF terms in Latin letters (AcroForm, Highlight, Underline, StrikeOut, XMP, AES-256, dpi, pt),
   model names, URLs, e-mail addresses, example words in foreign languages (e.g. `s'étale → s'étaler`, `frugaux`).
6. German quotation marks `„…“` become the quotation marks customary in the target language.
7. A string that is only a name or a symbol and is the same in your language may stay unchanged.
8. Use Western digits 0–9 for all numbers.
9. Translate **every** line. Never leave German words in a translation (except the items of rule 5).

## Style
- Buttons, menu items, tabs, tool names: short noun or verb forms as usual in the target language; no full stop.
- Strings in CAPITALS (e.g. `ABBRECHEN`, `FERTIG`, `SPEICHERN`) are buttons: keep capitals if the script has them.
- Messages and explanations: complete, plain sentences; address the user the way software in your language normally does
  (e.g. neutral/polite form; German uses the informal “du” only in a few places – do not copy that if it is unusual).
- Same German term → same translation everywhere (see glossary). Cross-references in explanations (`„Text einfügen“`) must use
  exactly the translation you used for that menu item or tool.
- Length: UI space is tight. Prefer the shorter of two equally good wordings, especially for tool names, buttons and option labels.
- Numbers, units and examples stay; adapt decimal separators only inside running text, never inside placeholders.
- When a text names a language as *the user's own language* (e.g. “Übersetzungen ins Deutsche” as a default target), keep the meaning; the checker does not care.

## Glossary (German → meaning, English term)
| German | Meaning / English |
|---|---|
| Lesemodus | reading mode (re-flowed text view) |
| Seitenansicht | page view (original pages) |
| Markierung, markieren | text highlight / to highlight (text markup annotation: highlight, underline, strikeout, squiggly) |
| Textmarker | highlighter (tool) |
| Anmerkung | annotation |
| Notiz | note – the text stored with an annotation; also the note tool |
| Haftnotiz | sticky note |
| Anfasser | (selection) handles; „Markiermodus Anfasser“ = handle mode |
| Strich (Markiermodus) | stroke mode: drawing the stylus across text highlights at once |
| Stift | **stylus** when it means the pen device (as opposed to the finger); **pen** when it is the drawing tool |
| Stifttaste | stylus button |
| Freihand | freehand / ink |
| Intelligenter Stift / Textmarker | smart pen / smart highlighter |
| Radierer, Pixelradierer | eraser, pixel eraser |
| Legende | callout (text box with arrow) |
| Wolke | cloud (cloud-shaped polygon) |
| Wellenlinie | squiggly underline |
| Durchstreichen / Unterstreichen | strikethrough / underline |
| Einfügehinweis, Ersetzungshinweis | insert-text mark (caret), replace-text mark |
| Stempel | stamp |
| Unterschrift, Unterschriftsfeld | signature, signature field |
| Ausfüllen und Unterschreiben | Fill & Sign (toolbar) |
| Formular vorbereiten | Prepare form (toolbar) |
| Kontrollkästchen, Optionsfeld, Auswahlliste | checkbox, radio button, list/dropdown field |
| Text mit Zeichenabstand / Kammfeld | spaced text / comb field |
| Schwärzen, Redigieren, Schwärzung | to redact, redaction („Redigieren“ is the name of the redaction toolbar) |
| Bereichsredaktion, Seitenredaktion | area redaction, page redaction |
| Reduzieren, Abflachen, einbrennen | flatten (burn annotations into the page) |
| Messen: Distanz, Umfang, Fläche | measure: distance, perimeter, area |
| Werkzeugleiste, Leiste | toolbar |
| Werkzeugkasten | toolbox (collection of file tools on the start screen) |
| Voreinstellung | preset (saved style of a tool) |
| Vorlage | template |
| Stil | style |
| Deckkraft | opacity |
| Strichstärke, Strichstil | stroke width, stroke style |
| Füllung, Füllfarbe | fill, fill colour |
| Einrasten | snap |
| Gliederung | outline (the PDF's bookmark tree / table of contents) |
| Gliederungspunkt | outline entry |
| Lesezeichen | bookmark (user bookmark for a page) |
| Kapitel | chapter |
| Seitenübersicht, Miniaturen | page overview, thumbnails |
| Seiten organisieren | organise pages |
| Seitenbezeichnungen | page labels |
| Zuschneiden | crop |
| Zusammenführen | merge |
| Anhang, Anhänge | attachment(s) (files embedded in the PDF) |
| Ebenen | layers |
| Registerkarte, Tab | tab (open document) |
| Vollbild | full screen |
| Vorlesen | read aloud (text-to-speech) |
| Übersetzen | translate (selected text) |
| KI, KI-Assistent | AI, AI assistant |
| Schlüssel, API-Schlüssel | API key |
| KI-Auftrag, Auftrag | prompt (instruction text sent to an AI app) |
| An KI-App senden | send to AI app |
| Zusammenfassen | summarise |
| Kontingent | quota |
| Vokabel-Textmarker | vocabulary highlighter (its note is the dictionary form of the word) |
| Zitat-Textmarker | quote highlighter (its note is the highlighted text, unchanged) |
| Redewendungs-Textmarker | phrase highlighter (like the quote highlighter, own colour) |
| Grundform | dictionary form / base form (lemma) |
| Verdeckte Lösung (Spoiler) | hidden answer (spoiler): a box that reveals its text when tapped |
| Lösung | answer / solution |
| Debug-Protokoll | debug log |
| Sicherungskopie | backup copy |
| App-Speicher | app storage |
| Zugriff auf alle Dateien | “All files access” (Android permission) |
| Rückgängig / Wiederholen | Undo / Redo |
| Fertig / Abbrechen / Übernehmen / Verwerfen | Done / Cancel / Apply / Discard |
| antippen / lange drücken / ziehen | tap / long-press / drag |
| Zwischenablage | clipboard |
| Dateimanager | file manager |

## Procedure
1. Read this guide and the note about your language in your task.
2. For each chunk assigned to you: read `src_NN.tsv`, translate, write `out_NN.tsv`.
3. Run the checker and fix every ERROR it reports (edit the output file), until it prints `0 errors`:

       python3 tools/i18n/validate.py <folder>/src_NN.tsv <folder>/out_NN.tsv

4. Finally report in two or three sentences: which chunks are done, and any term you were unsure about.
