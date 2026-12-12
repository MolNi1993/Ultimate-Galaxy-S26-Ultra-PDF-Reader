package open.pdfreader.ultimate.core

import open.pdfreader.ultimate.i18n.tr
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDPushButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField

enum class FieldKind { TEXT, CHECK, RADIO, COMBO, LIST, SIGNATURE, BUTTON }

/** Ein Widget (Darstellung eines Feldes auf einer Seite); onValue = Export-Zustand bei Kontrollkästchen/Optionsfeldern. */
data class FieldWidget(val page: Int, val rect: FloatArray, val onValue: String?)

/** Formularfeld, wie es die App anzeigt und bearbeitet. Werte: Text, Exportwert oder „Off“. */
data class FormField(
    val name: String,
    val kind: FieldKind,
    val widgets: List<FieldWidget>,
    val value: String,
    /** Auswahlfelder: (Export, Anzeige). */
    val options: List<Pair<String, String>> = emptyList(),
    val multiline: Boolean = false,
    val readOnly: Boolean = false,
    val maxLen: Int = -1,
    val fontSize: Float = 0f,
    val editable: Boolean = false,
    val label: String = "",
    /** V38: Vorgabe-Darstellung (/DA) – Schrift, Größe, Farbe des Textes. */
    val da: String = "",
) {
    val fillable get() = !readOnly && kind != FieldKind.BUTTON
    fun display(v: String = value): String = when (kind) {
        FieldKind.COMBO, FieldKind.LIST -> options.firstOrNull { it.first == v }?.second ?: v
        else -> v
    }
}

/** Interaktive PDF-Formulare (AcroForm) lesen, ausfüllen, Unterschriftsfelder anlegen und fixieren. */
object Forms {

    fun read(doc: PDDocument, log: (String) -> Unit = {}): List<FormField> {
        val form = try { doc.documentCatalog.acroForm } catch (_: Exception) { null } ?: return emptyList()
        val pageIndex = HashMap<COSDictionary, Int>()
        for ((i, p) in doc.pages.withIndex()) pageIndex[p.cosObject] = i
        // Widgets ohne /P: über die Seiten-Anmerkungen zuordnen
        val widgetPage = HashMap<COSDictionary, Int>()
        for ((i, p) in doc.pages.withIndex()) try { for (a in p.annotations) if (a is PDAnnotationWidget) widgetPage[a.cosObject] = i } catch (_: Exception) {}
        val out = ArrayList<FormField>()
        try {
            for (f in form.fieldTree) {
                if (f.widgets.isEmpty() && f !is PDSignatureField) continue
                if (f is com.tom_roush.pdfbox.pdmodel.interactive.form.PDNonTerminalField) continue
                val kind = when (f) {
                    is PDTextField -> FieldKind.TEXT
                    is PDCheckBox -> FieldKind.CHECK
                    is PDRadioButton -> FieldKind.RADIO
                    is PDComboBox -> FieldKind.COMBO
                    is PDListBox -> FieldKind.LIST
                    is PDSignatureField -> FieldKind.SIGNATURE
                    is PDPushButton -> FieldKind.BUTTON
                    else -> continue
                }
                val widgets = f.widgets.mapNotNull { w ->
                    val pi = widgetPage[w.cosObject] ?: w.page?.let { pageIndex[it.cosObject] } ?: return@mapNotNull null
                    val r = w.rectangle ?: return@mapNotNull null
                    val on = if (f is PDButton) onStateOf(w) else null
                    FieldWidget(pi, floatArrayOf(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY), on)
                }
                if (widgets.isEmpty()) continue
                val value = try {
                    when (f) {
                        is PDCheckBox -> if (f.isChecked) (f.onValue ?: "Yes") else "Off"
                        is PDRadioButton -> f.value ?: "Off"
                        is PDChoice -> f.value.firstOrNull() ?: ""
                        is PDSignatureField -> if (f.signature != null) "signiert" else ""
                        else -> f.valueAsString ?: ""
                    }
                } catch (_: Exception) { "" }
                val opts = if (f is PDChoice) try {
                    val ex = f.optionsExportValues; val disp = f.optionsDisplayValues
                    ex.indices.map { ex[it] to (disp.getOrNull(it) ?: ex[it]) }
                } catch (_: Exception) { emptyList() } else emptyList()
                val da = (f as? PDTextField)?.defaultAppearance ?: ""
                val fs = Regex("""([\d.]+)\s+Tf""").find(da)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
                out.add(FormField(
                    f.fullyQualifiedName ?: tr("Feld{1}", out.size + 1), kind, widgets, value, opts,
                    multiline = (f as? PDTextField)?.isMultiline == true,
                    readOnly = f.isReadOnly,
                    maxLen = (f as? PDTextField)?.maxLen ?: -1,
                    fontSize = fs,
                    editable = (f as? PDComboBox)?.isEdit == true,
                    label = f.alternateFieldName ?: f.partialName ?: "",
                    da = da,
                ))
            }
        } catch (e: Exception) { log("Formular nicht vollständig lesbar: $e") }
        log("Formularfelder: ${out.size}")
        return out
    }

