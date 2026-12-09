// JNI bridge between LlamaNative.kt and llama.cpp (v1.1.0).
//
// One Session per loaded model. All calls for a session must come from one
// thread at a time; LlamaEngine.kt guarantees that with a single-thread
// dispatcher. Generation is pull-based: Kotlin calls nextToken() in a loop and
// stops calling it to cancel, so no native thread or callback is needed.
//
// Token pieces are returned as raw bytes. A piece can end in the middle of a
// multi-byte UTF-8 character, and JNI's NewStringUTF aborts on such input (and
// on 4-byte characters such as emoji), so decoding happens in Kotlin.

#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <memory>
#include <string>
#include <deque>
#include <mutex>
#include <vector>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "sampling.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define TAG "FreeRavenLlm"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr int BATCH_SIZE = 512;
constexpr int CTX_HEADROOM = 4;

// Return codes shared with LlamaNative.kt.
constexpr jint OK = 0;
constexpr jint ERR_DECODE = 2;
constexpr jint ERR_CONTEXT_FULL = 3;
constexpr jint ERR_BAD_HANDLE = 4;
constexpr jint ERR_EXCEPTION = 5;

// Why a reply ended (shared with LlamaNative.kt).
constexpr int END_NONE = 0;
constexpr int END_EOG = 1;
constexpr int END_LENGTH = 2;
constexpr int END_CONTEXT = 3;
constexpr int END_DECODE = 4;

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    common_batch batch;
    common_chat_templates_ptr templates;
    common_sampler * sampler = nullptr;
    int n_ctx = 0;

    std::vector<common_chat_msg> history;
    llama_pos system_end = 0;   // tokens of the system prompt (never shifted out)
    llama_pos pos = 0;          // next position to write
    llama_pos stop_pos = 0;     // max position for the current reply
    std::string reply;          // bytes of the reply being generated
    bool in_turn = false;
    bool turn_ended_by_eog = false;
    int end_reason = 0;         // END_* below, for the last nextToken() that returned null
    mtmd_context * vision = nullptr; // the model's vision projector (mmproj), when loaded
    std::string vision_path;
};

bool g_backend_ready = false;
std::string g_cpu_variant; // which libggml-cpu-*.so is in use

// llama.cpp's own messages, kept for FreeRaven's log page (Settings → Logs): reading Android's
// log from inside the app is not reliable on Android 13+. Lines are "W text" / "E text" / "I text".
std::mutex g_log_mutex;
std::deque<std::string> g_log_lines;
std::string g_log_partial;
char g_log_level = 'I';

bool noisy(const std::string & line) {
    // Per-tensor and per-key dumps at load time: hundreds of lines with nothing actionable.
    static const char * prefixes[] = {"llama_model_loader: - ", "print_info: ", "load: ", "load_tensors:   ", "llama_context:  ",
                                      "graph_reserve", "sched_reserve", "llama_kv_cache:   "};
    for (const char * p : prefixes) if (line.rfind(p, 0) == 0) return true;
    return false;
}

void log_to_android(ggml_log_level level, const char * text, void *) {
    int prio = ANDROID_LOG_DEBUG;
    if (level == GGML_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_INFO) prio = ANDROID_LOG_INFO;
    __android_log_write(prio, "llama.cpp", text);
    if (level == GGML_LOG_LEVEL_DEBUG || text == nullptr) return;
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (level != GGML_LOG_LEVEL_CONT) g_log_level = level == GGML_LOG_LEVEL_ERROR ? 'E' : level == GGML_LOG_LEVEL_WARN ? 'W' : 'I';
    g_log_partial += text;
    size_t nl;
    while ((nl = g_log_partial.find('\n')) != std::string::npos) {
        std::string line = g_log_partial.substr(0, nl);
        g_log_partial.erase(0, nl + 1);
        if (line.empty() || (g_log_level == 'I' && noisy(line))) continue;
        g_log_lines.push_back(std::string(1, g_log_level) + " " + line);
        if (g_log_lines.size() > 400) g_log_lines.pop_front();
    }
}

