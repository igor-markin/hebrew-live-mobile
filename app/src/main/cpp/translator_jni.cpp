// Native MiLMMT translator for the Android trial build: llama.cpp on the CPU, greedy decoding,
// the same raw prompt and stop tokens as the desktop contract (src/hebrew_live/translation.py).
#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "llama.h"

#define TAG "HebrewLiveMT"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

// AlignAtt as on the desktop (src/hebrew_live/clause_mt.py): the translation heads of MiLMMT-46-4B from
// AlignAtt4LLM, (layer, query head). llama.cpp has no call that hands out attention, but its eval callback
// shows every layer's attention weights («kq_soft_max-<layer>») when flash attention is off.
const int HEADS[][2] = {{11, 2}, {11, 3}, {6, 4}, {4, 2}};
const int N_HEADS = 4;
const int MARGIN = 1;          // ClauseGenerator(margin=1)
const int WIDTH = 7;           // median filter over the Hebrew tokens (width=7)
const float MIN_MASS = 0.03f;  // attention on the words not to be covered yet (min_mass=.03)

struct Translator {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_sampler *sampler = nullptr;
    const llama_vocab *vocab = nullptr;
    std::atomic<bool> cancel{false};
    // Tokens whose keys and values are in the context now (prompt and decoded output of the last call):
    // the next prompt reuses the common prefix instead of reading it again.
    std::vector<llama_token> cached;
    // Stats of the last call: prompt tokens, prompt ms, generated tokens, generation ms, first token ms,
    // why it stopped (STOP_*), prompt tokens reused from the previous call.
    // 7: aligned Hebrew token of the last attention check, 8: its attention mass past the frontier,
    // 9: Hebrew tokens this call may cover, 10: Hebrew tokens in the prompt, 11: attention checks.
    double stats[12] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    int threads = 4;
    int n_ctx = 2048;
    bool attention = false;          // context built without flash attention, with the callback
    bool watching = false;           // record the chosen heads in this forward pass
    int n_kv = 0;                    // keys in the last record
    std::vector<float> rows;         // N_HEADS x n_kv: the last query's attention in the chosen heads
    int recorded = 0;                // heads recorded in this forward pass
    // The output shortlist (llama_set_output_rows): the language the translation is in, and its tokens.
    std::string target;
    std::vector<llama_token> shortlist;
};

// One UTF-8 code point at s[i], its length in `len`; 0xFFFFFFFF for a broken sequence.
uint32_t code_point(const std::string &s, size_t i, int &len) {
    const auto b = static_cast<unsigned char>(s[i]);
    uint32_t c;
    if (b < 0x80) { len = 1; return b; }
    if ((b >> 5) == 6) { len = 2; c = b & 0x1F; }
    else if ((b >> 4) == 14) { len = 3; c = b & 0x0F; }
    else if ((b >> 3) == 30) { len = 4; c = b & 0x07; }
    else { len = 1; return 0xFFFFFFFF; }
    if (i + len > s.size()) return 0xFFFFFFFF;
    for (int k = 1; k < len; ++k) c = (c << 6) | (static_cast<unsigned char>(s[i + k]) & 0x3F);
    return c;
}