    private fun onStateOf(w: PDAnnotationWidget): String? = try {
        val n = w.appearance?.normalAppearance
        if (n != null && n.isSubDictionary) n.subDictionary.keys.map { it.name }.firstOrNull { it != "Off" } else null
    } catch (_: Exception) { null }

    /** Werte schreiben; Darstellung neu erzeugen. Rückgabe: Anzahl geänderter Felder. */
    fun apply(doc: PDDocument, values: Map<String, String>, log: (String) -> Unit = {}): Int {
        val form = doc.documentCatalog.acroForm ?: return 0
        ensureDefaults(form)
        var n = 0
        for ((name, v) in values) {
            val f = form.getField(name) ?: continue
            try {
                when (f) {
                    is PDCheckBox -> if (v == "Off" || v.isEmpty()) f.unCheck() else f.check()
                    is PDRadioButton -> if (v == "Off" || v.isEmpty()) {
                        f.cosObject.setItem(COSName.V, COSName.Off)
                        for (w in f.widgets) w.cosObject.setItem(COSName.AS, COSName.Off)
                    } else f.setValue(v)
                    is PDComboBox -> f.setValue(v)
                    is PDListBox -> f.setValue(v)
                    is PDTextField -> setText(form, f, v, log)
                    else -> continue
                }
                n++
            } catch (e: Exception) {
                log("Feld „$name“: $e")
                // Notlösung: Wert setzen, Anzeige durch den Betrachter erzeugen lassen
                try { f.cosObject.setString(COSName.V, v); form.cosObject.setBoolean(COSName.getPDFName("NeedAppearances"), true); n++ } catch (_: Exception) {}
            }
        }
        return n
    }

    private fun setText(form: PDAcroForm, f: PDTextField, v: String, log: (String) -> Unit) {
        try { f.value = v } catch (e: Exception) {
            // Schrift ohne passende Zeichen o. Ä. → Helvetica als Ersatz
            log("Textfeld „${f.fullyQualifiedName}“ mit Ersatzschrift: ${e.message}")
            f.defaultAppearance = "/Helv 0 Tf 0 g"
            f.value = v.map { ch -> if (ch.code < 256) ch else '?' }.joinToString("")
        }
    }

    // ------------------------------------------------------------------ V38: Textfeld wie Xodo (Stil, Eigenschaften, Löschen)

    private val FONT_RES = mapOf("Sans" to "Helv", "Serif" to "TiRo", "Mono" to "Cour")

    /** /DA aus Schriftart (Sans/Serif/Mono), Größe (pt, 0 = automatisch) und Textfarbe. */
    fun appearanceString(font: String, size: Float, color: Int): String {
        val r = android.graphics.Color.red(color) / 255f; val g = android.graphics.Color.green(color) / 255f; val b = android.graphics.Color.blue(color) / 255f
        fun f(v: Float) = PdfShapes.fmt(v)
        return "/${FONT_RES[font] ?: "Helv"} ${f(size)} Tf ${f(r)} ${f(g)} ${f(b)} rg"
    }

