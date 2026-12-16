package open.pdfreader.ultimate.ui

import open.pdfreader.ultimate.i18n.I18n
import open.pdfreader.ultimate.i18n.tr
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import android.view.View
import com.google.android.material.appbar.MaterialToolbar
import open.pdfreader.ultimate.BuildConfig
import open.pdfreader.ultimate.R
import open.pdfreader.ultimate.io.DebugLog
import open.pdfreader.ultimate.io.DocSource
import open.pdfreader.ultimate.io.Prefs
import java.io.File

/** V5: Einstellungen wie in der Vorlage – Suchfeld, Kategorien mit Symbolen, Unterseiten. */
class SettingsActivity : AppCompatActivity(), PreferenceFragmentCompat.OnPreferenceStartScreenCallback {
    private lateinit var tb: MaterialToolbar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        I18n.apply(findViewById<android.view.View>(android.R.id.content))
        tb = findViewById(R.id.toolbar)
        tb.navigationIcon = LineIcon(this, Ic.BACK, Xo.TEXT)
        tb.navigationContentDescription = tr("Zurück")
        tb.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        findViewById<android.widget.ImageView>(R.id.searchIcon).setImageDrawable(LineIcon(this, Ic.SEARCH, Xo.TEXT))
        val st = findViewById<android.widget.EditText>(R.id.searchText)
        st.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { search(s?.toString().orEmpty()) }
        })
        if (savedInstanceState == null) supportFragmentManager.beginTransaction().replace(R.id.settings, Fragment()).commit()
        // V46: direkt eine Unterseite öffnen (z. B. „Einstellungen KI-Assistent …“ aus dem Leser)
        if (savedInstanceState == null) intent.getStringExtra("screen")?.let { sc -> supportFragmentManager.executePendingTransactions(); open(sc, null) }
        supportFragmentManager.addOnBackStackChangedListener { updateHeader() }
        updateHeader()
    }

    private fun updateHeader() {
        val sub = supportFragmentManager.backStackEntryCount > 0
        findViewById<View>(R.id.searchBox).visibility = if (sub) View.GONE else View.VISIBLE
        if (!sub) tb.title = tr("Einstellungen")
    }

    fun setScreenTitle(t: CharSequence?) { if (supportFragmentManager.backStackEntryCount > 0) tb.title = t }

    override fun onPreferenceStartScreen(caller: PreferenceFragmentCompat, pref: PreferenceScreen): Boolean {
        open(pref.key, null)
        return true
    }

    private fun open(screen: String, scrollTo: String?) {
        findViewById<View>(R.id.results).visibility = View.GONE
        val f = Fragment().apply { arguments = Bundle().apply { putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, screen); scrollTo?.let { putString("scroll", it) } } }
        supportFragmentManager.beginTransaction().replace(R.id.settings, f).addToBackStack(screen).commit()
    }

    /** Volltextsuche über alle Einstellungen (Titel und Beschreibung). */
    private fun search(q: String) {
        val box = findViewById<View>(R.id.results)
        val col = findViewById<android.widget.LinearLayout>(R.id.resultsCol)
        col.removeAllViews()
        if (q.isBlank()) { box.visibility = View.GONE; return }
        box.visibility = View.VISIBLE
        val root = PreferenceManager(this).inflateFromResource(this, R.xml.settings, null)
        val hits = ArrayList<Triple<Preference, String, String>>()
        fun walk(g: PreferenceGroup, screen: String?, crumb: String) {
            for (i in 0 until g.preferenceCount) {
                val p = g.getPreference(i)
                when (p) {
                    is PreferenceScreen -> walk(p, p.key, p.title.toString())
                    is PreferenceGroup -> walk(p, screen, crumb)
                    else -> if (screen != null && listOf(p.title, p.summary).any { it?.toString()?.contains(q.trim(), ignoreCase = true) == true }) hits.add(Triple(p, screen, crumb))
                }
            }
        }
        walk(root, null, "")
        if (hits.isEmpty()) col.addView(Xo.text(this, tr("Keine Einstellung gefunden."), 16f, Xo.TEXT2).apply { setPadding(Xo.dp(this@SettingsActivity, 20f), Xo.dp(this@SettingsActivity, 20f), 0, 0) })
        for ((p, screen, crumb) in hits) col.addView(Xo.row(this, null, p.title ?: "", crumb) { open(screen, p.key) })
    }

    class Fragment : PreferenceFragmentCompat() {
        private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) {
                requireContext().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                Prefs(requireContext()).exportFolder = uri.toString()
                preferenceManager.sharedPreferences?.edit()?.putString("export_target", "folder")?.apply()
                DebugLog.i("Exportordner: $uri")
                refresh()
            }
        }

        // V20 (4b): Ordner für alle übrigen neuen Dateien
        private val pickSaveFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) {
                requireContext().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                Prefs(requireContext()).saveFolder = uri.toString()
                preferenceManager.sharedPreferences?.edit()?.putString("save_target", "folder")?.apply()
                findPreference<androidx.preference.ListPreference>("save_target")?.value = "folder"
                DebugLog.i("Standardordner: $uri")
                refresh()
            }
        }

        // V33 (Punkt 4): Ordner für die Lesemodus-Daten
        private val pickReflowFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            if (uri != null) {
                val ctx = requireContext().applicationContext
                try {
                    ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (e: Exception) { DebugLog.w("Ordnerrecht: $e") }
                Prefs(ctx).reflowFolder = uri.toString()
                DebugLog.i("Ordner für Lesemodus-Daten: $uri")
                refresh()
                Thread {
                    val n = open.pdfreader.ultimate.io.ReflowStore(ctx).moveInternalToFolder()
                    if (n > 0) activity?.runOnUiThread { Toast.makeText(ctx, if (n == 1) tr("1 vorhandene Lesemodus-Fassung in den Ordner verschoben") else tr("{1} vorhandene Lesemodus-Fassungen in den Ordner verschoben", n), Toast.LENGTH_SHORT).show() }
                }.start()
            }
        }

        // V49 (Punkt 13): fester Ordner für ein Werkzeug
        private var folderFor: Tool? = null
        private val pickToolFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
            val t = folderFor ?: return@registerForActivityResult
            folderFor = null
            val ctx = requireContext()
            if (uri != null) {
                try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) { DebugLog.w("Ordnerrecht: $e") }
                StorePlaces.setFolder(ctx, t, uri.toString())
                StorePlaces.set(ctx, t, StorePlaces.FOLDER)
                DebugLog.i("Speicherort ${t.name}: $uri")
            }
            refresh()
        }

        /** V49: Speicherorte der Werkzeuge, Menüs der Seitenübersicht, Erklärungen ein/aus. */
        private fun setupV49(ctx: android.content.Context) {
            for (t in StorePlaces.TOOLS) findPreference<androidx.preference.ListPreference>(StorePlaces.key(t))?.let { lp ->
                val vals = StorePlaces.values(t)
                lp.entries = vals.map { StorePlaces.label(it, t) }.toTypedArray()
                lp.entryValues = vals.toTypedArray()
                lp.value = StorePlaces.value(ctx, t)
                lp.setOnPreferenceChangeListener { _, v ->
                    if (v == StorePlaces.FOLDER) { folderFor = t; pickToolFolder.launch(null); false }
                    else { StorePlaces.set(ctx, t, v.toString()); view?.post { refresh() }; true }
                }
            }
            findPreference<Preference>("menu_pages_custom")?.setOnPreferenceClickListener { MenuCustom.editor(requireActivity(), MenuCustom.PAGES) { refresh() }; true }
            findPreference<Preference>("menu_pages_edit_custom")?.setOnPreferenceClickListener { MenuCustom.editor(requireActivity(), MenuCustom.EDIT) { refresh() }; true }
            findPreference<androidx.preference.SwitchPreferenceCompat>("settings_descriptions")?.setOnPreferenceChangeListener { _, _ ->
                // neu aufbauen, damit die Erklärungen erscheinen bzw. verschwinden
                view?.post { activity?.recreate() }; true
            }
            if (!SettingsLook.descriptions(ctx)) SettingsLook.hideDescriptions(preferenceScreen)
        }

        /** V48: Sprache der Oberfläche, Zusatzmodule, Hilfe und Einführung. */
        private fun setupV48(ctx: android.content.Context) {
            findPreference<Preference>("version")?.title = open.pdfreader.ultimate.BuildConfig.APP_NAME
            findPreference<androidx.preference.ListPreference>("ui_language")?.let { lp ->
                lp.entries = I18n.LANGS.map { it.native }.toTypedArray()
                lp.entryValues = I18n.LANGS.map { it.code }.toTypedArray()
                lp.value = I18n.lang
                lp.summary = I18n.LANGS.firstOrNull { it.code == I18n.lang }?.native
                lp.setOnPreferenceChangeListener { _, v ->
                    val code = v.toString()
                    if (code != I18n.lang) com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                        .setTitle(tr("Sprache ändern"))
                        .setMessage(tr("Die App wird neu gestartet, damit alle Texte in der neuen Sprache erscheinen. Offene Änderungen sind gespeichert."))
                        .setNegativeButton(tr("Abbrechen"), null)
                        .setPositiveButton(tr("Neu starten")) { _, _ ->
                            I18n.setLanguage(ctx, code)
                            open.pdfreader.ultimate.io.LangDefaults.apply(ctx, code)
                            DebugLog.i("Sprache der Oberfläche: $code")
                            AppRestart.restart(requireActivity())
                        }.show()
                    false
                }
            }
            findPreference<Preference>("help")?.setOnPreferenceClickListener { startActivity(Intent(ctx, HelpActivity::class.java)); true }
            findPreference<Preference>("intro")?.setOnPreferenceClickListener {
                startActivity(Intent(ctx, OnboardingActivity::class.java).putExtra(Onboarding.EXTRA_INTRO_ONLY, true)); true
            }
            for (k in listOf(Modules.LEARN, Modules.AI_SHARE)) findPreference<androidx.preference.SwitchPreferenceCompat>(k)?.setOnPreferenceChangeListener { _, v ->
                Modules.set(ctx, k, v == true); DebugLog.i("Zusatzmodul $k: $v"); view?.post { applyModules() }; true
            }
            applyModules()
        }

        /** V48: Einstellungen ausgeschalteter Zusatzmodule ausblenden. */
        private fun applyModules() {
            findPreference<Preference>("c_vocab")?.isVisible = Modules.learn
            for (k in listOf("cat_ai_app", "cat_ai_texts", "cat_ai_copy")) findPreference<Preference>(k)?.isVisible = Modules.aiShare
            findPreference<androidx.preference.ListPreference>("default_pen_tool")?.let { lp ->
                val all = resources.getStringArray(R.array.pen_tool_values); val labels = I18n.array(requireContext(), R.array.pen_tool_labels)
                val keep = all.indices.filter { i -> try { Modules.visible(Tool.valueOf(all[i])) } catch (_: Exception) { true } }
                lp.entryValues = keep.map { all[it] }.toTypedArray(); lp.entries = keep.map { labels[it] }.toTypedArray()
            }
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            // V48: Die Vorgabe für die Dateiendung des Markierungsexports steht deutsch in der XML – vorher in der Oberflächensprache festhalten
            preferenceManager.sharedPreferences?.let { sp -> if (!sp.contains("export_suffix")) sp.edit().putString("export_suffix", tr("_Markierungen")).commit() }
            setPreferencesFromResource(R.xml.settings, rootKey)
            I18n.apply(preferenceScreen)
            val ctx = requireContext()
            mapOf("s_general" to Ic.GEAR, "s_custom" to Ic.PALETTE, "s_view" to Ic.FILES, "s_annot" to Ic.PEN, "s_pen" to Ic.PEN_SET, "s_share" to Ic.SHARE,
                "s_translate" to Ic.TRANSLATE, "s_debug" to Ic.BUG, "s_outline" to Ic.LIST, "s_ki" to Ic.GPT,
                "s_merge" to Ic.MERGE, "s_storage" to Ic.FOLDER).forEach { (k, ic) ->
                findPreference<Preference>(k)?.icon = LineIcon(ctx, ic, Xo.TEXT, 24f)
            }
            setupV48(ctx)
            setupV49(ctx)
            findPreference<Preference>("export_folder_pick")?.setOnPreferenceClickListener { pickFolder.launch(null); true }
            // V46: KI-Assistent – Fragenverlauf aller Dokumente löschen
            findPreference<Preference>("ki_history_clear")?.setOnPreferenceClickListener {
                val n = File(ctx.filesDir, "ki").listFiles()?.count { it.delete() } ?: 0
                Toast.makeText(ctx, if (n == 0) tr("Kein Verlauf vorhanden.") else tr("Verlauf von {1} {2} gelöscht.", n, if (n == 1) tr("Dokument") else tr("Dokumenten")), Toast.LENGTH_SHORT).show()
                true
            }
            findPreference<androidx.preference.EditTextPreference>("ki_summary_extra")?.setOnBindEditTextListener { it.isSingleLine = false; it.maxLines = 4 }
            findPreference<Preference>("save_folder_pick")?.setOnPreferenceClickListener { pickSaveFolder.launch(null); true }
            // V20: aus dem „⋮“-Menü des Lesers hierher verschoben
            findPreference<Preference>("toolbars_edit")?.setOnPreferenceClickListener { ToolbarSettings.show(requireActivity() as AppCompatActivity); true }
            findPreference<Preference>("shortcuts")?.setOnPreferenceClickListener { ToolbarSettings.showShortcuts(requireActivity() as AppCompatActivity); true }
            // V23: Auswahlmenüs anpassen, Debug-Protokoll
            findPreference<Preference>("selmenu_page_edit")?.setOnPreferenceClickListener { SelMenuEditor(requireActivity() as AppCompatActivity, SelMenu.PAGE).show(); true }
            findPreference<Preference>("selmenu_read_edit")?.setOnPreferenceClickListener { SelMenuEditor(requireActivity() as AppCompatActivity, SelMenu.READ).show(); true }
            // V45 (11): Apps für markierten Text
            findPreference<Preference>("text_apps_edit")?.setOnPreferenceClickListener { TextApps.manage(requireActivity()) { refresh() }; true }
            // V45 (13b): erweiterte Menüs („⋮“)
            findPreference<Preference>("selmore_page_edit")?.setOnPreferenceClickListener { SelMenuEditor(requireActivity() as AppCompatActivity, SelMenu.MORE_PAGE).show(); true }
            findPreference<Preference>("selmore_read_edit")?.setOnPreferenceClickListener { SelMenuEditor(requireActivity() as AppCompatActivity, SelMenu.MORE_READ).show(); true }
            findPreference<Preference>("debug_log")?.setOnPreferenceClickListener { startActivity(Intent(requireContext(), LogActivity::class.java)); true }
            // V25: Protokollierung sofort umschalten
            findPreference<androidx.preference.ListPreference>("debug_log_mode")?.setOnPreferenceChangeListener { _, v ->
                DebugLog.applyMode(requireContext().applicationContext, v.toString()); view?.post { refresh() }; true
            }
            // V29: Vokabel-Textmarker – beide Farben verschieden halten (gleiche Wahl tauscht die andere Farbe)
            // V45: auch der Ausdruck-Textmarker (A) – alle drei Farben verschieden
            val fixed = listOf("vocab_tool_vocab_color", "vocab_tool_copy_color", "vocab_tool_expr_color")
            for (k in fixed) {
                findPreference<androidx.preference.ListPreference>(k)?.setOnPreferenceChangeListener { p, v ->
                    for (other in fixed - k) {
                        val o = findPreference<androidx.preference.ListPreference>(other)
                        if (o != null && o.value == v.toString()) o.value = (p as androidx.preference.ListPreference).value
                    }
                    true
                }
            }
            // V31: Mistral-Schlüssel eingetragen und noch Google gewählt → Mistral wird Anbieter (Google bleibt Ersatz)
            findPreference<androidx.preference.EditTextPreference>("mistral_key")?.setOnPreferenceChangeListener { _, v ->
                val prov = findPreference<androidx.preference.ListPreference>("translate_provider")
                if (v.toString().isNotBlank() && prov != null && prov.value == "google") prov.value = "mistral"
                true
            }
            findPreference<androidx.preference.EditTextPreference>("mistral_key")?.setOnBindEditTextListener { it.isSingleLine = true }
            // V32: Gliederung – Vorlagen (mitgeliefert + eigene)
            findPreference<Preference>("outline_templates_edit")?.setOnPreferenceClickListener { OutlineTitles.manage(requireActivity()) { refresh() }; true }
            // V38 (Punkt 6): Website-Vorlagen für das Link-Werkzeug
            findPreference<Preference>("link_templates_edit")?.setOnPreferenceClickListener { LinkTemplates.manage(requireActivity()) { refresh() }; true }
            // V39 (Punkt 3): Farben der Text-Links
            findPreference<Preference>("link_colors_edit")?.let { pr ->
                pr.summary = LinkColors.summary(requireContext())
                pr.setOnPreferenceClickListener { LinkColors.edit(requireActivity()) { pr.summary = LinkColors.summary(requireContext()) }; true }
            }
            // V25 (Punkte 1–3): Texte für die GPT-Einträge und Vorlagen
            findPreference<Preference>("gpt_prompt_translate_edit")?.setOnPreferenceClickListener { ShareTexts.edit(requireActivity(), ShareTexts.Target.TRANSLATE) { refresh() }; true }
            findPreference<Preference>("gpt_prompt_plain_edit")?.setOnPreferenceClickListener { ShareTexts.edit(requireActivity(), ShareTexts.Target.PLAIN) { refresh() }; true }
            findPreference<Preference>("gpt_templates_edit")?.setOnPreferenceClickListener { ShareTexts.manage(requireActivity()) { refresh() }; true }
            // V44 (1b)
            findPreference<Preference>("gpt_prompt_copy_edit")?.setOnPreferenceClickListener { ShareTexts.edit(requireActivity(), ShareTexts.Target.COPY) { refresh() }; true }
            findPreference<Preference>("gpt_templates_copy_edit")?.setOnPreferenceClickListener { ShareTexts.manage(requireActivity(), ShareTexts.KEY_TEMPLATES_COPY) { refresh() }; true }
            // V14: deutsche Zusammenfassung statt „Not set“
            for (k in listOf("author", "export_suffix", "measure_scale")) findPreference<androidx.preference.EditTextPreference>(k)?.summaryProvider =
                Preference.SummaryProvider<androidx.preference.EditTextPreference> { p -> p.text?.takeIf { it.isNotBlank() }?.let { if (k == "measure_scale") "1 : $it" else it } ?: tr("Nicht festgelegt") }
            findPreference<androidx.preference.EditTextPreference>("measure_scale")?.setOnBindEditTextListener { it.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
            findPreference<Preference>("all_files")?.setOnPreferenceClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${requireContext().packageName}")))
                } catch (_: Exception) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                true
            }
            findPreference<Preference>("clear_cache")?.setOnPreferenceClickListener {
                val n = open.pdfreader.ultimate.io.ReflowStore(requireContext()).clear()
                Toast.makeText(requireContext(), when (n) { 0 -> tr("Keine Lesemodus-Daten vorhanden"); 1 -> tr("1 Lesemodus-Fassung gelöscht"); else -> tr("{1} Lesemodus-Fassungen gelöscht", n) }, Toast.LENGTH_SHORT).show(); true
            }
            findPreference<Preference>("reflow_folder_pick")?.setOnPreferenceClickListener { pickReflowFolder.launch(null); true }
            findPreference<Preference>("reflow_folder_reset")?.setOnPreferenceClickListener {
                Prefs(requireContext()).reflowFolder = null; refresh()
                Toast.makeText(requireContext(), tr("Lesemodus-Daten werden wieder im App-Speicher abgelegt"), Toast.LENGTH_SHORT).show(); true
            }
            if (!SettingsLook.descriptions(ctx)) findPreference<Preference>("version")?.summary = tr("Version {1} ({2})", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
            else findPreference<Preference>("version")?.summary = tr("Version {1} ({2}) · arbeitet offline (Internet nur für „Übersetzen“, Wiktionary und den KI-Assistenten) · liest PDF und DjVu · Markierungen als PDF-Anmerkungen (Highlight/Underline/StrikeOut) mit Notiz = markierter Text, wie Xodo. Markiermodus Anfasser oder Strich.", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        }

        override fun onResume() {
            super.onResume(); refresh()
            (activity as? SettingsActivity)?.setScreenTitle(preferenceScreen.title)
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            view.setBackgroundColor(Xo.BG)
            // V49 (Punkt 8): kompakter – weniger Leerraum je Zeile
            SettingsLook.compact(listView)
            setDivider(android.graphics.drawable.ColorDrawable(Xo.SEL)); setDividerHeight(Xo.dp(requireContext(), 1f))
            arguments?.getString("scroll")?.let { k -> view.post { scrollToPreference(k) } }
        }

        private fun refresh() {
            val ctx = requireContext()
            findPreference<Preference>("all_files")?.summary = if (!SettingsLook.descriptions(ctx)) (if (DocSource.hasAllFiles()) tr("Erteilt") else tr("Nicht erteilt"))
            else if (DocSource.hasAllFiles())
                tr("Erteilt – „Öffnen mit“ aus „Eigene Dateien“ speichert direkt in die Datei; Export „neben der Original-PDF“ möglich.")
            else tr("Nicht erteilt. Empfohlen, wenn PDFs über „Öffnen mit“ geöffnet werden – sonst muss die Datei ggf. einmal bestätigt werden.")
            val f = Prefs(ctx).exportFolder
            findPreference<Preference>("export_folder_pick")?.summary = f?.let {
                DocumentFile.fromTreeUri(ctx, Uri.parse(it))?.name?.let { n -> tr("Ordner: {1}", n) } ?: it
            } ?: tr("Kein Ordner gewählt")
            val sf = Prefs(ctx).saveFolder
            findPreference<Preference>("save_folder_pick")?.summary = sf?.let {
                DocumentFile.fromTreeUri(ctx, Uri.parse(it))?.name?.let { n -> tr("Ordner: {1}", n) } ?: it
            } ?: tr("Kein Ordner gewählt")
            // V33
            findPreference<Preference>("reflow_folder_pick")?.summary = open.pdfreader.ultimate.io.ReflowStore(ctx).folderLabel()
            findPreference<Preference>("reflow_folder_reset")?.isVisible = Prefs(ctx).reflowFolder != null
            // V25
            findPreference<Preference>("gpt_prompt_translate_edit")?.summary = ShareTexts.summary(ctx, ShareTexts.Target.TRANSLATE)
            findPreference<Preference>("gpt_prompt_plain_edit")?.summary = ShareTexts.summary(ctx, ShareTexts.Target.PLAIN)
            findPreference<Preference>("gpt_templates_edit")?.summary = ShareTexts.countLabel(ctx)
            findPreference<Preference>("gpt_prompt_copy_edit")?.summary = ShareTexts.summary(ctx, ShareTexts.Target.COPY)
            findPreference<Preference>("text_apps_edit")?.summary = TextApps.summary(ctx)
            findPreference<Preference>("gpt_templates_copy_edit")?.summary = ShareTexts.countLabel(ctx, ShareTexts.KEY_TEMPLATES_COPY)
            findPreference<Preference>("debug_log_state")?.summary = DebugLog.stateText(ctx)
            // V32
            findPreference<androidx.preference.ListPreference>(OutlineTitles.KEY)?.let { lp ->
                val all = OutlineTitles.all(ctx)
                lp.entries = all.map { if (it.builtIn) it.label else tr("Eigene: {1}", it.label) }.toTypedArray()
                lp.entryValues = all.map { it.id }.toTypedArray()
                lp.value = OutlineTitles.selected(ctx).id
            }
            // V49
            for (t in StorePlaces.TOOLS) findPreference<androidx.preference.ListPreference>(StorePlaces.key(t))?.let { lp -> lp.value = StorePlaces.value(ctx, t); lp.summary = StorePlaces.summary(ctx, t) }
            findPreference<Preference>("menu_pages_custom")?.summary = MenuCustom.summary(ctx, MenuCustom.PAGES)
            findPreference<Preference>("menu_pages_edit_custom")?.summary = MenuCustom.summary(ctx, MenuCustom.EDIT)
            findPreference<Preference>("outline_templates_edit")?.summary = OutlineTitles.custom(ctx).size.let { n ->
                when (n) { 0 -> tr("Eigene Vorlagen erstellen, ändern oder löschen"); 1 -> tr("1 eigene Vorlage"); else -> tr("{1} eigene Vorlagen", n) } }
        }
    }
}