std::string to_std(JNIEnv * env, jstring s) {
    if (!s) return {};
    // GetStringUTFChars yields modified UTF-8; use the UTF-16 chars and
    // convert ourselves so emoji and other 4-byte characters survive.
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

bool has_template(const Session * s) {
    return common_chat_templates_was_explicit(s->templates.get());
}

std::string add_and_format(Session * s, const std::string & role, const std::string & content, bool add_assistant) {
    common_chat_msg msg;
    msg.role = role;
    msg.content = content;
    std::string formatted = common_chat_format_single(s->templates.get(), s->history, msg, add_assistant, /*use_jinja*/ false);
    s->history.push_back(msg);
    return formatted;
}

// Discards the older half of the conversation (keeping the system prompt) so
// generation can continue. Returns false if this model's memory cannot shift.
bool shift_context(Session * s) {
    llama_memory_t mem = llama_get_memory(s->ctx);
    if (!llama_memory_can_shift(mem)) return false;
    const int n_discard = (s->pos - s->system_end) / 2;
    if (n_discard <= 0) return false;
    llama_memory_seq_rm(mem, 0, s->system_end, s->system_end + n_discard);
    llama_memory_seq_add(mem, 0, s->system_end + n_discard, s->pos, -n_discard);
    s->pos -= n_discard;
    s->stop_pos -= n_discard;
    LOGI("context shifted: discarded %d tokens, pos=%d", n_discard, s->pos);
    return true;
}

// Decodes tokens at s->pos, shifting the context when it would overflow.
jint decode_tokens(Session * s, const llama_tokens & tokens, bool logits_for_last) {
    for (size_t i = 0; i < tokens.size(); i += BATCH_SIZE) {
        const int n = std::min<int>(BATCH_SIZE, (int) (tokens.size() - i));
        if (s->pos + n >= s->n_ctx - CTX_HEADROOM && !shift_context(s)) return ERR_CONTEXT_FULL;
        s->batch.clear();
        for (int j = 0; j < n; ++j) {
            const bool last = logits_for_last && (i + j == tokens.size() - 1);
            s->batch.add(tokens[i + j], s->pos + j, 0, last);
        }
        if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch.get()) != 0) return ERR_DECODE;
        s->pos += n;
    }
    return OK;
}

void reset_conversation(Session * s) {
    s->history.clear();
    s->system_end = 0;
    s->pos = 0;
    s->stop_pos = 0;
    s->reply.clear();
    s->in_turn = false;
    llama_memory_clear(llama_get_memory(s->ctx), false);
    common_sampler_reset(s->sampler);
}

jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray((jsize) s.size());
    if (arr && !s.empty()) env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return arr;
}

}  // namespace


// ---------------------------------------------------------------------------
// No C++ exception may cross into Java: that aborts the whole app. Every JNI
// entry point runs inside guarded(); an exception becomes the fallback value
// and its message is kept for lastError(), so Kotlin can show it.
// ---------------------------------------------------------------------------
namespace {
// Per thread: the chat and embedding engines run on different threads and each
// reads its own error back on the thread that set it.
thread_local std::string g_last_error;

void remember_error(const char * where, const char * what) {
    g_last_error = std::string(where) + ": " + what;
    LOGE("%s", g_last_error.c_str());
}

template <typename R, typename F>
R guarded(const char * where, R fallback, F && body) {
    try {
        return body();
    } catch (const std::exception & e) {
        remember_error(where, e.what());
    } catch (...) {
        remember_error(where, "unknown native error");
    }
    return fallback;
}

template <typename F>
void guarded_void(const char * where, F && body) {
    try {
        body();
    } catch (const std::exception & e) {
        remember_error(where, e.what());
    } catch (...) {
        remember_error(where, "unknown native error");
    }
}
}  // namespace

#define JNI_FN(name) extern "C" JNIEXPORT auto JNICALL Java_app_freeraven_inference_llm_LlamaNative_##name

JNI_FN(init)(JNIEnv * env, jobject, jstring native_lib_dir, jstring variant) -> void {
    guarded_void("init", [&]() {
    if (g_backend_ready) return;
    llama_log_set(log_to_android, nullptr);
    const std::string dir = to_std(env, native_lib_dir);
    // Pick the CPU backend ourselves rather than ggml's "best score". On ARMv9 phones
    // (Snapdragon 8 Gen 3) that score picks the SVE2/SME builds, which are about 2x slower
    // on 128-bit phone cores (llama.cpp issue #29884) and have caused illegal-instruction
    // crashes on Snapdragons. armv8.6 (NEON + dotprod + int8 matmul) is the well-trodden
    // path. ggml_backend_load() refuses a variant this CPU cannot run, so we fall through.
    static const char * kVariants[] = {"android_armv8.6_1", "android_armv8.2_2", "android_armv8.2_1", "android_armv8.0_1"};
    const std::string wanted = to_std(env, variant);
    std::vector<std::string> order;
    if (!wanted.empty()) order.push_back(wanted);
    for (const char * v : kVariants) if (wanted != v) order.emplace_back(v);
    for (const auto & v : order) {
        const std::string lib = dir + "/libggml-cpu-" + v + ".so";
        if (ggml_backend_load(lib.c_str()) != nullptr) {
            g_cpu_variant = v;
            break;
        }
        LOGW("CPU backend %s not usable here", v.c_str());
    }
    // No fallback to ggml's own choice: on ARMv9 phones that picks the SVE2/SME builds that
    // crashed on the Snapdragon 8 Gen 3 (and those builds are no longer packaged).
    if (g_cpu_variant.empty()) {
        remember_error("init", "no usable CPU backend found in the app's native libraries");
        return;
    }
    LOGI("CPU backend: %s", g_cpu_variant.c_str());
    llama_backend_init();
    g_backend_ready = true;
    });
}

