// V32: JNI-Brücke zu DjVuLibre (ddjvuapi) für das Lesen von DjVu-Dateien.
// Liefert Seitenmaße, gerenderte Seiten (1 Bit, Graustufen oder RGB), die Textebene und das Inhaltsverzeichnis.
// Die Umwandlung in eine PDF übernimmt Kotlin (io/DjVu.kt).

#include <jni.h>
#include <string>
#include <vector>
#include <cstring>
#include <cstdlib>
#include "ddjvuapi.h"
#include "miniexp.h"

namespace {

struct Doc {
    ddjvu_context_t *ctx = nullptr;
    ddjvu_document_t *doc = nullptr;
    std::string error;
};

std::string g_error;

void handle(Doc *d, bool wait) {
    if (wait) ddjvu_message_wait(d->ctx);
    const ddjvu_message_t *m;
    while ((m = ddjvu_message_peek(d->ctx))) {
        if (m->m_any.tag == DDJVU_ERROR && m->m_error.message) d->error = m->m_error.message;
        ddjvu_message_pop(d->ctx);
    }
}

jbyteArray bytes(JNIEnv *env, const std::string &s) {
    jbyteArray a = env->NewByteArray((jsize) s.size());
    if (a && !s.empty()) env->SetByteArrayRegion(a, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return a;
}

std::string clean(const char *s) {
    std::string out;
    for (const char *p = s; *p; ++p) {
        char c = *p;
        if (c == '\n' || c == '\r' || c == '\t') c = ' ';
        out += c;
    }
    return out;
}

// Textzonen: "W x0 y0 x1 y1 text" je Wort (Koordinaten in Seitenpixeln, Ursprung unten links),
// "L" am Zeilenende, "P" am Absatzende.
void walkText(miniexp_t z, std::string &out) {
    if (!miniexp_consp(z)) return;
    miniexp_t type = miniexp_car(z);
    const char *name = miniexp_symbolp(type) ? miniexp_to_name(type) : "";
    int c[4];
    miniexp_t r = miniexp_cdr(z);
    for (int i = 0; i < 4; i++) {
        if (!miniexp_consp(r) || !miniexp_numberp(miniexp_car(r))) return;
        c[i] = miniexp_to_int(miniexp_car(r));
        r = miniexp_cdr(r);
    }
    for (; miniexp_consp(r); r = miniexp_cdr(r)) {
        miniexp_t ch = miniexp_car(r);
        if (miniexp_stringp(ch)) {
            std::string t = clean(miniexp_to_str(ch));
            if (t.find_first_not_of(' ') == std::string::npos) continue;
            out += "W " + std::to_string(c[0]) + " " + std::to_string(c[1]) + " " + std::to_string(c[2]) + " " +
                   std::to_string(c[3]) + " " + t + "\n";
        } else if (miniexp_consp(ch)) {
            walkText(ch, out);
        }
    }
    if (!strcmp(name, "line")) out += "L\n";
    else if (!strcmp(name, "para") || !strcmp(name, "region") || !strcmp(name, "column")) out += "P\n";
}

int pageOf(Doc *d, const char *url) {
    if (!url || url[0] != '#') return -1;
    const char *id = url + 1;
    int p = ddjvu_document_search_pageno(d->doc, id);
    if (p >= 0) return p;
    char *end = nullptr;
    long n = strtol(id, &end, 10);
    if (end != id && *end == 0 && n > 0) return (int) n - 1;
    return -1;
}

// Inhaltsverzeichnis: "Tiefe<TAB>Seite<TAB>Titel" je Eintrag (Seite 0-basiert, -1 = unbekannt).
void walkOutline(Doc *d, miniexp_t list, int depth, std::string &out) {
    for (; miniexp_consp(list); list = miniexp_cdr(list)) {
        miniexp_t e = miniexp_car(list);
        if (!miniexp_consp(e)) continue;
        miniexp_t t = miniexp_car(e);
        miniexp_t u = miniexp_cadr(e);
        const char *title = miniexp_stringp(t) ? miniexp_to_str(t) : "";
        const char *url = miniexp_stringp(u) ? miniexp_to_str(u) : "";
        out += std::to_string(depth) + "\t" + std::to_string(pageOf(d, url)) + "\t" + clean(title) + "\n";
        walkOutline(d, miniexp_cddr(e), depth + 1, out);
    }
}

ddjvu_page_t *decodedPage(Doc *d, int pageno) {
    ddjvu_page_t *page = ddjvu_page_create_by_pageno(d->doc, pageno);
    if (!page) return nullptr;
    while (!ddjvu_page_decoding_done(page)) handle(d, true);
    if (ddjvu_page_decoding_error(page)) {
        ddjvu_page_release(page);
        handle(d, false);
        return nullptr;
    }
    return page;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_version(JNIEnv *env, jclass) {
    return env->NewStringUTF(ddjvu_get_version_string());
}

JNIEXPORT jstring JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_lastError(JNIEnv *env, jclass) {
    return env->NewStringUTF(g_error.c_str());
}

JNIEXPORT jlong JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_open(JNIEnv *env, jclass, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    Doc *d = new Doc();
    d->ctx = ddjvu_context_create("pdfreader40");
    if (d->ctx) d->doc = ddjvu_document_create_by_filename_utf8(d->ctx, path, TRUE);
    env->ReleaseStringUTFChars(jpath, path);
    if (!d->ctx || !d->doc) {
        g_error = "Datei kann nicht geöffnet werden";
        if (d->ctx) ddjvu_context_release(d->ctx);
        delete d;
        return 0;
    }
    while (!ddjvu_document_decoding_done(d->doc)) handle(d, true);
    if (ddjvu_document_decoding_error(d->doc)) {
        handle(d, false);
        g_error = d->error.empty() ? "Keine lesbare DjVu-Datei" : d->error;
        ddjvu_document_release(d->doc);
        ddjvu_context_release(d->ctx);
        delete d;
        return 0;
    }
    return reinterpret_cast<jlong>(d);
}

JNIEXPORT void JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_close(JNIEnv *, jclass, jlong h) {
    Doc *d = reinterpret_cast<Doc *>(h);
    if (!d) return;
    if (d->doc) ddjvu_document_release(d->doc);
    if (d->ctx) ddjvu_context_release(d->ctx);
    delete d;
}

JNIEXPORT jint JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_pageCount(JNIEnv *, jclass, jlong h) {
    Doc *d = reinterpret_cast<Doc *>(h);
    return d ? ddjvu_document_get_pagenum(d->doc) : 0;
}

// [Breite, Höhe, dpi, Drehung (Vielfache von 90° gegen den Uhrzeigersinn), Seitentyp]
// Seitentyp: 0 unbekannt, 1 Schwarzweiß, 2 Foto, 3 gemischt; null bei unlesbarer Seite.
JNIEXPORT jintArray JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_pageInfo(JNIEnv *env, jclass, jlong h, jint pageno) {
    Doc *d = reinterpret_cast<Doc *>(h);
    if (!d) return nullptr;
    ddjvu_pageinfo_t info;
    ddjvu_status_t r;
    while ((r = ddjvu_document_get_pageinfo(d->doc, pageno, &info)) < DDJVU_JOB_OK) handle(d, true);
    if (r >= DDJVU_JOB_FAILED || info.width <= 0 || info.height <= 0) {
        handle(d, false);
        g_error = d->error.empty() ? "Seite nicht lesbar" : d->error;
        return nullptr;
    }
    int type = 0;
    ddjvu_page_t *page = decodedPage(d, pageno);
    if (page) {
        switch (ddjvu_page_get_type(page)) {
            case DDJVU_PAGETYPE_BITONAL: type = 1; break;
            case DDJVU_PAGETYPE_PHOTO: type = 2; break;
            case DDJVU_PAGETYPE_COMPOUND: type = 3; break;
            default: type = 0;
        }
        ddjvu_page_release(page);
    } else {
        g_error = d->error.empty() ? "Seite nicht lesbar" : d->error;
        return nullptr;
    }
    jint vals[5] = {info.width, info.height, info.dpi > 0 ? info.dpi : 300, info.rotation, type};
    jintArray a = env->NewIntArray(5);
    env->SetIntArrayRegion(a, 0, 5, vals);
    return a;
}

// mode 0: 1 Bit je Pixel (MSB links, 1 = schwarz), Zeile = (w+7)/8 Bytes; 1: RGB24; 2: Graustufen 8 Bit.
JNIEXPORT jbyteArray JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_render(JNIEnv *env, jclass, jlong h, jint pageno,
                                                                         jint w, jint hgt, jint mode) {
    Doc *d = reinterpret_cast<Doc *>(h);
    if (!d || w <= 0 || hgt <= 0) return nullptr;
    ddjvu_page_t *page = decodedPage(d, pageno);
    if (!page) {
        g_error = d->error.empty() ? "Seite nicht lesbar" : d->error;
        return nullptr;
    }
    ddjvu_page_set_rotation(page, DDJVU_ROTATE_0);
    ddjvu_format_style_t style = mode == 0 ? DDJVU_FORMAT_MSBTOLSB : mode == 1 ? DDJVU_FORMAT_RGB24 : DDJVU_FORMAT_GREY8;
    ddjvu_format_t *fmt = ddjvu_format_create(style, 0, nullptr);
    ddjvu_format_set_row_order(fmt, 1);
    ddjvu_format_set_y_direction(fmt, 1);
    size_t row = mode == 0 ? ((size_t) w + 7) / 8 : mode == 1 ? (size_t) w * 3 : (size_t) w;
    std::vector<char> buf;
    try {
        buf.resize(row * (size_t) hgt);
    } catch (...) {
        ddjvu_format_release(fmt);
        ddjvu_page_release(page);
        g_error = "Zu wenig Speicher für die Seite";
        return nullptr;
    }
    ddjvu_rect_t rect = {0, 0, (unsigned) w, (unsigned) hgt};
    ddjvu_render_mode_t rm = mode == 0 ? DDJVU_RENDER_BLACK : DDJVU_RENDER_COLOR;
    if (!ddjvu_page_render(page, rm, &rect, &rect, fmt, (unsigned long) row, buf.data())) {
        // nichts zu zeichnen (leere Seite): weiß
        memset(buf.data(), mode == 0 ? 0 : 0xFF, buf.size());
    }
    ddjvu_format_release(fmt);
    ddjvu_page_release(page);
    handle(d, false);
    jbyteArray a = env->NewByteArray((jsize) buf.size());
    if (a) env->SetByteArrayRegion(a, 0, (jsize) buf.size(), reinterpret_cast<const jbyte *>(buf.data()));
    return a;
}

JNIEXPORT jbyteArray JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_pageText(JNIEnv *env, jclass, jlong h, jint pageno) {
    Doc *d = reinterpret_cast<Doc *>(h);
    if (!d) return nullptr;
    miniexp_t r;
    while ((r = ddjvu_document_get_pagetext(d->doc, pageno, "word")) == miniexp_dummy) handle(d, true);
    std::string out;
    if (miniexp_consp(r)) walkText(r, out);
    ddjvu_miniexp_release(d->doc, r);
    handle(d, false);
    return bytes(env, out);
}

JNIEXPORT jbyteArray JNICALL Java_open_pdfreader_ultimate_io_DjVuNative_outline(JNIEnv *env, jclass, jlong h) {
    Doc *d = reinterpret_cast<Doc *>(h);
    if (!d) return nullptr;
    miniexp_t r;
    while ((r = ddjvu_document_get_outline(d->doc)) == miniexp_dummy) handle(d, true);
    std::string out;
    if (miniexp_consp(r) && miniexp_car(r) == miniexp_symbol("bookmarks")) walkOutline(d, miniexp_cdr(r), 0, out);
    ddjvu_miniexp_release(d->doc, r);
    handle(d, false);
    return bytes(env, out);
}

}  // extern "C"