    /** (Schriftart, Größe, Farbe) aus der /DA eines Feldes. */
    fun styleOf(f: FormField): Triple<String, Float, Int> = styleOfDa(f.da)

    fun styleOfDa(da: String): Triple<String, Float, Int> {
        val res = Regex("""/(\S+)\s+[\d.]+\s+Tf""").find(da)?.groupValues?.get(1)
        val font = FONT_RES.entries.firstOrNull { it.value == res }?.key ?: when {
            res?.contains("Times", true) == true || res?.startsWith("TiRo") == true -> "Serif"
            res?.contains("Cour", true) == true -> "Mono"
            else -> "Sans"
        }
        val size = Regex("""([\d.]+)\s+Tf""").find(da)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        val n = Regex("""([\d.]+)\s+([\d.]+)\s+([\d.]+)\s+rg""").find(da)?.groupValues
        val g = Regex("""([\d.]+)\s+g(\s|$)""").find(da)?.groupValues?.get(1)?.toFloatOrNull()
        val color = when {
            n != null -> android.graphics.Color.rgb((n[1].toFloat() * 255).toInt(), (n[2].toFloat() * 255).toInt(), (n[3].toFloat() * 255).toInt())
            g != null -> (g * 255).toInt().let { android.graphics.Color.rgb(it, it, it) }
            else -> android.graphics.Color.BLACK
        }
        return Triple(font, size, color)
    }

    private fun field(doc: PDDocument, name: String): PDField? = doc.documentCatalog.acroForm?.getField(name)

    /** Neue /DA eines Textfelds; Darstellung neu erzeugen. */
    fun setAppearance(doc: PDDocument, name: String, da: String) {
        val form = doc.documentCatalog.acroForm ?: return
        ensureDefaults(form)
        val f = field(doc, name) as? PDTextField ?: return
        // eigene /DA der Widgets entfernen – außer Feld und Widget sind dasselbe Objekt (ein Widget, kein /Kids)
        for (w in f.widgets) if (w.cosObject !== f.cosObject) w.cosObject.removeItem(COSName.DA)
        f.defaultAppearance = da
        try { f.value = f.value ?: "" } catch (_: Exception) { form.cosObject.setBoolean(COSName.getPDFName("NeedAppearances"), true) }
    }

    /**
     * V39 (Video 2): Widget eines Felds verschieben bzw. Größe ändern. Das Widget wird über Seite und bisheriges
     * Rechteck gefunden; Textfelder und Auswahllisten bekommen eine neue Darstellung in der neuen Größe.
     */
    fun setWidgetRect(doc: PDDocument, name: String, page: Int, old: FloatArray, nr: FloatArray): Boolean {
        val f = field(doc, name) ?: return false
        val pg = doc.getPage(page)
        fun norm(r: PDRectangle) = floatArrayOf(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)
        val w = f.widgets.firstOrNull { w ->
            val r = w.rectangle ?: return@firstOrNull false
            val onPage = w.page?.cosObject === pg.cosObject || (w.page == null && pg.annotations.any { it.cosObject === w.cosObject })
            onPage && norm(r).zip(old.toList()).all { (x, y) -> kotlin.math.abs(x - y) < 0.6f }
        } ?: f.widgets.firstOrNull { it.page?.cosObject === pg.cosObject } ?: return false
        w.rectangle = PDRectangle(minOf(nr[0], nr[2]), minOf(nr[1], nr[3]), kotlin.math.abs(nr[2] - nr[0]), kotlin.math.abs(nr[3] - nr[1]))
        try {
            when (f) {
                is PDTextField -> f.value = f.value ?: ""
                is PDChoice -> if (f.value.isNotEmpty()) f.setValue(f.value.toList())
                else -> {}
            }
        } catch (_: Exception) { doc.documentCatalog.acroForm?.cosObject?.setBoolean(COSName.getPDFName("NeedAppearances"), true) }
        return true
    }

