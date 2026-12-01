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
#include <deque>
#include <functional>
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

// Guessing from earlier calls (prompt lookup): the live screen translates a sentence several times while it grows,
// and each translation mostly repeats the one before. The last tokens are looked up in the earlier calls' tokens and
// what followed them there is decoded with the next token in one pass; the guess is kept while greedy picks the same
// tokens from its logits, so the text is the one the model writes token by token.
int GUESS_KEY_MAX = 4;         // longest run of last tokens looked up
int GUESS_KEY_MIN = 2;         // a single token matches too often to be worth a guess
int HISTORY = 4;               // earlier calls looked in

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
    // 12: forward passes of the generation, 13: tokens guessed, 14: guessed tokens taken.
    double stats[15] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    int guess_max = 8;               // tokens guessed per pass; 0: one token per pass
    std::deque<std::vector<llama_token>> history;   // prompt and generated tokens of the last calls, newest last
    int threads = 4;
    int n_ctx = 2048;
    bool attention = false;          // context built without flash attention, with the callback
    bool watching = false;           // record the chosen heads in this forward pass
    bool all_rows = false;           // record every query of the batch, not only the last
    int n_kv = 0;                    // keys in the last record
    int n_rec = 0;                   // queries in the last record
    std::vector<float> rows;         // n_rec x N_HEADS x n_kv: the recorded queries' attention in the chosen heads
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
// "ru+en": Russian with the Latin letters too (LinkedIn, Zoom, site addresses in a Russian translation).
bool fits(uint32_t c, const std::string &lang) {
    const bool latin = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    if (c < 0x80) return !latin || lang == "ru+en";
    if ((c >= 0xA0 && c <= 0xBF) || c == 0xD7 || c == 0xF7) return true;
    if ((c >= 0x2000 && c <= 0x206F) || (c >= 0x20A0 && c <= 0x20CF) || c == 0x2116 || c == 0x2581) return true;
    if (lang == "ru" || lang == "ru+en") return c >= 0x400 && c <= 0x52F;
    if (lang == "he") return c >= 0x590 && c <= 0x5FF;
    return false;
}