// Returns a session handle, or 0 if the model or context could not be created.
JNI_FN(load)(JNIEnv * env, jobject, jstring jpath, jint n_ctx, jint n_threads, jfloat temperature) -> jlong {
    return guarded("load", (jlong) 0, [&]() -> jlong {
    const std::string path = to_std(env, jpath);
    llama_model_params mp = llama_model_default_params();
    llama_model * model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        LOGE("failed to load model %s", path.c_str());
        return 0;
    }

    const int trained = llama_model_n_ctx_train(model);
    const int ctx_size = trained > 0 ? std::min<int>(n_ctx, trained) : n_ctx;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = ctx_size;
    cp.n_batch = BATCH_SIZE;
    cp.n_ubatch = BATCH_SIZE;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        LOGE("failed to create context (n_ctx=%d)", ctx_size);
        llama_model_free(model);
        return 0;
    }

    auto * s = new Session();
    s->model = model;
    s->ctx = ctx;
    s->n_ctx = (int) llama_n_ctx(ctx);
    s->batch = common_batch(ctx);
    // A template llama.cpp cannot parse must not stop the model from loading: fall back to ChatML.
    try {
        s->templates = common_chat_templates_init(model, "");
    } catch (const std::exception & e) {
        LOGW("chat template not usable (%s); using ChatML", e.what());
        s->templates = common_chat_templates_init(model, "chatml");
    }
    common_params_sampling sp;
    sp.temp = temperature;
    s->sampler = common_sampler_init(model, sp);
    LOGI("model loaded: n_ctx=%d threads=%d chat_template=%s", s->n_ctx, n_threads, has_template(s) ? "yes" : "no");
    return reinterpret_cast<jlong>(s);
    });
}

JNI_FN(contextSize)(JNIEnv *, jobject, jlong h) -> jint {
    return guarded("contextSize", (jint) 0, [&]() -> jint {
    Session * s = from_handle(h);
    return s ? s->n_ctx : 0;
    });
}

// Starts a fresh conversation with the given system prompt (may be empty).
JNI_FN(setSystemPrompt)(JNIEnv * env, jobject, jlong h, jstring jprompt) -> jint {
    return guarded("setSystemPrompt", ERR_EXCEPTION, [&]() -> jint {
    Session * s = from_handle(h);
    if (!s) return ERR_BAD_HANDLE;
    reset_conversation(s);
    const std::string prompt = to_std(env, jprompt);
    if (prompt.empty()) return OK;
    const bool tmpl = has_template(s);
    const std::string text = tmpl ? add_and_format(s, "system", prompt, false) : prompt;
    const llama_tokens tokens = common_tokenize(s->ctx, text, /*add_special*/ true, /*parse_special*/ tmpl);
    if ((int) tokens.size() >= s->n_ctx - CTX_HEADROOM) return ERR_CONTEXT_FULL;
    const jint rc = decode_tokens(s, tokens, false);
    s->system_end = s->pos;
    return rc;
    });
}

// Replays an earlier message ("user" or "assistant") into the model's memory
// without generating a reply. Used to rebuild a conversation after switching
// chats or regenerating; the next startTurn() continues from here.
JNI_FN(appendMessage)(JNIEnv * env, jobject, jlong h, jstring jrole, jstring jtext) -> jint {
    return guarded("appendMessage", ERR_EXCEPTION, [&]() -> jint {
    Session * s = from_handle(h);
    if (!s) return ERR_BAD_HANDLE;
    const std::string role = to_std(env, jrole);
    const std::string text = to_std(env, jtext);
    const bool tmpl = has_template(s);
    const std::string formatted = tmpl ? add_and_format(s, role, text, false) : text + "\n";
    const bool first = s->pos == 0;
    const llama_tokens tokens = common_tokenize(s->ctx, formatted, /*add_special*/ first, /*parse_special*/ tmpl);
    return decode_tokens(s, tokens, false);
    });
}

// Adds a user message and prepares to generate up to max_tokens of reply.
// [jprefix] is written right after the assistant header, before the model continues
// (e.g. an empty <think></think> block, which is how Qwen3.5's template turns thinking off).
JNI_FN(startTurn)(JNIEnv * env, jobject, jlong h, jstring juser, jint max_tokens, jstring jprefix) -> jint {
    return guarded("startTurn", ERR_EXCEPTION, [&]() -> jint {
    Session * s = from_handle(h);
    if (!s) return ERR_BAD_HANDLE;
    const std::string user = to_std(env, juser);
    const bool tmpl = has_template(s);
    std::string text = tmpl ? add_and_format(s, "user", user, true) : user;
    if (tmpl) text += to_std(env, jprefix);
    const bool first = s->pos == 0;
    const llama_tokens tokens = common_tokenize(s->ctx, text, /*add_special*/ first, /*parse_special*/ tmpl);
    const jint rc = decode_tokens(s, tokens, true);
    if (rc != OK) return rc;
    s->stop_pos = s->pos + max_tokens;
    s->reply.clear();
    s->in_turn = true;
    s->turn_ended_by_eog = false;
    s->end_reason = END_NONE;
    return OK;
    });
}