// A character a translation into `lang` may hold: its letters, and digits, punctuation, spaces, «», №, ₪.
bool fits(uint32_t c, const std::string &lang) {
    if (c < 0x80) return !((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'));
    if ((c >= 0xA0 && c <= 0xBF) || c == 0xD7 || c == 0xF7) return true;
    if ((c >= 0x2000 && c <= 0x206F) || (c >= 0x20A0 && c <= 0x20CF) || c == 0x2116 || c == 0x2581) return true;
    if (lang == "ru") return c >= 0x400 && c <= 0x52F;
    if (lang == "he") return c >= 0x590 && c <= 0x5FF;
    return false;
}

// The tokens a translation into `lang` ("ru", "he") can be written with: those made of its characters, the
// end-of-generation tokens and the byte tokens. Empty for other languages (English needs most of the vocabulary).
std::vector<llama_token> shortlist_of(const llama_vocab *vocab, const std::string &lang) {
    std::vector<llama_token> ids;
    if (lang != "ru" && lang != "he") return ids;
    const int n_vocab = llama_vocab_n_tokens(vocab);
    for (llama_token id = 0; id < n_vocab; ++id) {
        const auto attr = llama_vocab_get_attr(vocab, id);
        if (llama_vocab_is_eog(vocab, id) || (attr & LLAMA_TOKEN_ATTR_BYTE)) { ids.push_back(id); continue; }
        if (attr & (LLAMA_TOKEN_ATTR_CONTROL | LLAMA_TOKEN_ATTR_UNUSED | LLAMA_TOKEN_ATTR_UNKNOWN)) continue;
        const std::string text = llama_vocab_get_text(vocab, id);
        bool ok = !text.empty();
        for (size_t i = 0; ok && i < text.size();) {
            int len = 1;
            ok = fits(code_point(text, i, len), lang);
            i += len;
        }
        if (ok) ids.push_back(id);
    }
    return ids;
}

// The eval callback: asked first which tensors it wants, then given each one after it is computed.
bool attention_callback(ggml_tensor *t, bool ask, void *data) {
    auto *tr = static_cast<Translator *>(data);
    if (!tr->watching || std::strncmp(t->name, "kq_soft_max-", 12) != 0) return !ask;
    int layer = std::atoi(t->name + 12);
    bool wanted = false;
    for (int i = 0; i < N_HEADS; ++i) wanted |= HEADS[i][0] == layer;
    if (ask) return wanted && t->type == GGML_TYPE_F32;
    if (!wanted) return true;
    // [n_kv, n_tokens, n_head]: the row of the last token of the batch, the query that gives the next logits
    const int n_kv = static_cast<int>(t->ne[0]);
    const int64_t last = t->ne[1] - 1;
    if (tr->n_kv != n_kv) {
        tr->n_kv = n_kv;
        tr->rows.assign(static_cast<size_t>(N_HEADS) * n_kv, 0.f);
    }
    for (int i = 0; i < N_HEADS; ++i) {
        if (HEADS[i][0] != layer || HEADS[i][1] >= t->ne[2]) continue;
        size_t offset = static_cast<size_t>(HEADS[i][1]) * t->nb[2] + static_cast<size_t>(last) * t->nb[1];
        ggml_backend_tensor_get(t, tr->rows.data() + static_cast<size_t>(i) * n_kv, offset, n_kv * sizeof(float));
        ++tr->recorded;
    }
    return true;
}

bool make_context(Translator *t, bool attention) {
    if (t->ctx) llama_free(t->ctx);
    t->cached.clear();
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(t->n_ctx);
    cparams.n_batch = 512;
    cparams.n_ubatch = 512;
    cparams.n_threads = t->threads;
    cparams.n_threads_batch = t->threads;
    cparams.no_perf = true;
    if (attention) {
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
        cparams.cb_eval = attention_callback;
        cparams.cb_eval_user_data = t;
    }
    t->ctx = llama_init_from_model(t->model, cparams);
    t->attention = attention && t->ctx != nullptr;
    // the shortlist belongs to the context: a new one takes it again
    if (t->ctx && !t->shortlist.empty() && !llama_set_output_rows(t->ctx, t->shortlist.data(), static_cast<int32_t>(t->shortlist.size()))) {
        t->shortlist.clear();
    }
    return t->ctx != nullptr;
}

// The desktop median_filter over one head's row, edge-padded, then its argmax (the first maximum).
int filtered_argmax(const std::vector<float> &row) {
    const int n = static_cast<int>(row.size());
    if (WIDTH <= 1 || n < 2) return static_cast<int>(std::max_element(row.begin(), row.end()) - row.begin());
    const int pad = WIDTH / 2;
    int best = 0;
    float best_value = -1.f;
    float window[WIDTH];
    for (int j = 0; j < n; ++j) {
        for (int k = 0; k < WIDTH; ++k) window[k] = row[std::min(n - 1, std::max(0, j - pad + k))];
        std::nth_element(window, window + WIDTH / 2, window + WIDTH);
        if (window[WIDTH / 2] > best_value) {
            best_value = window[WIDTH / 2];
            best = j;
        }
    }
    return best;
}

// Whether the attention of the last forward pass reached a Hebrew token this call may not cover
// (ClauseGenerator.generate: aligned >= frontier and mass >= min_mass).
bool at_frontier(Translator *t, const std::vector<int> &positions, int accessible) {
    if (t->recorded < N_HEADS || positions.empty() || positions.back() >= t->n_kv) return false;
    std::vector<int> aligned(N_HEADS);
    double mass = 0;
    std::vector<float> row(positions.size());
    for (int h = 0; h < N_HEADS; ++h) {
        const float *keys = t->rows.data() + static_cast<size_t>(h) * t->n_kv;
        for (size_t j = 0; j < positions.size(); ++j) row[j] = keys[positions[j]];
        aligned[h] = filtered_argmax(row);
        for (size_t j = static_cast<size_t>(accessible); j < positions.size(); ++j) mass += row[j];
    }
    mass /= N_HEADS;
    std::sort(aligned.begin(), aligned.end());
    const int median = aligned[(N_HEADS - 1) / 2];
    t->stats[7] = median;
    t->stats[8] = mass;
    t->stats[11] += 1;
    return median >= accessible + MARGIN && mass >= MIN_MASS;
}

enum Stop { STOP_EOS = 0, STOP_NEWLINE = 1, STOP_BUDGET = 2, STOP_CANCEL = 3, STOP_LISTENER = 4, STOP_ERROR = 5 };

double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

void log_callback(ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_print(ANDROID_LOG_WARN, TAG, "%s", text);
}

// Length of the longest prefix of `s` that ends on a complete UTF-8 character.
size_t complete_utf8(const std::string &s) {
    size_t n = s.size();
    size_t i = n;
    int back = 0;
    while (i > 0 && back < 4) {
        unsigned char c = static_cast<unsigned char>(s[i - 1]);
        if ((c & 0xC0) != 0x80) {
            int need = (c & 0x80) == 0 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : 4;
            return (back + 1 >= need) ? n : i - 1;
        }
        --i;
        ++back;
    }
    return n;
}

jstring to_jstring(JNIEnv *env, const std::string &s) {
    // NewStringUTF needs modified UTF-8; go through a byte array and String(bytes, "UTF-8").
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(s.size()));
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    jclass string_class = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(string_class, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    auto result = static_cast<jstring>(env->NewObject(string_class, ctor, bytes, charset));
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(string_class);
    return result;
}

std::string from_jstring(JNIEnv *env, jstring s) {
    jclass string_class = env->GetObjectClass(s);
    jmethodID get_bytes = env->GetMethodID(string_class, "getBytes", "(Ljava/lang/String;)[B");
    jstring charset = env->NewStringUTF("UTF-8");
    auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(s, get_bytes, charset));
    jsize len = env->GetArrayLength(bytes);
    std::string out(static_cast<size_t>(len), '\0');
    env->GetByteArrayRegion(bytes, 0, len, reinterpret_cast<jbyte *>(out.data()));
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(string_class);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_markin_hebrewlive_NativeTranslator_systemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_com_markin_hebrewlive_NativeTranslator_load(JNIEnv *env, jobject, jstring jpath, jint threads, jint n_ctx) {
    llama_log_set(log_callback, nullptr);
    llama_backend_init();
    std::string path = from_jstring(env, jpath);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    auto *t = new Translator();
    t->model = llama_model_load_from_file(path.c_str(), mparams);
    if (!t->model) {
        LOGE("model load failed: %s", path.c_str());
        delete t;
        return 0;
    }
    t->threads = threads;
    t->n_ctx = n_ctx;
    if (!make_context(t, false)) {
        LOGE("context init failed");
        llama_model_free(t->model);
        delete t;
        return 0;
    }
    t->vocab = llama_model_get_vocab(t->model);
    t->sampler = llama_sampler_init_greedy();
    LOGI("loaded %s, threads %d, ctx %d", path.c_str(), threads, n_ctx);
    return reinterpret_cast<jlong>(t);
}

JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeTranslator_setThreads(JNIEnv *, jobject, jlong handle, jint threads) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return;
    t->threads = threads;
    llama_set_n_threads(t->ctx, threads, threads);
}

// AlignAtt on or off: a new context (flash attention off and the callback, or the default), the model stays.
JNIEXPORT jboolean JNICALL
Java_com_markin_hebrewlive_NativeTranslator_setAttention(JNIEnv *, jobject, jlong handle, jboolean on) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return JNI_FALSE;
    if (t->attention != static_cast<bool>(on) && !make_context(t, on) && !make_context(t, false)) return JNI_FALSE;
    LOGI("attention %s", t->attention ? "on" : "off");
    return t->attention ? JNI_TRUE : JNI_FALSE;
}