    /**
     * V40 (PDF 11): Optionen einer Auswahl und Darstellung „Liste“ (alle Optionen untereinander sichtbar, PDF-Listenfeld)
     * bzw. „Dropdown“ (eine Zeile mit Pfeil, Kombinationsfeld; Flag „Combo“, Bit 18 von /Ff). Ein Wert, der keine
     * Option mehr ist, wird gelöscht.
     */
    fun setChoice(doc: PDDocument, name: String, options: List<String>, list: Boolean): Boolean {
        val form = doc.documentCatalog.acroForm ?: return false
        val f = field(doc, name) as? PDChoice ?: return false
        val d = f.cosObject
        val opts = COSArray().apply { options.forEach { add(com.tom_roush.pdfbox.cos.COSString(it)) } }
        d.setItem(COSName.OPT, opts)
        val ff = d.getInt(COSName.FF, 0)
        d.setInt(COSName.FF, if (list) ff and COMBO_FLAG.inv() else ff or COMBO_FLAG)
        val cur = (d.getDictionaryObject(COSName.V) as? com.tom_roush.pdfbox.cos.COSString)?.string
        if (cur != null && cur !in options) d.removeItem(COSName.V)
        d.removeItem(COSName.getPDFName("I"))
        // Darstellung neu erzeugen: Feld mit dem neuen Typ neu lesen
        try {
            val nf = form.getField(name) as? PDChoice
            val v = (d.getDictionaryObject(COSName.V) as? com.tom_roush.pdfbox.cos.COSString)?.string
            if (nf != null && v != null) nf.setValue(v) else form.cosObject.setBoolean(COSName.getPDFName("NeedAppearances"), true)
        } catch (_: Exception) { form.cosObject.setBoolean(COSName.getPDFName("NeedAppearances"), true) }
        return true
    }
    private const val COMBO_FLAG = 1 shl 17

    /** Name und „mehrzeilig“ ändern (null = unverändert). */
    fun setProperties(doc: PDDocument, name: String, newName: String?, multiline: Boolean?) {
        val form = doc.documentCatalog.acroForm ?: return
        val f = field(doc, name) ?: return
        if (newName != null && form.getField(newName) == null) f.partialName = newName
        if (multiline != null && f is PDTextField) { f.isMultiline = multiline; try { f.value = f.value ?: "" } catch (_: Exception) {} }
    }

    /** Feld samt Widgets entfernen. */
    fun removeField(doc: PDDocument, name: String) {
        val form = doc.documentCatalog.acroForm ?: return
        val f = field(doc, name) ?: return
        val widgets = f.widgets.map { it.cosObject }.toSet()
        for (p in doc.pages) {
            val annots = try { p.annotations } catch (_: Exception) { continue }
            val keep = annots.filter { it.cosObject !in widgets }
            if (keep.size != annots.size) p.annotations = keep
        }
        val parent = f.parent
        if (parent == null) form.fields = form.fields.filter { it.fullyQualifiedName != f.fullyQualifiedName }
        else {
            val kids = parent.cosObject.getDictionaryObject(COSName.KIDS) as? COSArray
            kids?.let { k -> (0 until k.size()).reversed().forEach { i -> if ((k.getObject(i) as? COSDictionary) === f.cosObject) k.remove(i) } }
        }
    }

    /** /DR mit Helvetica und /DA sicherstellen (manche Formulare haben keine Vorgaben). */
    private fun ensureDefaults(form: PDAcroForm) {
        var dr = form.defaultResources
        if (dr == null) { dr = PDResources(); form.defaultResources = dr }
        if (dr.getFont(COSName.getPDFName("Helv")) == null) dr.put(COSName.getPDFName("Helv"), PDType1Font.HELVETICA)
        if (dr.getFont(COSName.getPDFName("ZaDb")) == null) dr.put(COSName.getPDFName("ZaDb"), PDType1Font.ZAPF_DINGBATS)
        // V38: Times und Courier für Textfelder mit Schriftart Serif bzw. Mono
        if (dr.getFont(COSName.getPDFName("TiRo")) == null) dr.put(COSName.getPDFName("TiRo"), PDType1Font.TIMES_ROMAN)
        if (dr.getFont(COSName.getPDFName("Cour")) == null) dr.put(COSName.getPDFName("Cour"), PDType1Font.COURIER)
        if (form.defaultAppearance.isNullOrBlank()) form.defaultAppearance = "/Helv 0 Tf 0 g"
    }

