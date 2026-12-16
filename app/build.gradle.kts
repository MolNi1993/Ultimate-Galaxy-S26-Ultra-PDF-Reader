import java.util.Properties
import java.security.MessageDigest
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// V48: Ausführung der App (Name, Paket, Startsprache …) – siehe edition.properties.
val edition = Properties().apply {
    rootProject.file("edition.properties").inputStream().use { load(it.reader(Charsets.UTF_8)) }
}
fun ed(key: String): String = edition.getProperty(key) ?: error("edition.properties: $key fehlt")
// Dokumentscanner der Google Play-Dienste (proprietär) nur auf Wunsch mitbauen
val playScanner = ed("playServicesScanner").toBoolean()

// Signaturschlüssel liegen außerhalb des Quellcodes im Ordner signing/ (nicht Teil des Quellcode-Zips).
val ksProps = Properties().apply {
    val f = rootProject.file("signing/signing.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "open.pdfreader.ultimate"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    // V32: DjVuLibre (C++) für das Lesen von DjVu-Dateien
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = ed("applicationId")
        minSdk = 29
        targetSdk = 35
        versionCode = 49
        versionName = "49.0.0"
        resValue("string", "app_name", ed("appName"))
        resValue("string", "open_label", ed("openLabel"))
        resValue("string", "open_label_djvu", ed("openLabelDjvu"))
        buildConfigField("String", "APP_NAME", "\"${ed("appName")}\"")
        buildConfigField("String", "FOLDER_NAME", "\"${ed("folderName")}\"")
        buildConfigField("boolean", "PUBLIC_EDITION", ed("publicEdition"))
        buildConfigField("String", "DEFAULT_LANGUAGE", "\"${ed("defaultLanguage")}\"")
        buildConfigField("boolean", "ASK_LANGUAGE_ON_FIRST_START", ed("askLanguageOnFirstStart"))
        buildConfigField("boolean", "MODULES_DEFAULT_ON", ed("modulesDefaultOn"))
        buildConfigField("boolean", "PLAY_SCANNER", playScanner.toString())
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static") } }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // V48: eigene Voreinstellungen (Standardtexte), eigene Prüf-PDFs und die Tests dazu liegen außerhalb des Quellcodes in private/
    rootProject.file("private/assets").takeIf { it.isDirectory }?.let { sourceSets.getByName("main").assets.srcDir(it) }
    rootProject.file("private/test-resources").takeIf { it.isDirectory }?.let { sourceSets.getByName("test").resources.srcDir(it) }
    rootProject.file("private/test-java").takeIf { it.isDirectory }?.let { sourceSets.getByName("test").java.srcDir(it) }
    sourceSets.getByName("main").java.srcDir(if (playScanner) "src/playScanner/java" else "src/noPlayScanner/java")

    signingConfigs {
        create("release") {
            if (ksProps.isNotEmpty()) {
                storeFile = rootProject.file("signing/" + ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // V48: keine Angaben zur Versionsverwaltung des Baurechners in der APK
            vcsInfo.include = false
            if (ksProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            if (ksProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = System.getenv("TEST_HEAP") ?: "3g"
            System.getenv("TEST_JVM_ARGS")?.let { a -> it.jvmArgs(a.split(" ")) }
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            System.getenv("TEST_OUT_DIR")?.let { d -> it.systemProperty("test.out", d) }
            // V32: Linux-Fassung von libdjvureader für die DjVu-Tests (Aufgabe hostDjvu)
            it.systemProperty("djvureader.lib", layout.buildDirectory.file("host-djvu/libdjvureader.so").get().asFile.path)
            it.dependsOn("hostDjvu")
        }
    }
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
    // V49 (Punkt 14): Sprachmodell unkomprimiert (wird beim ersten Gebrauch in den App-Speicher kopiert)
    androidResources { noCompress += "bin" }
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/whisperAssets"))
}

// V49 (Punkt 14): Sprachmodell der Spracheingabe (Whisper „base“, mehrsprachig, ggml q5_1, MIT-Lizenz). Es liegt nicht im
// Quellcode: beim Bauen wird es einmal heruntergeladen (oder aus dem Ordner whisper-model/ neben „app“ übernommen) und
// über die Prüfsumme kontrolliert.
val whisperModelName = "ggml-base-q5_1.bin"
val whisperModelSha = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
fun sha256Of(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
    f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
    md.digest().joinToString("") { "%02x".format(it) }
}
val whisperModel = tasks.register("whisperModel") {
    val out = layout.buildDirectory.file("generated/whisperAssets/whisper/$whisperModelName").get().asFile
    outputs.file(out)
    doLast {
        if (out.exists() && sha256Of(out) == whisperModelSha) return@doLast
        out.parentFile.mkdirs()
        val local = rootProject.file("whisper-model/$whisperModelName")
        if (local.exists()) local.copyTo(out, overwrite = true)
        else URI("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$whisperModelName").toURL().openStream().use { i -> out.outputStream().use { i.copyTo(it) } }
        check(sha256Of(out) == whisperModelSha) { "Sprachmodell $whisperModelName: Prüfsumme stimmt nicht" }
    }
}
tasks.named("preBuild") { dependsOn(whisperModel) }

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // V39 (Punkt 5): Dokumentscanner der Google Play-Dienste – Kamera, Zuschneiden, Filter (V48: nur auf Wunsch)
    if (playScanner) implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
}

// V32: dieselbe DjVu-Bibliothek für Linux/macOS bauen, damit Robolectric-Tests die Umwandlung prüfen können.
// Fehlt cmake oder ein C++-Compiler (z. B. unter Windows), werden die DjVu-Tests übersprungen.
tasks.register<Exec>("hostDjvu") {
    val src = file("src/main/cpp")
    val out = layout.buildDirectory.dir("host-djvu").get().asFile
    inputs.dir(src)
    outputs.dir(out)
    onlyIf { !System.getProperty("os.name").lowercase().contains("windows") }
    isIgnoreExitValue = true
    commandLine("sh", "-c", "(cmake -S '${src.path}' -B '${out.path}' -DCMAKE_BUILD_TYPE=Release -DCMAKE_LIBRARY_OUTPUT_DIRECTORY='${out.path}' " +
        "&& cmake --build '${out.path}' -j 2) > '${out.path}.log' 2>&1 || echo 'hostDjvu: Bau fehlgeschlagen, siehe ${out.path}.log'")
}
