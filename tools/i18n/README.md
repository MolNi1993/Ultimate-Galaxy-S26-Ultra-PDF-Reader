# Translation tooling

The app keeps its user-interface texts in the Kotlin and XML sources **in German**. The German text is the lookup key:
`tr("…")`, `tr("… {1} …", value)`, `trc("context", "…")` and, for text written into PDF pages, `trp("…")`
(see `app/src/main/java/…/i18n/I18n.kt`). At run time the app reads line-aligned tables from
`app/src/main/assets/i18n/`: `keys.txt` (the German keys) and one `<language>.txt` per language.
`de_public.txt` holds a clearer German wording for specialised functions; it is used by the public edition only.
If a translation is missing the app falls back to English, then to German.

Working files live in `i18n/`:

| File | Content |
|---|---|
| `i18n/keys.json` | all keys with a permanent id and the source files that use them |
| `i18n/source.json` | the German texts handed to translators (public wording, with notes in ⟦…⟧) |
| `i18n/tr/<language>/all.json` | translations by id, each with the German text it was made from |
| `i18n/extra_keys.txt` | keys that the scanner cannot see (names that are stored in settings and translated on display) |
| `i18n/TRANSLATORS.md` | rules and glossary for translators |

Run everything from the project root.

1. **Collect keys** after changing texts in the sources: `python3 tools/i18n/keys.py . i18n`
2. **Public German wording and translator source**: `python3 tools/i18n/public_de.py . i18n`
3. **Hand out what is new or changed** for a language (here French, one file, with the English text as reference):
   `python3 tools/i18n/mkchunks.py i18n fr 1 --ref en --only-missing --start 30` → `i18n/tr/fr/src_30.tsv`
4. Translate into `i18n/tr/fr/out_30.tsv` (`id<TAB>translation`) following `i18n/TRANSLATORS.md`.
5. **Check**: `python3 tools/i18n/validate.py i18n/tr/fr/src_30.tsv i18n/tr/fr/out_30.tsv`
   (placeholders, line breaks, leading and trailing spaces; add `--partial` if the file holds corrections for a few ids only).
6. **Merge and write the tables**: `sh tools/i18n/build.sh . i18n fr`
   (merges `out_*.tsv`, makes quoted names of buttons and menu items match their own translation, writes `assets/i18n/fr.txt`).
   Delete the merged `src_*.tsv` and `out_*.tsv` afterwards.

The unit test `V48Test.tablesAreCompleteAndConsistent` fails if a table is incomplete or a placeholder differs.

A new language needs an entry in `I18n.LANGS`, a table `assets/i18n/<code>.txt`, and – if its script is not Latin –
nothing else: text written into PDF pages then uses English, because the embedded fonts cover Latin script only.