// Loads the model's vision projector (mmproj) so photos can be sent with a message.
// Returns OK, or ERR_EXCEPTION with lastError() set.
JNI_FN(loadVision)(JNIEnv * env, jobject, jlong h, jstring jpath, jint n_threads) -> jint {
    return guarded("loadVision", ERR_EXCEPTION, [&]() -> jint {
    Session * s = from_handle(h);
    if (!s) return ERR_BAD_HANDLE;
    const std::string path = to_std(env, jpath);
    if (s->vision && s->vision_path == path) return OK;
    if (s->vision) { mtmd_free(s->vision); s->vision = nullptr; s->vision_path.clear(); }
    mtmd_context_params p = mtmd_context_params_default();
    p.use_gpu = false;
    p.n_threads = n_threads;
    p.print_timings = false;
    p.warmup = false;
    // Fewer image tokens: a phone CPU encodes them, and they share the chat's context.
    p.image_max_tokens = 640;
    s->vision = mtmd_init_from_file(path.c_str(), s->model, p);
    if (!s->vision) { remember_error("loadVision", "the vision projector could not be loaded"); return ERR_EXCEPTION; }
    if (!mtmd_support_vision(s->vision)) {
        mtmd_free(s->vision); s->vision = nullptr;
        remember_error("loadVision", "this projector has no vision support");
        return ERR_EXCEPTION;
    }
    s->vision_path = path;
    LOGI("vision projector loaded: %s", path.c_str());
    return OK;
    });
}

// Like startTurn(), with photos (encoded JPEG/PNG bytes) placed before the text of the user message.
JNI_FN(startTurnImages)(JNIEnv * env, jobject, jlong h, jstring juser, jint max_tokens, jstring jprefix, jobjectArray jimages) -> jint {
    return guarded("startTurnImages", ERR_EXCEPTION, [&]() -> jint {
    Session * s = from_handle(h);
    if (!s) return ERR_BAD_HANDLE;
    if (!s->vision) { remember_error("startTurnImages", "no vision projector loaded"); return ERR_EXCEPTION; }
    const jsize n_images = jimages ? env->GetArrayLength(jimages) : 0;
    std::vector<mtmd_bitmap *> bitmaps;
    auto free_bitmaps = [&]() { for (auto * b : bitmaps) mtmd_bitmap_free(b); bitmaps.clear(); };
    for (jsize i = 0; i < n_images; ++i) {
        auto * arr = (jbyteArray) env->GetObjectArrayElement(jimages, i);
        const jsize len = env->GetArrayLength(arr);
        std::vector<unsigned char> buf((size_t) len);
        env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte *>(buf.data()));
        env->DeleteLocalRef(arr);
        mtmd_helper_bitmap_wrapper w = mtmd_helper_bitmap_init_from_buf(s->vision, buf.data(), buf.size(), false, mtmd_helper_init_opt_default());
        if (!w.bitmap) { free_bitmaps(); remember_error("startTurnImages", "a photo could not be decoded"); return ERR_EXCEPTION; }
        bitmaps.push_back(w.bitmap);
    }
    // The media markers go first, then the user's words.
    std::string content;
    for (size_t i = 0; i < bitmaps.size(); ++i) content += std::string(mtmd_default_marker()) + "\n";
    content += to_std(env, juser);
    const bool tmpl = has_template(s);
    std::string text = tmpl ? add_and_format(s, "user", content, true) : content;
    if (tmpl) text += to_std(env, jprefix);
    const bool first = s->pos == 0;

    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    mtmd_input_text input{ text.c_str(), text.size(), /*add_special*/ first, /*parse_special*/ tmpl };
    std::vector<const mtmd_bitmap *> cbitmaps(bitmaps.begin(), bitmaps.end());
    const int32_t trc = mtmd_tokenize(s->vision, chunks, &input, cbitmaps.data(), cbitmaps.size());
    free_bitmaps();
    if (trc != 0) {
        mtmd_input_chunks_free(chunks);
        remember_error("startTurnImages", trc == 1 ? "photo count does not match the markers" : "a photo could not be prepared");
        return ERR_EXCEPTION;
    }
    const size_t n_tokens = mtmd_helper_get_n_tokens(chunks);
    if (s->pos + (int) n_tokens >= s->n_ctx - CTX_HEADROOM && !shift_context(s)) { mtmd_input_chunks_free(chunks); return ERR_CONTEXT_FULL; }
    if (s->pos + (int) n_tokens >= s->n_ctx - CTX_HEADROOM) { mtmd_input_chunks_free(chunks); return ERR_CONTEXT_FULL; }
    llama_pos new_pos = s->pos;
    const int32_t erc = mtmd_helper_eval_chunks(s->vision, s->ctx, chunks, s->pos, 0, BATCH_SIZE, /*logits_last*/ true, &new_pos);
    mtmd_input_chunks_free(chunks);
    if (erc != 0) { remember_error("startTurnImages", "the photo could not be read by the model"); return ERR_DECODE; }
    LOGI("photos in context: %d tokens for %d photo(s)", (int) (new_pos - s->pos), (int) n_images);
    s->pos = new_pos;
    s->stop_pos = s->pos + max_tokens;
    s->reply.clear();
    s->in_turn = true;
    s->turn_ended_by_eog = false;
    s->end_reason = END_NONE;
    return OK;
    });
}

