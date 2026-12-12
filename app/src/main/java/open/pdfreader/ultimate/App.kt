package open.pdfreader.ultimate

import open.pdfreader.ultimate.i18n.I18n
import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import open.pdfreader.ultimate.io.DebugLog

class App : Application() {
    companion object {
        /** V48: Anwendungskontext für Stellen ohne eigenen Kontext (eigene Voreinstellungen aus den Assets). */
        @Volatile var instance: App? = null; private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        I18n.init(this)
        open.pdfreader.ultimate.io.LangDefaults.apply(this)
        open.pdfreader.ultimate.ui.Modules.init(this)
        open.pdfreader.ultimate.ui.Onboarding.inputDefault(this)
        // V5: feste Farben der Designvorlage (keine Systemfarben aus dem Hintergrundbild)
        DebugLog.start(this)
        DebugLog.installCrashHandler(this)
        PDFBoxResourceLoader.init(this)
    }
}