    /** Neues (leeres) Unterschriftsfeld. Rückgabe: Feldname. */
    fun addSignatureField(doc: PDDocument, page: Int, rect: FloatArray, name: String? = null): String {
        val cat = doc.documentCatalog
        val form = cat.acroForm ?: PDAcroForm(doc).also { cat.acroForm = it }
        ensureDefaults(form)
        val existing = form.fieldTree.mapNotNull { it.fullyQualifiedName }.toSet()
        var nm = name ?: tr("Unterschrift")
        var k = 1
        while (nm in existing) nm = "${name ?: tr("Unterschrift")}_${++k}"
        val field = PDSignatureField(form)
        field.partialName = nm
        val w = field.widgets.first()
        val p = doc.getPage(page)
        w.rectangle = PDRectangle(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1])
        w.page = p
        w.isPrinted = true
        w.cosObject.setItem(COSName.getPDFName("MK"), COSDictionary().apply { setItem(COSName.getPDFName("BC"), COSArray().apply { add(com.tom_roush.pdfbox.cos.COSFloat(0.2f)); add(com.tom_roush.pdfbox.cos.COSFloat(0.4f)); add(com.tom_roush.pdfbox.cos.COSFloat(0.8f)) }) })
        val annots = p.annotations; annots.add(w); p.annotations = annots
        form.fields = form.fields + field
        form.cosObject.setInt(COSName.getPDFName("SigFlags"), form.cosObject.getInt(COSName.getPDFName("SigFlags"), 0) or 1)
        return nm
    }

    /**
     * V14 („Formular vorbereiten“ wie Xodo): neues Formularfeld anlegen.
     * kind: TEXT, CHECK, RADIO (gleicher Gruppenname → weitere Option derselben Gruppe), COMBO, LIST.
     * Rückgabe: Feldname.
     */
    fun addField(doc: PDDocument, page: Int, rect: FloatArray, kind: FieldKind, name: String, options: List<String> = emptyList(), multiline: Boolean = false, da: String? = null): String {
        val cat = doc.documentCatalog
        val form = cat.acroForm ?: PDAcroForm(doc).also { cat.acroForm = it }
        ensureDefaults(form)
        val p = doc.getPage(page)
        val base = name.trim().ifEmpty { when (kind) { FieldKind.CHECK -> tr("Kontrollkästchen"); FieldKind.RADIO -> tr("Optionsfeld"); FieldKind.COMBO, FieldKind.LIST -> tr("Auswahl"); else -> tr("Textfeld") } }
        val r = PDRectangle(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1])
        // Optionsfeld zu bestehender Gruppe hinzufügen
        if (kind == FieldKind.RADIO) {
            val grp = form.getField(base) as? PDRadioButton
            if (grp != null) {
                val w = PDAnnotationWidget()
                val export = "Option${grp.widgets.size + 1}"
                setupWidget(doc, w, r, p, true, export)
                // Feld ohne /Kids (Feld und Widget in einem) → neue Gruppe anlegen
                val kids = grp.cosObject.getDictionaryObject(COSName.KIDS) as? COSArray
                    ?: return addField(doc, page, rect, kind, "${base}_2", options, multiline)
                w.cosObject.setItem(COSName.PARENT, grp.cosObject)
                kids.add(w.cosObject)
                val annots = p.annotations; annots.add(w); p.annotations = annots
                return grp.fullyQualifiedName ?: base
            }
        }
        val existing = form.fieldTree.mapNotNull { it.fullyQualifiedName }.toSet()
        var nm = base; var k = 1
        while (nm in existing) nm = "${base}_${++k}"
        val field: PDField = when (kind) {
            FieldKind.CHECK -> PDCheckBox(form)
            FieldKind.RADIO -> PDRadioButton(form)
            // V40 (PDF 11): ohne vorgegebene Optionen – leer, bis sie über „Eigenschaften“ eingetragen werden
            FieldKind.COMBO -> PDComboBox(form).apply { if (options.isNotEmpty()) setOptions(options) else cosObject.setItem(COSName.OPT, COSArray()) }
            FieldKind.LIST -> PDListBox(form).apply { if (options.isNotEmpty()) setOptions(options) else cosObject.setItem(COSName.OPT, COSArray()) }
            else -> PDTextField(form).apply { isMultiline = multiline; defaultAppearance = da ?: "/Helv 0 Tf 0 g" }
        }
        field.partialName = nm
        val w: PDAnnotationWidget
        if (kind == FieldKind.RADIO) {
            // Gruppe mit Kind-Widget, damit spätere Optionen dazukommen können
            w = PDAnnotationWidget()
            w.cosObject.setItem(COSName.PARENT, field.cosObject)
            field.cosObject.setItem(COSName.KIDS, COSArray().apply { add(w.cosObject) })
            field.cosObject.setItem(COSName.V, COSName.Off)
            setupWidget(doc, w, r, p, true, "Option1")
        } else {
            w = field.widgets.first()
            setupWidget(doc, w, r, p, kind == FieldKind.CHECK, if (kind == FieldKind.CHECK) "Yes" else null)
            if (kind == FieldKind.CHECK) field.cosObject.setItem(COSName.V, COSName.Off)
        }
        val annots = p.annotations; annots.add(w); p.annotations = annots
        form.fields = form.fields + field
        try {
            if (kind == FieldKind.TEXT) (field as PDTextField).value = ""
            if (kind == FieldKind.COMBO) (field as PDComboBox).let { c -> c.optionsDisplayValues.firstOrNull()?.let { c.setValue(it) } ?: run { c.cosObject.removeItem(COSName.V); form.cosObject.setBoolean(COSName.getPDFName("NeedAppearances"), true) } }
            if (kind == FieldKind.LIST) (field as PDListBox).setValue(emptyList<String>())
        } catch (_: Exception) { form.cosObject.setBoolean(COSName.getPDFName("NeedAppearances"), true) }
        return nm
    }

    private fun setupWidget(doc: PDDocument, w: PDAnnotationWidget, r: PDRectangle, p: com.tom_roush.pdfbox.pdmodel.PDPage, button: Boolean, onState: String?) {
        w.rectangle = r
        w.page = p
        w.isPrinted = true
        val radio = onState?.startsWith("Option") == true
        w.cosObject.setItem(COSName.getPDFName("MK"), COSDictionary().apply {
            setItem(COSName.getPDFName("BC"), COSArray().apply { add(com.tom_roush.pdfbox.cos.COSFloat(0.2f)); add(com.tom_roush.pdfbox.cos.COSFloat(0.4f)); add(com.tom_roush.pdfbox.cos.COSFloat(0.8f)) })
            setItem(COSName.getPDFName("BG"), COSArray().apply { add(com.tom_roush.pdfbox.cos.COSFloat(1f)); add(com.tom_roush.pdfbox.cos.COSFloat(1f)); add(com.tom_roush.pdfbox.cos.COSFloat(1f)) })
            // Symbol für Betrachter, die die Darstellung selbst erzeugen (ZapfDingbats: 4 = Haken, l = Punkt)
            if (button && onState != null) setString(COSName.getPDFName("CA"), if (radio) "l" else "4")
        })
        if (button && onState != null) w.cosObject.setString(COSName.DA, "/ZaDb 0 Tf 0 g")
        if (!button || onState == null) return
        val ap = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary()
        val n = COSDictionary()
        n.setItem(COSName.getPDFName(onState), buttonStream(doc, r.width, r.height, radio, true).cosObject)
        n.setItem(COSName.Off, buttonStream(doc, r.width, r.height, radio, false).cosObject)
        ap.cosObject.setItem(COSName.N, n)
        w.appearance = ap
        w.cosObject.setItem(COSName.AS, COSName.Off)
    }

    /** Darstellung für Kontrollkästchen/Optionsfeld ohne Schriftabhängigkeit (Pfade). */
    private fun buttonStream(doc: PDDocument, wd: Float, ht: Float, radio: Boolean, on: Boolean): com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream {
        val st = com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream(doc)
        st.bBox = PDRectangle(wd, ht)
        st.resources = PDResources()
        com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, st).use { cs ->
            val s = minOf(wd, ht)
            val cx = wd / 2f; val cy = ht / 2f
            fun circle(rr: Float) {
                val k = 0.5523f * rr
                cs.moveTo(cx + rr, cy)
                cs.curveTo(cx + rr, cy + k, cx + k, cy + rr, cx, cy + rr)
                cs.curveTo(cx - k, cy + rr, cx - rr, cy + k, cx - rr, cy)
                cs.curveTo(cx - rr, cy - k, cx - k, cy - rr, cx, cy - rr)
                cs.curveTo(cx + k, cy - rr, cx + rr, cy - k, cx + rr, cy)
                cs.closePath()
            }
            cs.setLineWidth(1f)
            cs.setStrokingColor(0.2f, 0.4f, 0.8f)
            cs.setNonStrokingColor(1f, 1f, 1f)
            if (radio) { circle(s / 2f - 0.75f); cs.fillAndStroke() } else { cs.addRect(0.5f, 0.5f, wd - 1f, ht - 1f); cs.fillAndStroke() }
            if (on) {
                cs.setNonStrokingColor(0f, 0f, 0f); cs.setStrokingColor(0f, 0f, 0f)
                if (radio) { circle(s * 0.22f); cs.fill() }
                else {
                    cs.setLineWidth(maxOf(1.2f, s * 0.12f))
                    cs.moveTo(cx - s * 0.30f, cy + s * 0.02f); cs.lineTo(cx - s * 0.08f, cy - s * 0.24f); cs.lineTo(cx + s * 0.32f, cy + s * 0.28f)
                    cs.stroke()
                }
            }
        }
        return st
    }

    /** Alle Formularfelder fest in die Seiten einbetten (danach nicht mehr ausfüllbar). */
    fun flatten(doc: PDDocument, log: (String) -> Unit = {}): Int {
        val form = doc.documentCatalog.acroForm ?: return 0
        val n = form.fieldTree.count()
        try {
            ensureDefaults(form)
            form.refreshAppearances()
            form.flatten()
            check(form.fieldTree.none() && doc.pages.none { page -> page.annotations.any { it is PDAnnotationWidget } }) {
                tr("Formularfelder sind nach dem Fixieren noch vorhanden.")
            }
        } catch (e: Exception) {
            log("Formularfelder konnten nicht vollständig fixiert werden: $e")
            throw e
        }
        return n
    }

    /** Feldtyp aus /FT (geerbt) eines Widgets für die Darstellungskopie. */
    fun widgetType(w: COSDictionary): String? {
        var d: COSDictionary? = w
        var guard = 0
        while (d != null && guard++ < 20) {
            d.getCOSName(COSName.FT)?.let { ft ->
                if (ft.name == "Btn") {
                    val ff = inheritedFlags(w)
                    return if (ff and (1 shl 16) != 0) "Push" else "Btn"
                }
                return ft.name
            }
            d = d.getDictionaryObject(COSName.PARENT) as? COSDictionary
        }
        return null
    }

    private fun inheritedFlags(w: COSDictionary): Int {
        var d: COSDictionary? = w
        var guard = 0
        while (d != null && guard++ < 20) {
            if (d.containsKey(COSName.FF)) return d.getInt(COSName.FF)
            d = d.getDictionaryObject(COSName.PARENT) as? COSDictionary
        }
        return 0
    }
}