// Generates one token. Returns its bytes (possibly an incomplete UTF-8
// sequence), or null when the reply is finished (end of turn, token limit,
// full context, or error).
JNI_FN(nextToken)(JNIEnv * env, jobject, jlong h) -> jbyteArray {
    return guarded("nextToken", (jbyteArray) nullptr, [&]() -> jbyteArray {
    Session * s = from_handle(h);
    if (!s || !s->in_turn) return nullptr;
    if (s->pos >= s->stop_pos) { s->end_reason = END_LENGTH; return nullptr; }
    if (s->pos >= s->n_ctx - CTX_HEADROOM && !shift_context(s)) {
        LOGW("context full, stopping reply");
        s->end_reason = END_CONTEXT;
        return nullptr;
    }

    const llama_token tok = common_sampler_sample(s->sampler, s->ctx, -1);
    common_sampler_accept(s->sampler, tok, true);

    s->batch.clear();
    s->batch.add(tok, s->pos, 0, true);
    if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch.get()) != 0) {
        LOGE("decode failed for generated token");
        s->end_reason = END_DECODE;
        remember_error("nextToken", "llama.cpp could not process the generated token");
        return nullptr;
    }
    s->pos++;

    if (llama_vocab_is_eog(llama_model_get_vocab(s->model), tok)) {
        s->turn_ended_by_eog = true;
        s->end_reason = END_EOG;
        return nullptr;
    }
    const std::string piece = common_token_to_piece(s->ctx, tok);
    s->reply += piece;
    return to_bytes(env, piece);
    });
}

// Closes the current reply: records it in the chat history and, if it was cut
// short (stop button, token limit), writes an end-of-turn token so the model's
// memory matches a finished turn. Safe to call more than once.
JNI_FN(endTurn)(JNIEnv *, jobject, jlong h) -> void {
    guarded_void("endTurn", [&]() {
    Session * s = from_handle(h);
    if (!s || !s->in_turn) return;
    s->in_turn = false;
    if (!s->turn_ended_by_eog) {
        const llama_vocab * vocab = llama_model_get_vocab(s->model);
        llama_token end = llama_vocab_eot(vocab);
        if (end == LLAMA_TOKEN_NULL) end = llama_vocab_eos(vocab);
        if (end != LLAMA_TOKEN_NULL && s->pos < s->n_ctx - CTX_HEADROOM) {
            decode_tokens(s, llama_tokens{end}, false);
        }
    }
    if (has_template(s)) {
        common_chat_msg msg;
        msg.role = "assistant";
        msg.content = s->reply;
        s->history.push_back(msg);
    }
    });
}

JNI_FN(free)(JNIEnv *, jobject, jlong h) -> void {
    guarded_void("free", [&]() {
    Session * s = from_handle(h);
    if (!s) return;
    if (s->vision) mtmd_free(s->vision);
    common_sampler_free(s->sampler);
    s->templates.reset();
    s->batch = common_batch();
    llama_free(s->ctx);
    llama_model_free(s->model);
    delete s;
    });
}

JNI_FN(systemInfo)(JNIEnv * env, jobject) -> jstring {
    return guarded("systemInfo", (jstring) nullptr, [&]() -> jstring {
    std::string info = llama_print_system_info();
    info += " | cpu variant: " + g_cpu_variant;
    info += " | backends:";
    for (size_t i = 0; i < ggml_backend_reg_count(); ++i) {
        info += " ";
        info += ggml_backend_reg_name(ggml_backend_reg_get(i));
    }
    // ASCII only, so NewStringUTF is safe here.
    return env->NewStringUTF(info.c_str());
    });
}

// ---------------------------------------------------------------------------
// Embeddings (memory and knowledge search).
// A separate model/context from the chat session, so memory lookups never
// disturb the conversation in the chat model's memory. Follows llama.cpp's
// examples/embedding: embeddings=true, one sequence, pooled output, L2-normalised.
// ---------------------------------------------------------------------------

