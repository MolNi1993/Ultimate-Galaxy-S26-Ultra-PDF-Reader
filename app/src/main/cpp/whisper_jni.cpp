// V49 (Punkt 14): Spracheingabe offline – JNI-Brücke zu whisper.cpp (MIT, https://github.com/ggml-org/whisper.cpp).
// Kotlin-Seite: io/Whisper.kt. Erwartet 16 kHz Mono als Float-Abtastwerte (−1 … 1).
#include <jni.h>
#include <string>
#include <thread>
#include <algorithm>
#include "whisper.h"

namespace {
// Fortschritt / Abbruch: die Kotlin-Seite setzt das Flag über cancel().
volatile bool g_cancel = false;

bool abort_cb(void *) { return g_cancel; }

void quiet_log(enum ggml_log_level, const char *, void *) {}
}

extern "C" {

JNIEXPORT jlong JNICALL Java_open_pdfreader_ultimate_io_Whisper_nInit(JNIEnv *env, jclass, jstring jpath) {
    whisper_log_set(quiet_log, nullptr);
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(path, cp);
    env->ReleaseStringUTFChars(jpath, path);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL Java_open_pdfreader_ultimate_io_Whisper_nFree(JNIEnv *, jclass, jlong h) {
    if (h != 0) whisper_free(reinterpret_cast<whisper_context *>(h));
}

JNIEXPORT void JNICALL Java_open_pdfreader_ultimate_io_Whisper_nCancel(JNIEnv *, jclass) { g_cancel = true; }

// Erkennt [pcm] (16 kHz) in der Sprache [jlang] („de“, „fr“, „en“ oder „auto“); [jprompt] = Anfangstext als Hilfe
// (Rechtschreibung, Satzzeichen). Liefert den Text als UTF-8-Bytes oder null bei Fehler/Abbruch.
JNIEXPORT jbyteArray JNICALL Java_open_pdfreader_ultimate_io_Whisper_nTranscribe(JNIEnv *env, jclass, jlong h, jfloatArray jpcm, jstring jlang,
                                                                           jint threads, jstring jprompt) {
    auto *ctx = reinterpret_cast<whisper_context *>(h);
    if (ctx == nullptr) return nullptr;
    g_cancel = false;
    const jsize n = env->GetArrayLength(jpcm);
    jfloat *pcm = env->GetFloatArrayElements(jpcm, nullptr);
    const char *lang = env->GetStringUTFChars(jlang, nullptr);
    const char *prompt = jprompt != nullptr ? env->GetStringUTFChars(jprompt, nullptr) : nullptr;

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
    p.beam_search.beam_size = 5;
    p.greedy.best_of = 5;
    p.n_threads = std::max(1, (int) threads);
    p.translate = false;
    p.no_context = true;
    p.single_segment = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.language = lang;
    p.detect_language = false;
    p.initial_prompt = (prompt != nullptr && prompt[0] != 0) ? prompt : nullptr;
    p.abort_callback = abort_cb;
    p.abort_callback_user_data = nullptr;

    const int rc = whisper_full(ctx, p, pcm, n);
    std::string out;
    if (rc == 0 && !g_cancel) {
        const int segs = whisper_full_n_segments(ctx);
        for (int i = 0; i < segs; ++i) out += whisper_full_get_segment_text(ctx, i);
    }
    env->ReleaseFloatArrayElements(jpcm, pcm, JNI_ABORT);
    env->ReleaseStringUTFChars(jlang, lang);
    if (prompt != nullptr) env->ReleaseStringUTFChars(jprompt, prompt);
    if (rc != 0 || g_cancel) return nullptr;
    jbyteArray res = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(res, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return res;
}

JNIEXPORT jstring JNICALL Java_open_pdfreader_ultimate_io_Whisper_nInfo(JNIEnv *env, jclass) {
    return env->NewStringUTF(whisper_print_system_info());
}

}