// The language of the next translations: "ru" or "he" compute the output layer for that language's tokens only
// (llama_set_output_rows), anything else the whole vocabulary. Returns the rows in use, 0 for the whole vocabulary.
JNIEXPORT jint JNICALL
Java_com_markin_hebrewlive_NativeTranslator_setTarget(JNIEnv *env, jobject, jlong handle, jstring jlang) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return 0;
    const std::string lang = from_jstring(env, jlang);
    if (lang == t->target) return static_cast<jint>(t->shortlist.size());
    const double t0 = now_ms();
    t->target = lang;
    t->shortlist = shortlist_of(t->vocab, lang);
    const auto *ids = t->shortlist.empty() ? nullptr : t->shortlist.data();
    if (!llama_set_output_rows(t->ctx, ids, static_cast<int32_t>(t->shortlist.size()))) {
        t->shortlist.clear();
        llama_set_output_rows(t->ctx, nullptr, 0);
    }
    LOGI("target %s: %zu output rows, %.0f ms", lang.c_str(), t->shortlist.size(), now_ms() - t0);
    return static_cast<jint>(t->shortlist.size());
}

JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeTranslator_cancel(JNIEnv *, jobject, jlong handle) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (t) t->cancel = true;
}

JNIEXPORT jdoubleArray JNICALL
Java_com_markin_hebrewlive_NativeTranslator_lastStats(JNIEnv *env, jobject, jlong handle) {
    auto *t = reinterpret_cast<Translator *>(handle);
    jdoubleArray out = env->NewDoubleArray(12);
    if (t) env->SetDoubleArrayRegion(out, 0, 12, t->stats);
    return out;
}