namespace {
struct EmbedSession {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    common_batch batch;
    int n_ctx = 0;
    int n_embd = 0;
};
EmbedSession * embed_handle(jlong h) { return reinterpret_cast<EmbedSession *>(h); }
}  // namespace

JNI_FN(embedLoad)(JNIEnv * env, jobject, jstring jpath, jint n_threads) -> jlong {
    return guarded("embedLoad", (jlong) 0, [&]() -> jlong {
    const std::string path = to_std(env, jpath);
    llama_model * model = llama_model_load_from_file(path.c_str(), llama_model_default_params());
    if (!model) {
        LOGE("failed to load embedding model %s", path.c_str());
        return 0;
    }
    if (llama_model_has_encoder(model) && llama_model_has_decoder(model)) {
        LOGE("encoder-decoder models are not supported for embeddings");
        llama_model_free(model);
        return 0;
    }
    const int trained = llama_model_n_ctx_train(model);
    const int n_ctx = trained > 0 ? std::min(trained, 2048) : 2048;
    llama_context_params cp = llama_context_default_params();
    cp.embeddings = true;
    cp.n_ctx = n_ctx;
    // Non-causal embedding models need the whole input in one micro-batch.
    cp.n_batch = n_ctx;
    cp.n_ubatch = n_ctx;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }
    auto * s = new EmbedSession();
    s->model = model;
    s->ctx = ctx;
    s->n_ctx = (int) llama_n_ctx(ctx);
    s->n_embd = llama_model_n_embd_out(model);
    s->batch = common_batch(ctx);
    LOGI("embedding model loaded: n_ctx=%d n_embd=%d pooling=%d", s->n_ctx, s->n_embd, (int) llama_pooling_type(ctx));
    return reinterpret_cast<jlong>(s);
    });
}

JNI_FN(embedDim)(JNIEnv *, jobject, jlong h) -> jint {
    return guarded("embedDim", (jint) 0, [&]() -> jint {
    EmbedSession * s = embed_handle(h);
    return s ? s->n_embd : 0;
    });
}

// Returns the L2-normalised embedding of [jtext], or null on failure.
JNI_FN(embed)(JNIEnv * env, jobject, jlong h, jstring jtext) -> jfloatArray {
    return guarded("embed", (jfloatArray) nullptr, [&]() -> jfloatArray {
    EmbedSession * s = embed_handle(h);
    if (!s) return nullptr;
    const std::string text = to_std(env, jtext);
    llama_tokens tokens = common_tokenize(s->ctx, text, /*add_special*/ true, /*parse_special*/ false);
    if (tokens.empty()) return nullptr;
    if ((int) tokens.size() > s->n_ctx) tokens.resize(s->n_ctx); // long texts are cut; knowledge is chunked first

    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->batch.clear();
    for (size_t i = 0; i < tokens.size(); ++i) s->batch.add(tokens[i], (llama_pos) i, 0, true);
    if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch.get()) < 0) {
        LOGE("embedding decode failed");
        return nullptr;
    }

    std::vector<float> out(s->n_embd, 0.0f);
    if (llama_pooling_type(s->ctx) == LLAMA_POOLING_TYPE_NONE) {
        // No pooling in the model: average the token embeddings ourselves.
        std::vector<float> sum(s->n_embd, 0.0f);
        for (size_t i = 0; i < tokens.size(); ++i) {
            const float * e = llama_get_embeddings_ith(s->ctx, (int32_t) i);
            if (!e) return nullptr;
            for (int j = 0; j < s->n_embd; ++j) sum[j] += e[j];
        }
        for (int j = 0; j < s->n_embd; ++j) sum[j] /= (float) tokens.size();
        common_embd_normalize(sum.data(), out.data(), s->n_embd, 2);
    } else {
        const float * e = llama_get_embeddings_seq(s->ctx, 0);
        if (!e) return nullptr;
        common_embd_normalize(e, out.data(), s->n_embd, 2);
    }
    jfloatArray arr = env->NewFloatArray(s->n_embd);
    if (arr) env->SetFloatArrayRegion(arr, 0, s->n_embd, out.data());
    return arr;
    });
}

JNI_FN(embedFree)(JNIEnv *, jobject, jlong h) -> void {
    guarded_void("embedFree", [&]() {
    EmbedSession * s = embed_handle(h);
    if (!s) return;
    s->batch = common_batch();
    llama_free(s->ctx);
    llama_model_free(s->model);
    delete s;
    });
}

