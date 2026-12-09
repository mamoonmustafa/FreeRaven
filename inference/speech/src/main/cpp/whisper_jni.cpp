// JNI bridge between WhisperNative.kt and whisper.cpp (v1.9.6).
//
// One Session per loaded model. transcribe() and the segment getters must be
// called from one thread at a time; WhisperSpeechToText.kt guarantees that with a
// single-thread dispatcher and a mutex. abort() is the exception: it is called
// from another thread while transcribe() is blocked inside whisper_full, and only
// sets an atomic flag that whisper's abort callback polls between encoder and
// decoder steps.
//
// Segment text is returned as raw bytes: JNI's NewStringUTF aborts on 4-byte
// UTF-8 characters, so decoding happens in Kotlin.

#include <android/log.h>
#include <jni.h>

#include <asm/hwcap.h>
#include <sys/auxv.h>

#include <atomic>
#include <cstdint>
#include <cstring>
#include <deque>
#include <exception>
#include <mutex>
#include <string>

#include "whisper.h"

#define TAG "FreeRavenSpeech"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

// Return codes shared with WhisperNative.kt.
constexpr jint OK = 0;
constexpr jint ERR_BAD_HANDLE = -100;
constexpr jint ERR_BAD_LANGUAGE = -101;
constexpr jint ERR_NO_AUDIO = -102;
// Any other negative value is whisper_full's own error code.

struct Session {
    whisper_context * ctx = nullptr;
    std::atomic<bool> abort_requested{false};
};

std::atomic<bool> g_log_ready{false};

// whisper.cpp's messages, kept for FreeRaven's log page (Settings -> Logs), as "W text" lines.
std::mutex g_log_mutex;
std::deque<std::string> g_log_lines;
std::string g_log_partial;
char g_log_level = 'I';
std::string g_last_error;

void remember_error(const std::string & e) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    g_last_error = e;
    LOGE("%s", e.c_str());
}

void log_to_android(ggml_log_level level, const char * text, void *) {
    int prio = ANDROID_LOG_DEBUG;
    if (level == GGML_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_INFO) prio = ANDROID_LOG_INFO;
    __android_log_write(prio, "whisper.cpp", text);
    if (level == GGML_LOG_LEVEL_DEBUG || text == nullptr) return;
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (level != GGML_LOG_LEVEL_CONT) g_log_level = level == GGML_LOG_LEVEL_ERROR ? 'E' : level == GGML_LOG_LEVEL_WARN ? 'W' : 'I';
    g_log_partial += text;
    size_t nl;
    while ((nl = g_log_partial.find('\n')) != std::string::npos) {
        std::string line = g_log_partial.substr(0, nl);
        g_log_partial.erase(0, nl + 1);
        if (line.empty()) continue;
        g_log_lines.push_back(std::string(1, g_log_level) + " " + line);
        if (g_log_lines.size() > 300) g_log_lines.pop_front();
    }
}

// The library is built for armv8.2-a + dotprod + fp16 (CMakeLists.txt). On a CPU without them
// it would die with an illegal instruction, so refuse to load instead.
bool cpu_supported() {
    const unsigned long hw = getauxval(AT_HWCAP);
    return (hw & HWCAP_ASIMDDP) && (hw & HWCAP_ASIMDHP);
}

bool abort_callback(void * data) {
    return static_cast<Session *>(data)->abort_requested.load(std::memory_order_relaxed);
}

std::string to_std(JNIEnv * env, jstring s) {
    if (!s) return {};
    // GetStringUTFChars yields modified UTF-8; convert the UTF-16 chars ourselves
    // so non-BMP characters in file paths survive.
    const jsize len = env->GetStringLength(s);
    const jchar * chars = env->GetStringChars(s, nullptr);
    std::string out;
    out.reserve(len);
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < len && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
            cp = 0x10000 + ((cp - 0xD800) << 10) + (chars[i + 1] - 0xDC00);
            ++i;
        }
        if (cp < 0x80) {
            out += static_cast<char>(cp);
        } else if (cp < 0x800) {
            out += static_cast<char>(0xC0 | (cp >> 6));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out += static_cast<char>(0xE0 | (cp >> 12));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else {
            out += static_cast<char>(0xF0 | (cp >> 18));
            out += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        }
    }
    env->ReleaseStringChars(s, chars);
    return out;
}

Session * from_handle(jlong h) { return reinterpret_cast<Session *>(h); }

jbyteArray to_bytes(JNIEnv * env, const char * s) {
    const jsize n = s ? (jsize) strlen(s) : 0;
    jbyteArray arr = env->NewByteArray(n);
    if (arr && n > 0) env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte *>(s));
    return arr;
}

}  // namespace

#define JNI_FN(name) extern "C" JNIEXPORT auto JNICALL Java_app_freeraven_inference_speech_WhisperNative_##name