// Translates `prompt` (already formatted). `listener.onText(String, boolean)` gets the whole text so far
// after each complete character, and whether the attention that chose the last token reached a Hebrew word
// this call may not cover; returning false stops generation.
// `jbounds`: null, or the UTF-8 byte offsets in the prompt of the open sentence's Hebrew and of its words
// (text start, text end, then start and end of each word split on ' '); `upto`: how many of those words
// this call may cover. With both, and AlignAtt on, the attention is checked after every token.
JNIEXPORT jstring JNICALL
Java_com_markin_hebrewlive_NativeTranslator_generate(JNIEnv *env, jobject, jlong handle, jstring jprompt,
                                                     jint max_tokens, jboolean add_bos, jintArray jbounds, jint upto,
                                                     jobject listener) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return env->NewStringUTF("");
    t->cancel = false;
    std::memset(t->stats, 0, sizeof(t->stats));

    jclass listener_class = env->GetObjectClass(listener);
    jmethodID on_text = env->GetMethodID(listener_class, "onText", "(Ljava/lang/String;Z)Z");

    const double t0 = now_ms();
    std::string prompt = from_jstring(env, jprompt);
    int n = -llama_tokenize(t->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, add_bos, true);
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    llama_tokenize(t->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), tokens.data(), n, add_bos, true);

    const int n_ctx = static_cast<int>(llama_n_ctx(t->ctx));
    if (n + max_tokens > n_ctx) max_tokens = std::max(16, n_ctx - n);
    if (n >= n_ctx) {
        LOGE("prompt too long: %d tokens", n);
        t->stats[0] = n;
        t->stats[5] = STOP_ERROR;
        return env->NewStringUTF("");
    }

    // The prompt tokens inside the Hebrew and the word each one belongs to, as ClauseGenerator.prompt does
    // with the tokenizer's offsets: a token belongs to the word its last byte is in (a word's end included).
    std::vector<int> positions;
    int accessible = 0;
    if (t->attention && jbounds != nullptr && upto >= 0) {
        std::vector<jint> b(static_cast<size_t>(env->GetArrayLength(jbounds)));
        env->GetIntArrayRegion(jbounds, 0, static_cast<jsize>(b.size()), b.data());
        const int words = static_cast<int>(b.size() / 2) - 1;
        std::string joined;
        char buf[256];
        for (int i = 0; i < n && words > 0; ++i) {
            const int start = static_cast<int>(joined.size());
            int len = llama_token_to_piece(t->vocab, tokens[i], buf, sizeof(buf), 0, true);
            if (len > 0) joined.append(buf, static_cast<size_t>(len));
            const int end = static_cast<int>(joined.size());
            const int middle = std::max(start, end - 1);
            if (middle < b[0] || middle >= b[1]) continue;
            int index = words - 1;
            for (int w = 0; w < words; ++w) {
                if (b[2 + 2 * w] <= middle && middle < b[3 + 2 * w] + 1) {
                    index = w;
                    break;
                }
            }
            positions.push_back(i);
            if (index < upto) ++accessible;
        }
        if (joined != prompt) {
            LOGE("token pieces differ from the prompt: no attention stop in this call");
            positions.clear();
        }
        if (accessible >= static_cast<int>(positions.size())) positions.clear();   // all may be covered: no stop
    }
    t->stats[9] = accessible;
    t->stats[10] = static_cast<double>(positions.size());
    const bool watch = !positions.empty();

    // Keep the longest common prefix with what is already in the context; at least the last prompt
    // token is decoded again, because sampling needs its logits.
    llama_memory_t mem = llama_get_memory(t->ctx);
    int keep = 0;
    while (keep < n - 1 && keep < static_cast<int>(t->cached.size()) && t->cached[keep] == tokens[keep]) ++keep;
    if (keep == 0 || !llama_memory_seq_rm(mem, 0, keep, -1)) {
        llama_memory_clear(mem, true);
        keep = 0;
    }
    t->cached.assign(tokens.begin(), tokens.begin() + keep);
    llama_sampler_reset(t->sampler);
    for (int i = keep; i < n; i += 512) {
        int len = std::min(512, n - i);
        t->watching = watch && i + len == n;
        t->recorded = 0;
        if (llama_decode(t->ctx, llama_batch_get_one(tokens.data() + i, len)) != 0) {
            LOGE("prompt decode failed");
            llama_memory_clear(mem, true);
            t->cached.clear();
            t->stats[5] = STOP_ERROR;
            return env->NewStringUTF("");
        }
        t->cached.insert(t->cached.end(), tokens.begin() + i, tokens.begin() + i + len);
    }
    t->watching = false;
    bool frontier = watch && at_frontier(t, positions, accessible);
    t->stats[6] = keep;
    const double t1 = now_ms();
    t->stats[0] = n;
    t->stats[1] = t1 - t0;

    std::string text;
    size_t emitted = 0;
    int generated = 0;
    int stop = STOP_BUDGET;
    char piece[256];
    for (; generated < max_tokens; ++generated) {
        if (t->cancel) {
            stop = STOP_CANCEL;
            break;
        }
        llama_token id = llama_sampler_sample(t->sampler, t->ctx, -1);
        // MiLMMT stops on <eos> (1) and <end_of_turn> (106), as in translation.configure.
        if (id == 1 || id == 106 || llama_vocab_is_eog(t->vocab, id)) {
            stop = STOP_EOS;
            break;
        }
        int len = llama_token_to_piece(t->vocab, id, piece, sizeof(piece), 0, false);
        if (len > 0) text.append(piece, static_cast<size_t>(len));
        if (generated == 0) t->stats[4] = now_ms() - t0;
        // One translation is one line; the model would otherwise start a new "Hebrew:" turn.
        size_t newline = text.find('\n');
        if (newline != std::string::npos) {
            text.resize(newline);
            ++generated;
            stop = STOP_NEWLINE;
            break;
        }
        size_t complete = complete_utf8(text);
        // While attention is watched, every token is shown to the listener: the stop is decided per token.
        if (complete > emitted || frontier) {
            emitted = complete;
            jstring partial = to_jstring(env, text.substr(0, complete));
            jboolean keep = env->CallBooleanMethod(listener, on_text, partial, frontier ? JNI_TRUE : JNI_FALSE);
            env->DeleteLocalRef(partial);
            if (!keep) {
                ++generated;
                stop = STOP_LISTENER;
                break;
            }
        }
        t->watching = watch;
        t->recorded = 0;
        int failed = llama_decode(t->ctx, llama_batch_get_one(&id, 1));
        t->watching = false;
        frontier = watch && !failed && at_frontier(t, positions, accessible);
        if (failed != 0) {
            LOGE("token decode failed");
            llama_memory_clear(mem, true);
            t->cached.clear();
            stop = STOP_ERROR;
            break;
        }
        t->cached.push_back(id);
    }
    t->stats[2] = generated;
    t->stats[3] = now_ms() - t1;
    t->stats[5] = stop;
    env->DeleteLocalRef(listener_class);
    return to_jstring(env, text.substr(0, complete_utf8(text)));
}

JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeTranslator_free(JNIEnv *, jobject, jlong handle) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return;
    llama_sampler_free(t->sampler);
    llama_free(t->ctx);
    llama_model_free(t->model);
    delete t;
}

}  // extern "C"