// ---------------------------------------------------------------------------
// Jeveration image generation: the backbone pass (Qwen3.5-4B with Jeveration's LoRA merged, GGUF).
// One request is one forward pass of the reference model, done as two llama.cpp passes, exactly as the
// published helper (Meshwa/Jeveration-GGUF tools/jev_backbone.cpp) does it:
//   pass 1 (causal)     the prefix: prompt tokens, and image embeddings for image-to-image and dense prediction
//   pass 2 (non-causal) the decision tokens / spatial queries; they see the whole cached prefix and each other
//                       in both directions in the full-attention layers (linear-attention layers stay causal)
// The reply is the final hidden states of the pass-2 entries, after the last RMSNorm, which is what the
// image and dense heads (ONNX, in Kotlin) read.
// Entries are {token, t, y, x}; token -1 marks an embedding entry, whose row is taken in order from embd.
// ---------------------------------------------------------------------------

namespace {
struct JevSession {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    int n_embd = 0;
    int n_ubatch = 0;
    std::atomic<bool> abort{false};
};
JevSession * jev_handle(jlong h) { return reinterpret_cast<JevSession *>(h); }
bool jev_should_abort(void * data) { return static_cast<JevSession *>(data)->abort.load(); }

// Adds entries [i0, i1) to the batch; embd advances past each embedding row used.
bool jev_fill(llama_batch_ext * b, const jint * es, int i0, int i1, const float *& embd, int n_embd, bool out) {
    for (int i = i0; i < i1; ++i) {
        const jint * e = es + 4 * i;
        int32_t idx;
        if (e[0] >= 0) {
            idx = llama_batch_ext_add_token(b, 0, (llama_token) e[0]);
            const llama_pos t = e[1];
            if (idx < 0 || !llama_batch_ext_set_pos(b, idx, &t)) return false;
        } else {
            idx = llama_batch_ext_add_embd(b, 0, llama_embd{embd, 1, (size_t) n_embd});
            embd += n_embd;
            const llama_pos pos[4] = {e[1], e[2], e[3], 0};
            if (idx < 0 || !llama_batch_ext_set_pos(b, idx, pos)) return false;
        }
        llama_batch_ext_set_output_embd(b, idx, out);
    }
    return true;
}
}  // namespace

// Returns a backbone handle, or 0. n_ubatch must hold every pass-2 entry (128 decision tokens, 432 dense queries).
JNI_FN(jevLoad)(JNIEnv * env, jobject, jstring jpath, jint n_threads, jint n_ctx, jint n_ubatch) -> jlong {
    return guarded("jevLoad", (jlong) 0, [&]() -> jlong {
    const std::string path = to_std(env, jpath);
    llama_model * model = llama_model_load_from_file(path.c_str(), llama_model_default_params());
    if (!model) {
        remember_error("jevLoad", "the image model file could not be loaded");
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = n_ctx;
    cp.n_batch = n_ubatch;
    cp.n_ubatch = n_ubatch;   // the non-causal pass must fit in one micro-batch
    cp.n_seq_max = 1;
    cp.embeddings = true;
    cp.pooling_type = LLAMA_POOLING_TYPE_NONE;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        remember_error("jevLoad", "could not create the image model's context");
        return 0;
    }
    auto * s = new JevSession();
    s->model = model;
    s->ctx = ctx;
    s->n_embd = llama_model_n_embd(model);
    s->n_ubatch = n_ubatch;
    llama_set_abort_callback(ctx, jev_should_abort, s);
    LOGI("jeveration backbone loaded: n_embd=%d n_ctx=%d n_ubatch=%d threads=%d", s->n_embd, (int) llama_n_ctx(ctx), n_ubatch, n_threads);
    return reinterpret_cast<jlong>(s);
    });
}

JNI_FN(jevEmbd)(JNIEnv *, jobject, jlong h) -> jint {
    JevSession * s = jev_handle(h);
    return s ? s->n_embd : 0;
}

// Token ids of [jtext] in the backbone's vocabulary: no BOS/EOS, special-token text kept as plain text.
JNI_FN(jevTokenize)(JNIEnv * env, jobject, jlong h, jstring jtext) -> jintArray {
    return guarded("jevTokenize", (jintArray) nullptr, [&]() -> jintArray {
    JevSession * s = jev_handle(h);
    if (!s) return nullptr;
    const llama_tokens tokens = common_tokenize(s->ctx, to_std(env, jtext), /*add_special*/ false, /*parse_special*/ false);
    jintArray arr = env->NewIntArray((jsize) tokens.size());
    if (arr && !tokens.empty()) env->SetIntArrayRegion(arr, 0, (jsize) tokens.size(), reinterpret_cast<const jint *>(tokens.data()));
    return arr;
    });
}

// Stops a forward pass in progress (true) or clears the flag (false). Safe from any thread.
JNI_FN(jevAbort)(JNIEnv *, jobject, jlong h, jboolean value) -> void {
    JevSession * s = jev_handle(h);
    if (s) s->abort.store(value == JNI_TRUE);
}