// Returns a session handle, or 0 if the model could not be loaded.
JNI_FN(load)(JNIEnv * env, jobject, jstring jpath) -> jlong {
    if (!g_log_ready.exchange(true)) whisper_log_set(log_to_android, nullptr);
    if (!cpu_supported()) {
        remember_error("this phone's CPU lacks the dot-product/fp16 instructions the speech engine needs");
        return 0;
    }
    const std::string path = to_std(env, jpath);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;      // CPU-only build (flash_attn stays at whisper's default, on)
    whisper_context * ctx = nullptr;
    // No C++ exception may cross into Java: that aborts the whole app.
    try {
        ctx = whisper_init_from_file_with_params(path.c_str(), cp);
    } catch (const std::exception & e) {
        remember_error(std::string("loading the speech model: ") + e.what());
        return 0;
    } catch (...) {
        remember_error("loading the speech model: unknown native error");
        return 0;
    }
    if (!ctx) {
        remember_error("could not load the speech model " + path);
        return 0;
    }
    auto * s = new Session();
    s->ctx = ctx;
    LOGI("whisper model loaded: %s (type %s, multilingual=%d)", path.c_str(),
         whisper_model_type_readable(ctx), whisper_is_multilingual(ctx));
    return reinterpret_cast<jlong>(s);
}

JNI_FN(free)(JNIEnv *, jobject, jlong h) -> void {
    Session * s = from_handle(h);
    if (!s) return;
    whisper_free(s->ctx);
    delete s;
}

JNI_FN(isMultilingual)(JNIEnv *, jobject, jlong h) -> jboolean {
    Session * s = from_handle(h);
    return s && whisper_is_multilingual(s->ctx) ? JNI_TRUE : JNI_FALSE;
}

// Clears a pending abort. Called before each transcribe().
JNI_FN(resetAbort)(JNIEnv *, jobject, jlong h) -> void {
    Session * s = from_handle(h);
    if (s) s->abort_requested.store(false);
}

// Thread-safe: asks a running transcribe() to stop at the next encoder/decoder step.
JNI_FN(abort)(JNIEnv *, jobject, jlong h) -> void {
    Session * s = from_handle(h);
    if (s) s->abort_requested.store(true);
}

// Runs whisper_full over the whole buffer. Results are read with the segment
// getters until the next transcribe() or free().
JNI_FN(transcribe)(JNIEnv * env, jobject, jlong h, jfloatArray jpcm, jstring jlanguage, jint n_threads) -> jint {
    Session * s = from_handle(h);
    if (!s) return ERR_BAD_HANDLE;
    const jsize n = jpcm ? env->GetArrayLength(jpcm) : 0;
    if (n <= 0) return ERR_NO_AUDIO;

    // English-only models (*.en) ignore the language token; anything else would
    // only trigger a pointless language detection.
    std::string language = whisper_is_multilingual(s->ctx) ? to_std(env, jlanguage) : "en";
    if (language.empty()) language = "auto";
    if (language != "auto" && whisper_lang_id(language.c_str()) < 0) return ERR_BAD_LANGUAGE;

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = n_threads;
    p.language = language.c_str();
    p.translate = false;
    p.no_context = true;      // each utterance is independent
    p.single_segment = false;
    p.print_special = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.abort_callback = abort_callback;
    p.abort_callback_user_data = s;

    jfloat * pcm = env->GetFloatArrayElements(jpcm, nullptr);
    if (!pcm) return ERR_NO_AUDIO;
    int rc = -1;
    try {
        rc = whisper_full(s->ctx, p, pcm, n);
    } catch (const std::exception & e) {
        remember_error(std::string("transcribing: ") + e.what());
        rc = -103;
    } catch (...) {
        remember_error("transcribing: unknown native error");
        rc = -103;
    }
    env->ReleaseFloatArrayElements(jpcm, pcm, JNI_ABORT);
    if (rc != 0) LOGI("whisper_full returned %d (abort requested: %d)", rc, s->abort_requested.load() ? 1 : 0);
    return rc == 0 ? OK : rc;
}

JNI_FN(segmentCount)(JNIEnv *, jobject, jlong h) -> jint {
    Session * s = from_handle(h);
    return s ? whisper_full_n_segments(s->ctx) : 0;
}

// Segment start/end in centiseconds (whisper's unit).
JNI_FN(segmentStart)(JNIEnv *, jobject, jlong h, jint i) -> jlong {
    Session * s = from_handle(h);
    return s ? whisper_full_get_segment_t0(s->ctx, i) : 0;
}

JNI_FN(segmentEnd)(JNIEnv *, jobject, jlong h, jint i) -> jlong {
    Session * s = from_handle(h);
    return s ? whisper_full_get_segment_t1(s->ctx, i) : 0;
}

// Segment text as UTF-8 bytes (a multi-byte character may straddle segments).
JNI_FN(segmentText)(JNIEnv * env, jobject, jlong h, jint i) -> jbyteArray {
    Session * s = from_handle(h);
    return to_bytes(env, s ? whisper_full_get_segment_text(s->ctx, i) : nullptr);
}

JNI_FN(systemInfo)(JNIEnv * env, jobject) -> jstring {
    return env->NewStringUTF(whisper_print_system_info());
}

// whisper.cpp's messages since the last call, one per line ("W text"), as UTF-8 bytes.
JNI_FN(drainLog)(JNIEnv * env, jobject) -> jbyteArray {
    std::string out;
    {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        for (const auto & l : g_log_lines) { out += l; out += '\n'; }
        g_log_lines.clear();
    }
    return to_bytes(env, out.c_str());
}

// The last native error message (and clears it), as UTF-8 bytes; empty if none.
JNI_FN(lastError)(JNIEnv * env, jobject) -> jbyteArray {
    std::string e;
    {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        e.swap(g_last_error);
    }
    return to_bytes(env, e.c_str());
}
