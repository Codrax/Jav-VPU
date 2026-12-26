#include <vector>
// JNI bridge for jav.vpu.WhisperNative (same class on desktop JVM and Android).
#include <jni.h>
#include <string>
#include <cstdio>
#include "whisper.h"

#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace {

void log_cb(ggml_log_level level, const char * text, void *) {
#ifdef __ANDROID__
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_print(ANDROID_LOG_WARN, "JavWhisper", "%s", text);
#else
    if (level >= GGML_LOG_LEVEL_WARN) fputs(text, stderr);
#endif
}

void json_str(std::string & out, const char * s) {
    out += '"';
    for (const unsigned char * p = (const unsigned char *) s; *p; ++p) {
        switch (*p) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (*p < 0x20) { char buf[8]; snprintf(buf, sizeof buf, "\\u%04x", *p); out += buf; }
                else out += (char) *p;   // UTF-8 passes through
        }
    }
    out += '"';
}

std::string jstr(JNIEnv * env, jstring s) {
    if (!s) return {};
    const char * c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

}  // namespace

extern "C" {

/** use_gpu: the first GPU-type ggml device (the phone's NPU registers as one), else the CPU. */
JNIEXPORT jlong JNICALL Java_jav_vpu_WhisperNative_init(JNIEnv * env, jobject, jstring model_path, jboolean use_gpu) {
    whisper_log_set(log_cb, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = use_gpu == JNI_TRUE;
    std::string path = jstr(env, model_path);
    whisper_context * ctx = whisper_init_from_file_with_params(path.c_str(), cp);
    return (jlong) ctx;
}

JNIEXPORT void JNICALL Java_jav_vpu_WhisperNative_free(JNIEnv *, jobject, jlong ctx) {
    if (ctx) whisper_free((whisper_context *) ctx);
}

JNIEXPORT jstring JNICALL Java_jav_vpu_WhisperNative_systemInfo(JNIEnv * env, jobject) {
    return env->NewStringUTF(whisper_print_system_info());
}

JNIEXPORT jboolean JNICALL Java_jav_vpu_WhisperNative_isMultilingual(JNIEnv *, jobject, jlong ctx) {
    return whisper_is_multilingual((whisper_context *) ctx) ? JNI_TRUE : JNI_FALSE;
}

/**
 * Transcribes 16 kHz mono float PCM. language: "auto" or an ISO code ("en", "ro", …).
 * audio_ctx > 0: fast mode (see below); 0: full quality.
 * Returns JSON: {"language":"en","segments":[{"t0":0,"t1":230,"noSpeech":100,"text":"…"}]}
 * (t0/t1 in 10 ms units, noSpeech in 1/10000), or {"error":"…"}.
 */
JNIEXPORT jstring JNICALL Java_jav_vpu_WhisperNative_transcribe(
        JNIEnv * env, jobject, jlong ctx_ptr, jfloatArray pcm, jstring language, jint threads,
        jboolean translate, jstring prompt, jint audio_ctx) {
    auto * ctx = (whisper_context *) ctx_ptr;
    if (!ctx) return env->NewStringUTF("{\"error\":\"model not loaded\"}");

    std::string lang = jstr(env, language);
    std::string initial = jstr(env, prompt);
    jsize n = env->GetArrayLength(pcm);
    jfloat * data = env->GetFloatArrayElements(pcm, nullptr);
    int nt = threads > 0 ? threads : 4;
    // Several spoken languages ("en,ro"): detect, but only pick among those (owner: Spoken languages). An English-only
    // model can't detect: it gets the first one.
    if (lang.find(',') != std::string::npos) {
        std::vector<std::string> allowed;
        size_t s0 = 0;
        while (s0 <= lang.size()) { size_t e = lang.find(',', s0); if (e == std::string::npos) e = lang.size(); if (e > s0) allowed.push_back(lang.substr(s0, e - s0)); s0 = e + 1; }
        std::string best = allowed.empty() ? "en" : allowed[0];
        if (whisper_is_multilingual(ctx) && allowed.size() > 1 && whisper_pcm_to_mel(ctx, data, n, nt) == 0) {
            std::vector<float> probs(whisper_lang_max_id() + 1, 0.0f);
            if (whisper_lang_auto_detect(ctx, 0, nt, probs.data()) >= 0) {
                float top = -1.0f;
                for (auto & l : allowed) { int id = whisper_lang_id(l.c_str()); if (id >= 0 && probs[id] > top) { top = probs[id]; best = l; } }
            }
        }
        lang = best;
    }
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = nt;
    p.language = lang.empty() ? "auto" : lang.c_str();
    p.detect_language = false;   // true = only detect, no transcript
    p.translate = translate;
    p.no_context = true;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.suppress_nst = true;       // drop non-speech tokens ([music], (laughs), …)
    if (!initial.empty()) p.initial_prompt = initial.c_str();
    if (audio_ctx > 0) {
        // Fast mode for live partials: encode only as much of the 30 s window as the audio needs
        // (encoder cost scales with it), one segment, no timestamps, no temperature fallback.
        p.audio_ctx = audio_ctx;
        p.single_segment = true;
        p.no_timestamps = true;
        p.temperature_inc = 0.0f;
        // A cut-off word can send Whisper into a repetition loop ("turn the volume. turn the volume. …").
        // People say ≲ 4 words/s; cap the tokens to what the audio can hold.
        p.max_tokens = 16 + (int) (6LL * env->GetArrayLength(pcm) / 16000);
    }

    int rc = whisper_full(ctx, p, data, n);
    env->ReleaseFloatArrayElements(pcm, data, JNI_ABORT);
    if (rc != 0) {
        std::string err = "{\"error\":\"whisper_full failed (" + std::to_string(rc) + ")\"}";
        return env->NewStringUTF(err.c_str());
    }

    std::string out = "{\"language\":";
    json_str(out, whisper_lang_str(whisper_full_lang_id(ctx)));
    out += ",\"segments\":[";
    int ns = whisper_full_n_segments(ctx);
    for (int i = 0; i < ns; ++i) {
        if (i) out += ',';
        out += "{\"t0\":" + std::to_string(whisper_full_get_segment_t0(ctx, i));
        out += ",\"t1\":" + std::to_string(whisper_full_get_segment_t1(ctx, i));
        // integer per 10 000: no floats in the JSON, so the C locale (decimal comma) can't break it
        out += ",\"noSpeech\":" + std::to_string((int) (whisper_full_get_segment_no_speech_prob(ctx, i) * 10000.0f + 0.5f));
        out += ",\"text\":";
        json_str(out, whisper_full_get_segment_text(ctx, i));
        out += '}';
    }
    out += "]}";
    // NewStringUTF wants modified UTF-8; go through a byte[] → String(UTF-8) to keep emoji etc. intact.
    jbyteArray bytes = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), (const jbyte *) out.data());
    jclass str_cls = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(str_cls, "<init>", "([BLjava/lang/String;)V");
    jstring cs = env->NewStringUTF("UTF-8");
    return (jstring) env->NewObject(str_cls, ctor, bytes, cs);
}

}  // extern "C"