// One forward pass. entries: 4 ints per entry {token, t, y, x}, the first n1 entries are the causal prefix.
// embd: one n_embd row per entry with token -1, in entry order. Returns the hidden states of the
// pass-2 entries [n2 * n_embd], or null (the reason is in lastError()).
JNI_FN(jevForward)(JNIEnv * env, jobject, jlong h, jint n1, jintArray jentries, jfloatArray jembd) -> jfloatArray {
    return guarded("jevForward", (jfloatArray) nullptr, [&]() -> jfloatArray {
    JevSession * s = jev_handle(h);
    if (!s) return nullptr;
    const jsize n_ints = env->GetArrayLength(jentries);
    const int n_all = n_ints / 4;
    const int n2 = n_all - n1;
    if (n_ints % 4 != 0 || n1 < 0 || n2 <= 0) { remember_error("jevForward", "bad entry list"); return nullptr; }
    if (n2 > s->n_ubatch) { remember_error("jevForward", "too many non-causal entries for one micro-batch"); return nullptr; }
    if (n_all > (int) llama_n_ctx(s->ctx)) { remember_error("jevForward", "the request does not fit in the context"); return nullptr; }
    std::vector<jint> es(n_ints);
    env->GetIntArrayRegion(jentries, 0, n_ints, es.data());
    int n_rows = 0;
    for (int i = 0; i < n_all; ++i) n_rows += es[4 * i] < 0;
    std::vector<float> embd((size_t) n_rows * s->n_embd);
    if (jembd == nullptr || env->GetArrayLength(jembd) != (jsize) embd.size()) {
        remember_error("jevForward", "embedding rows do not match the entries");
        return nullptr;
    }
    if (!embd.empty()) env->GetFloatArrayRegion(jembd, 0, (jsize) embd.size(), embd.data());

    llama_memory_clear(llama_get_memory(s->ctx), true);
    const float * e = embd.data();
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> b(llama_batch_ext_init(s->ctx), llama_batch_ext_free);
    // Pass 1: the prefix, causal, in micro-batch sized pieces.
    llama_set_causal_attn(s->ctx, true);
    for (int i0 = 0; i0 < n1; i0 += s->n_ubatch) {
        const int i1 = std::min(i0 + s->n_ubatch, (int) n1);
        llama_batch_ext_clear(b.get());
        if (!jev_fill(b.get(), es.data(), i0, i1, e, s->n_embd, false)) { remember_error("jevForward", "bad prefix entry"); return nullptr; }
        const int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, b.get());
        if (rc != 0) { remember_error("jevForward", s->abort.load() ? "stopped" : "the prompt pass failed"); return nullptr; }
    }
    // Pass 2: decision tokens / queries, non-causal, one micro-batch.
    llama_batch_ext_clear(b.get());
    llama_set_causal_attn(s->ctx, false);
    const bool filled = jev_fill(b.get(), es.data(), n1, n_all, e, s->n_embd, true);
    const int rc = filled ? llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, b.get()) : -1;
    llama_set_causal_attn(s->ctx, true);
    if (!filled) { remember_error("jevForward", "bad decision entry"); return nullptr; }
    if (rc != 0) { remember_error("jevForward", s->abort.load() ? "stopped" : "the image pass failed"); return nullptr; }

    jfloatArray out = env->NewFloatArray((jsize) n2 * s->n_embd);
    if (!out) return nullptr;
    for (int i = 0; i < n2; ++i) {
        const float * row = llama_get_embeddings_ith(s->ctx, i);
        if (!row) { remember_error("jevForward", "no hidden state returned"); return nullptr; }
        env->SetFloatArrayRegion(out, (jsize) i * s->n_embd, s->n_embd, row);
    }
    return out;
    });
}

JNI_FN(jevFree)(JNIEnv *, jobject, jlong h) -> void {
    guarded_void("jevFree", [&]() {
    JevSession * s = jev_handle(h);
    if (!s) return;
    llama_free(s->ctx);
    llama_model_free(s->model);
    delete s;
    });
}

// Message of the last native error (exception), as UTF-8 bytes; empty if none. Clears it.
JNI_FN(lastError)(JNIEnv * env, jobject) -> jbyteArray {
    std::string e;
    e.swap(g_last_error);
    return to_bytes(env, e);
}

// Why the last reply ended: 0 none, 1 end of turn, 2 token limit, 3 context full, 4 decode error.
JNI_FN(endReason)(JNIEnv *, jobject, jlong h) -> jint {
    Session * s = from_handle(h);
    return s ? s->end_reason : 0;
}

// Engine messages since the last call, one per line ("W text"), as UTF-8 bytes.
JNI_FN(drainLog)(JNIEnv * env, jobject) -> jbyteArray {
    std::string out;
    {
        std::lock_guard<std::mutex> lock(g_log_mutex);
        for (const auto & l : g_log_lines) { out += l; out += '\n'; }
        g_log_lines.clear();
    }
    return to_bytes(env, out);
}