// The tokens a translation into `lang` ("ru", "ru+en", "he") can be written with: those made of its characters, the
// end-of-generation tokens and the byte tokens. Empty for other languages (English needs most of the vocabulary).
std::vector<llama_token> shortlist_of(const llama_vocab *vocab, const std::string &lang) {
    std::vector<llama_token> ids;
    if (lang != "ru" && lang != "he" && lang != "ru+en") return ids;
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
    // [n_kv, n_tokens, n_head]: the row of each query that gives logits (the last token of the batch, or with a
    // guess every token of it)
    const int n_kv = static_cast<int>(t->ne[0]);
    const int64_t first = tr->all_rows ? 0 : t->ne[1] - 1;
    const int n_rec = static_cast<int>(t->ne[1] - first);
    if (tr->n_kv != n_kv || tr->n_rec != n_rec) {
        tr->n_kv = n_kv;
        tr->n_rec = n_rec;
        tr->rows.assign(static_cast<size_t>(n_rec) * N_HEADS * n_kv, 0.f);
    }
    for (int i = 0; i < N_HEADS; ++i) {
        if (HEADS[i][0] != layer || HEADS[i][1] >= t->ne[2]) continue;
        for (int r = 0; r < n_rec; ++r) {
            size_t offset = static_cast<size_t>(HEADS[i][1]) * t->nb[2] + static_cast<size_t>(first + r) * t->nb[1];
            float *dst = tr->rows.data() + (static_cast<size_t>(r) * N_HEADS + i) * n_kv;
            ggml_backend_tensor_get(t, dst, offset, n_kv * sizeof(float));
        }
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

// Whether the attention of query `r` of the last record reached a Hebrew token this call may not cover
// (ClauseGenerator.generate: aligned >= frontier and mass >= min_mass).
bool at_frontier(Translator *t, const std::vector<int> &positions, int accessible, int r) {
    if (t->recorded < N_HEADS || positions.empty() || positions.back() >= t->n_kv || r < 0 || r >= t->n_rec) return false;
    std::vector<int> aligned(N_HEADS);
    double mass = 0;
    std::vector<float> row(positions.size());
    for (int h = 0; h < N_HEADS; ++h) {
        const float *keys = t->rows.data() + (static_cast<size_t>(r) * N_HEADS + h) * t->n_kv;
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

// What may follow `context` (the call's tokens so far): the tokens after the latest place where its last
// GUESS_KEY_MAX..GUESS_KEY_MIN tokens are found, in the earlier calls (newest first), then earlier in `context`.
std::vector<llama_token> guess(const Translator *t, const std::vector<llama_token> &context, int most) {
    std::vector<llama_token> out;
    const int n = static_cast<int>(context.size());
    if (most <= 0) return out;
    for (int key = std::min(GUESS_KEY_MAX, n); key >= GUESS_KEY_MIN; --key) {
        const llama_token *tail = context.data() + n - key;
        auto search = [&](const std::vector<llama_token> &src, int end) {
            // the latest match that has a token after it, within src[0, end)
            for (int j = end - 1; j >= key; --j) {
                if (std::equal(tail, tail + key, src.data() + j - key)) {
                    const int take = std::min(most, static_cast<int>(src.size()) - j);
                    out.assign(src.begin() + j, src.begin() + j + take);
                    return true;
                }
            }
            return false;
        };
        for (auto it = t->history.rbegin(); it != t->history.rend(); ++it) {
            if (search(*it, static_cast<int>(it->size()))) return out;
        }
        if (search(context, n)) return out;
    }
    return out;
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

// Translates `prompt` (already formatted). `on_text(text, frontier)` gets the whole text so far after each complete
// character, and whether the attention that chose the last token reached a Hebrew word this call may not cover;
// returning false stops generation.
// `bounds`: empty, or the UTF-8 byte offsets in the prompt of the open sentence's Hebrew and of its words
// (text start, text end, then start and end of each word split on ' '); `upto`: how many of those words
// this call may cover. With both, and AlignAtt on, the attention is checked after every token.
std::string translate(Translator *t, const std::string &prompt, int max_tokens, bool add_bos, const std::vector<int> &b,
                      int upto, const std::function<bool(const std::string &, bool)> &on_text) {
    t->cancel = false;
    std::memset(t->stats, 0, sizeof(t->stats));

    const double t0 = now_ms();
    int n = -llama_tokenize(t->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, add_bos, true);
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    llama_tokenize(t->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), tokens.data(), n, add_bos, true);

    const int n_ctx = static_cast<int>(llama_n_ctx(t->ctx));
    if (n + max_tokens > n_ctx) max_tokens = std::max(16, n_ctx - n);
    if (n >= n_ctx) {
        LOGE("prompt too long: %d tokens", n);
        t->stats[0] = n;
        t->stats[5] = STOP_ERROR;
        return "";
    }

    // The prompt tokens inside the Hebrew and the word each one belongs to, as ClauseGenerator.prompt does
    // with the tokenizer's offsets: a token belongs to the word its last byte is in (a word's end included).
    std::vector<int> positions;
    int accessible = 0;
    if (t->attention && !b.empty() && upto >= 0) {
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
    t->all_rows = false;
    for (int i = keep; i < n; i += 512) {
        int len = std::min(512, n - i);
        t->watching = watch && i + len == n;
        t->recorded = 0;
        if (llama_decode(t->ctx, llama_batch_get_one(tokens.data() + i, len)) != 0) {
            LOGE("prompt decode failed");
            llama_memory_clear(mem, true);
            t->cached.clear();
            t->stats[5] = STOP_ERROR;
            return "";
        }
        t->cached.insert(t->cached.end(), tokens.begin() + i, tokens.begin() + i + len);
    }
    t->watching = false;
    bool frontier = watch && at_frontier(t, positions, accessible, 0);
    t->stats[6] = keep;
    const double t1 = now_ms();
    t->stats[0] = n;
    t->stats[1] = t1 - t0;

    // The call's tokens (prompt and every token chosen), for the guesses of this call and the next ones.
    std::vector<llama_token> seq = tokens;
    // Guessed tokens decoded after `cached` and not yet chosen; `row`: the batch row whose logits give the next token
    // (-1: the last of the prompt).
    std::vector<llama_token> ahead;
    int row = -1;
    const int most = std::max(0, t->guess_max);
    llama_batch batch = llama_batch_init(most + 1, 0, 1);
    auto drop_ahead = [&]() {
        if (!ahead.empty()) llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(t->cached.size()), -1);
        ahead.clear();
    };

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
        llama_token id = llama_sampler_sample(t->sampler, t->ctx, row);
        // MiLMMT stops on <eos> (1) and <end_of_turn> (106), as in translation.configure.
        if (id == 1 || id == 106 || llama_vocab_is_eog(t->vocab, id)) {
            stop = STOP_EOS;
            break;
        }
        seq.push_back(id);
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
            if (!on_text(text.substr(0, complete), frontier)) {
                ++generated;
                stop = STOP_LISTENER;
                break;
            }
        }
        if (!ahead.empty() && ahead.front() == id) {
            // guessed right: already decoded, its logits are in the next row of the last pass
            ahead.erase(ahead.begin());
            t->cached.push_back(id);
            ++row;
            t->stats[14] += 1;
            frontier = watch && at_frontier(t, positions, accessible, row);
            continue;
        }
        drop_ahead();
        // the chosen token and a guess at what follows it, in one pass
        const int room = std::min(most, std::min(max_tokens - generated - 1, n_ctx - static_cast<int>(t->cached.size()) - 1));
        std::vector<llama_token> guessed = guess(t, seq, room);
        batch.n_tokens = 0;
        for (int i = 0; i <= static_cast<int>(guessed.size()); ++i) {
            const int k = batch.n_tokens++;
            batch.token[k] = i == 0 ? id : guessed[i - 1];
            batch.pos[k] = static_cast<llama_pos>(t->cached.size() + i);
            batch.n_seq_id[k] = 1;
            batch.seq_id[k][0] = 0;
            batch.logits[k] = 1;
        }
        t->watching = watch;
        t->all_rows = true;
        t->recorded = 0;
        int failed = llama_decode(t->ctx, batch);
        t->watching = false;
        t->all_rows = false;
        t->stats[12] += 1;
        t->stats[13] += static_cast<double>(guessed.size());
        if (failed != 0) {
            LOGE("token decode failed");
            llama_memory_clear(mem, true);
            t->cached.clear();
            stop = STOP_ERROR;
            break;
        }
        t->cached.push_back(id);
        ahead = guessed;
        row = 0;
        frontier = watch && at_frontier(t, positions, accessible, row);
    }
    if (stop != STOP_ERROR) drop_ahead();
    llama_batch_free(batch);
    t->history.push_back(std::move(seq));
    while (static_cast<int>(t->history.size()) > HISTORY) t->history.pop_front();
    t->stats[2] = generated;
    t->stats[3] = now_ms() - t1;
    t->stats[5] = stop;
    return text.substr(0, complete_utf8(text));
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
    jdoubleArray out = env->NewDoubleArray(15);
    if (t) env->SetDoubleArrayRegion(out, 0, 15, t->stats);
    return out;
}

// Translates `prompt` (already formatted), see translate(). `listener.onText(String, boolean)`; `jbounds`: null or the
// offsets; `upto`: how many words this call may cover.
JNIEXPORT jstring JNICALL
Java_com_markin_hebrewlive_NativeTranslator_generate(JNIEnv *env, jobject, jlong handle, jstring jprompt,
                                                     jint max_tokens, jboolean add_bos, jintArray jbounds, jint upto,
                                                     jobject listener) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return env->NewStringUTF("");
    jclass listener_class = env->GetObjectClass(listener);
    jmethodID on_text = env->GetMethodID(listener_class, "onText", "(Ljava/lang/String;Z)Z");
    std::vector<int> b;
    if (jbounds != nullptr) {
        std::vector<jint> raw(static_cast<size_t>(env->GetArrayLength(jbounds)));
        env->GetIntArrayRegion(jbounds, 0, static_cast<jsize>(raw.size()), raw.data());
        b.assign(raw.begin(), raw.end());
    }
    const std::string out = translate(t, from_jstring(env, jprompt), max_tokens, add_bos, b, upto,
                                      [&](const std::string &text, bool frontier) {
        jstring partial = to_jstring(env, text);
        jboolean go = env->CallBooleanMethod(listener, on_text, partial, frontier ? JNI_TRUE : JNI_FALSE);
        env->DeleteLocalRef(partial);
        return go == JNI_TRUE;
    });
    env->DeleteLocalRef(listener_class);
    return to_jstring(env, out);
}

// A draft of the next call (the prompt and another model's translation of it, 0.19.0: the 1B draft for the 4B): its
// tokens join the earlier calls the guesses are looked up in, so the call can take the draft's runs several tokens a
// pass while greedy agrees with them. The text written is still the model's own, token by token.
JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeTranslator_hint(JNIEnv *env, jobject, jlong handle, jstring jtext) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return;
    const std::string text = from_jstring(env, jtext);
    int n = -llama_tokenize(t->vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, false, true);
    if (n <= 0) return;
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    llama_tokenize(t->vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), n, false, true);
    t->history.push_back(std::move(tokens));
    while (static_cast<int>(t->history.size()) > HISTORY) t->history.pop_front();
}

// Forgets the earlier calls the guesses come from (the speed test starts each run from the same state).
JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeTranslator_forget(JNIEnv *, jobject, jlong handle) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (!t) return;
    t->history.clear();
    t->cached.clear();
    llama_memory_clear(llama_get_memory(t->ctx), true);
}

// Tokens guessed from earlier calls per forward pass; 0 turns guessing off.
JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeTranslator_setGuess(JNIEnv *, jobject, jlong handle, jint tokens) {
    auto *t = reinterpret_cast<Translator *>(handle);
    if (t) t->guess_max = std::max(0, static_cast<int>(tokens));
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
