#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstring>
#include <numeric>
#include <random>
#include <string>
#include <vector>

#include "llama.h"

#define TAG "MindNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static llama_model * g_model = nullptr;
static llama_context * g_ctx = nullptr;
static const llama_vocab * g_vocab = nullptr;
static uint32_t g_n_ctx = 2048;
static int32_t g_n_threads = 4;
// Sampling settings, owned by the app. Defaults match what 0.8.4 shipped with.
static float g_temp = 0.7f;
static int32_t g_top_k = 20;
static float g_top_p = 0.8f;
static float g_min_p = 0.0f;
static int32_t g_pen_last_n = 1024;
static float g_repeat = 1.1f;
static float g_freq = 0.1f;
static float g_present = 0.0f;
static float g_dry_mult = 0.8f;
static float g_dry_base = 1.75f;
static int32_t g_dry_allowed = 2;
static int32_t g_dry_last_n = 1024;
static std::mt19937 g_rng(1234567u);
static std::vector<llama_token> g_recent;   // tokens fed and generated in this run, for the repeat penalty
static llama_sampler * g_smpl = nullptr;
static std::vector<llama_token> g_tokens;   // exactly the tokens this context holds, in order, so a new turn can reuse the cache

static void build_context() {
    if (g_model == nullptr) return;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = g_n_ctx;
    cp.n_batch = 256;
    cp.n_ubatch = 128;
    cp.n_threads = g_n_threads > 1 ? g_n_threads - 1 : 1;
    cp.n_threads_batch = g_n_threads;
    cp.n_seq_max = 1;
    g_ctx = llama_init_from_model(g_model, cp);
    g_tokens.clear();
    if (g_ctx == nullptr) {
        LOGE("context creation failed");
    }
}

// The sampler chain, built once per loaded model. Penalties and DRY both look back over a
// wide window, so the model sees the replies it already gave in this conversation, not just
// the tokens of the answer it is writing now. That is what stops it repeating a sentence.
static void build_sampler() {
    if (g_smpl != nullptr) { llama_sampler_free(g_smpl); g_smpl = nullptr; }
    if (g_vocab == nullptr || g_model == nullptr) return;
    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    sp.no_perf = true;
    g_smpl = llama_sampler_chain_init(sp);
    llama_sampler_chain_add(g_smpl, llama_sampler_init_penalties(
        g_pen_last_n, g_repeat, g_freq, g_present));
    static const char * breakers[] = { "\n", "\"", "\n\n", ". ", ", ", "!", "?", ":", ";" };
    llama_sampler_chain_add(g_smpl, llama_sampler_init_dry(
        g_vocab, llama_model_n_ctx_train(g_model), g_dry_mult, g_dry_base, g_dry_allowed, g_dry_last_n,
        breakers, sizeof(breakers) / sizeof(breakers[0])));
    llama_sampler_chain_add(g_smpl, llama_sampler_init_top_k(g_top_k));
    llama_sampler_chain_add(g_smpl, llama_sampler_init_top_p(g_top_p, 1));
    if (g_min_p > 0.0f) {
        llama_sampler_chain_add(g_smpl, llama_sampler_init_min_p(g_min_p, 1));
    }
    llama_sampler_chain_add(g_smpl, llama_sampler_init_temp(g_temp));
    llama_sampler_chain_add(g_smpl, llama_sampler_init_dist(1234567u));
}

extern "C" JNIEXPORT void JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeSampler(
        JNIEnv *, jobject,
        jfloat temp, jint top_k, jfloat top_p, jfloat min_p,
        jint pen_last_n, jfloat repeat, jfloat freq, jfloat present,
        jfloat dry_mult, jfloat dry_base, jint dry_allowed, jint dry_last_n) {
    g_temp = temp;
    g_top_k = top_k > 0 ? top_k : 1;
    g_top_p = top_p > 0.0f && top_p <= 1.0f ? top_p : 1.0f;
    g_min_p = min_p > 0.0f ? min_p : 0.0f;
    g_pen_last_n = pen_last_n >= 0 ? pen_last_n : 0;
    g_repeat = repeat > 0.0f ? repeat : 1.0f;
    g_freq = freq >= 0.0f ? freq : 0.0f;
    g_present = present >= 0.0f ? present : 0.0f;
    g_dry_mult = dry_mult >= 0.0f ? dry_mult : 0.0f;
    g_dry_base = dry_base > 1.0f ? dry_base : 1.75f;
    g_dry_allowed = dry_allowed >= 0 ? dry_allowed : 0;
    g_dry_last_n = dry_last_n >= 0 ? dry_last_n : 0;
    build_sampler();
    LOGI("sampler set: temp=%.2f top_k=%d top_p=%.2f min_p=%.2f pen_n=%d repeat=%.2f freq=%.2f present=%.2f dry=%.2f/%.2f/%d/%d",
         g_temp, g_top_k, g_top_p, g_min_p, g_pen_last_n, g_repeat, g_freq, g_present,
         g_dry_mult, g_dry_base, g_dry_allowed, g_dry_last_n);
}

static int sample_id(const float * logits, int n_vocab, float temp, int top_k, float top_p, float penalty) {
    if (temp <= 0.0f) {
        int best = 0;
        for (int i = 1; i < n_vocab; ++i) if (logits[i] > logits[best]) best = i;
        return best;
    }
    if (penalty > 1.0f && !g_recent.empty()) {
        // Look back far enough to cover the previous answer, not just this one. A word the
        // model used repeatedly there is penalised once per occurrence, so copying a whole
        // reply verbatim costs more than reusing a single ordinary word.
        int from = (int) g_recent.size() - 256;
        if (from < 0) from = 0;
        for (int i = from; i < (int) g_recent.size(); ++i) {
            int t = (int) g_recent[i];
            if (t >= 0 && t < n_vocab) {
                float v = logits[t];
                const_cast<float *>(logits)[t] = v > 0.0f ? v / penalty : v * penalty;
            }
        }
    }
    if (top_k <= 0 || top_k > n_vocab) top_k = n_vocab;
    std::vector<int> idx(n_vocab);
    std::iota(idx.begin(), idx.end(), 0);
    std::partial_sort(idx.begin(), idx.begin() + top_k, idx.end(),
                      [logits](int a, int b) { return logits[a] > logits[b]; });
    idx.resize(top_k);

    std::vector<double> p(top_k);
    double maxl = logits[idx[0]];
    double sum = 0.0;
    for (int i = 0; i < top_k; ++i) {
        p[i] = std::exp((double(logits[idx[i]]) - maxl) / double(temp));
        sum += p[i];
    }
    for (int i = 0; i < top_k; ++i) p[i] /= sum;

    if (top_p > 0.0f && top_p < 1.0f) {
        double acc = 0.0;
        int keep = top_k;
        for (int i = 0; i < top_k; ++i) {
            acc += p[i];
            if (acc >= double(top_p)) { keep = i + 1; break; }
        }
        if (keep < top_k) {
            double s2 = 0.0;
            for (int i = 0; i < keep; ++i) s2 += p[i];
            for (int i = 0; i < keep; ++i) p[i] /= s2;
            top_k = keep;
        }
    }

    std::discrete_distribution<int> dist(p.begin(), p.begin() + top_k);
    return idx[dist(g_rng)];
}

extern "C" {

JNIEXPORT void JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeInit(JNIEnv *, jobject) {
    llama_backend_init();
    LOGI("backend ready");
}

JNIEXPORT jstring JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeLoad(JNIEnv * env, jobject, jstring jpath, jint n_ctx, jint n_threads) {
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    std::string p(path);
    env->ReleaseStringUTFChars(jpath, path);

    if (g_ctx != nullptr) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model != nullptr) { llama_model_free(g_model); g_model = nullptr; }

    g_n_ctx = (uint32_t) (n_ctx > 0 ? n_ctx : 2048);
    g_n_threads = n_threads > 0 ? n_threads : 4;

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = true;
    mp.use_mlock = false;

    g_model = llama_model_load_from_file(p.c_str(), mp);
    if (g_model == nullptr) {
        LOGE("model load failed: %s", p.c_str());
        return env->NewStringUTF("failed to load the model file");
    }
    g_vocab = llama_model_get_vocab(g_model);
    build_context();
    build_sampler();
    if (g_ctx == nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
        return env->NewStringUTF("failed to create the context (out of memory?)");
    }
    LOGI("model loaded, n_ctx=%u threads=%d", g_n_ctx, g_n_threads);
    return nullptr;
}

JNIEXPORT jboolean JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeReset(JNIEnv *, jobject) {
    if (g_model == nullptr) return JNI_FALSE;
    g_recent.clear();
    g_tokens.clear();
    if (g_ctx != nullptr) { llama_free(g_ctx); g_ctx = nullptr; }
    build_context();
    return g_ctx != nullptr ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_soultechnologies_soulmind_Engine_nativePrompt(JNIEnv * env, jobject, jstring jtext) {
    if (g_ctx == nullptr) return -1;
    const char * text = env->GetStringUTFChars(jtext, nullptr);
    std::string t(text);
    env->ReleaseStringUTFChars(jtext, text);

    int n_max = (int) t.size() + 64;
    std::vector<llama_token> toks(n_max);
    int n = llama_tokenize(g_vocab, t.c_str(), (int32_t) t.size(), toks.data(), (int32_t) toks.size(), true, true);
    if (n < 0) {
        toks.resize(-n);
        n = llama_tokenize(g_vocab, t.c_str(), (int32_t) t.size(), toks.data(), (int32_t) toks.size(), true, true);
    }
    if (n <= 0) return -2;
    toks.resize(n);
    g_recent = toks;

    // Reuse the cache only when the new prompt is the old one plus more at the end, which is
    // the normal case for the next message in a conversation. Then only the new tail is
    // decoded and the positions continue exactly where the context stopped. Anything else
    // (history trimmed, a message deleted, text that tokenizes differently) falls back to a
    // full decode, so a mismatch costs time, never correctness.
    size_t start_from = 0;
    if (!g_tokens.empty() && toks.size() >= g_tokens.size()) {
        bool prefix_ok = true;
        for (size_t i = 0; i < g_tokens.size(); ++i) {
            if (toks[i] != g_tokens[i]) { prefix_ok = false; break; }
        }
        if (prefix_ok) {
            start_from = g_tokens.size();
        }
    }
    if (start_from == 0 && !g_tokens.empty()) {
        llama_memory_clear(llama_get_memory(g_ctx), true);
        g_tokens.clear();
    }
    if (start_from > 0) {
        LOGI("prompt reused %d of %d tokens", (int) start_from, (int) toks.size());
    }

    const int chunk = 192;
    for (size_t i = start_from; i < toks.size(); i += chunk) {
        int m = (int) std::min((size_t) chunk, toks.size() - i);
        llama_batch batch = llama_batch_init(m, 0, 1);
        for (int j = 0; j < m; ++j) {
            batch.token[j] = toks[i + j];
            batch.pos[j] = (llama_pos) (i + j);
            batch.n_seq_id[j] = 1;
            batch.seq_id[j][0] = 0;
            batch.logits[j] = (j == m - 1) ? 1 : 0;
        }
        batch.n_tokens = m;
        int rc = llama_decode(g_ctx, batch);
        llama_batch_free(batch);
        if (rc != 0) {
            LOGE("decode failed on prompt chunk at %d rc=%d", (int) i, rc);
            llama_memory_clear(llama_get_memory(g_ctx), true);
            g_tokens.clear();
            return -3;
        }
    }
    g_tokens.insert(g_tokens.end(), toks.begin() + start_from, toks.end());
    if (g_smpl != nullptr) {
        llama_sampler_reset(g_smpl);
        for (size_t i = 0; i < toks.size(); ++i) llama_sampler_accept(g_smpl, toks[i]);
    }
    return (jint) toks.size();
}

JNIEXPORT jint JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeCount(JNIEnv * env, jobject, jstring jtext) {
    if (g_vocab == nullptr) return -1;
    const char * text = env->GetStringUTFChars(jtext, nullptr);
    std::string t(text);
    env->ReleaseStringUTFChars(jtext, text);

    int n_max = (int) t.size() + 64;
    std::vector<llama_token> toks(n_max);
    int n = llama_tokenize(g_vocab, t.c_str(), (int32_t) t.size(), toks.data(), (int32_t) toks.size(), true, true);
    if (n < 0) return -n;
    return n;
}

JNIEXPORT jbyteArray JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeNext(JNIEnv * env, jobject, jfloat temp, jint top_k, jfloat top_p, jfloat penalty) {
    if (g_ctx == nullptr) return nullptr;
    if (g_smpl == nullptr) return nullptr;
    int id = llama_sampler_sample(g_smpl, g_ctx, -1);
    if (id < 0) return nullptr;
    if (llama_vocab_is_eog(g_vocab, id)) return nullptr;

    char buf[512];
    int len = llama_token_to_piece(g_vocab, id, buf, (int32_t) sizeof(buf), 0, true);
    if (len < 0) len = 0;

    llama_token tok = id;
    llama_pos pos = (llama_pos) g_tokens.size();
    g_recent.push_back(tok);
    g_tokens.push_back(tok);
    if (g_recent.size() > 4096) g_recent.erase(g_recent.begin(), g_recent.begin() + 1024);
    llama_batch batch = llama_batch_init(1, 0, 1);
    batch.token[0] = tok;
    batch.pos[0] = pos;
    batch.n_seq_id[0] = 1;
    batch.seq_id[0][0] = 0;
    batch.logits[0] = 1;
    batch.n_tokens = 1;
    int rc = llama_decode(g_ctx, batch);
    llama_batch_free(batch);
    if (rc != 0) {
        LOGE("decode failed on generation step rc=%d", rc);
        return nullptr;
    }

    jbyteArray out = env->NewByteArray(len);
    if (len > 0) env->SetByteArrayRegion(out, 0, len, (const jbyte *) buf);
    return out;
}

JNIEXPORT void JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeFree(JNIEnv *, jobject) {
    if (g_smpl != nullptr) { llama_sampler_free(g_smpl); g_smpl = nullptr; }
    if (g_ctx != nullptr) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model != nullptr) { llama_model_free(g_model); g_model = nullptr; }
    g_vocab = nullptr;
}

JNIEXPORT jstring JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeInfo(JNIEnv * env, jobject) {
    if (g_ctx == nullptr) return env->NewStringUTF("no model");
    char buf[160];
    snprintf(buf, sizeof(buf), "n_ctx=%u threads=%d", (unsigned) llama_n_ctx(g_ctx), g_n_threads);
    return env->NewStringUTF(buf);
}

}

// ---------------- espeak-ng (the Cairene arz voice) ----------------
// Loaded at runtime so the app carries no link-time dependency on it: if the library or its data
// is missing, every call here returns an empty string and the caller falls back to another voice.
#include <dlfcn.h>

namespace {
using init_fn = int (*)(int, int, const char *, int);
using voice_fn = int (*)(const char *);
using phon_fn = const char *(*)(const void **, int, int);
init_fn p_init = nullptr;
voice_fn p_voice = nullptr;
phon_fn p_phon = nullptr;
bool espeak_ready = false;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeEspeakInit(JNIEnv * env, jobject, jstring jdata) {
    if (espeak_ready) return JNI_TRUE;
    void * h = dlopen("libespeak-ng.so", RTLD_NOW);
    if (h == nullptr) { LOGE("espeak: %s", dlerror()); return JNI_FALSE; }
    p_init = (init_fn) dlsym(h, "espeak_Initialize");
    p_voice = (voice_fn) dlsym(h, "espeak_SetVoiceByName");
    p_phon = (phon_fn) dlsym(h, "espeak_TextToPhonemes");
    if (p_init == nullptr || p_voice == nullptr || p_phon == nullptr) {
        LOGE("espeak: missing symbols");
        return JNI_FALSE;
    }
    const char * data = env->GetStringUTFChars(jdata, nullptr);
    // DONT_EXIT (0x10) is not optional: without it, a missing data tree makes espeak-ng call
    // exit(1) from inside the library, which kills the app and cannot be caught in Kotlin.
    int rate = p_init(2 /* AUDIO_OUTPUT_SYNCHRONOUS */, 0, data, 0x10 /* espeakINITIALIZE_DONT_EXIT */);
    env->ReleaseStringUTFChars(jdata, data);
    if (rate <= 0) { LOGE("espeak: init failed"); return JNI_FALSE; }
    if (p_voice("arz") != 0) { LOGE("espeak: arz voice missing"); return JNI_FALSE; }
    espeak_ready = true;
    LOGI("espeak ready at %d Hz", rate);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeIpa(JNIEnv * env, jobject, jstring jtext) {
    if (!espeak_ready) return env->NewStringUTF("");
    const char * text = env->GetStringUTFChars(jtext, nullptr);
    std::string out;
    const char * p = text;
    int guard = 0;
    while (p != nullptr && *p != 0 && guard++ < 4096) {
        const void * cursor = (const void *) p;
        const char * ipa = p_phon(&cursor, 1 /* UTF8 */, 0x02 /* IPA */);
        if (ipa == nullptr) break;
        if (!out.empty()) out += " ";
        out += ipa;
        const char * next = (const char *) cursor;
        if (next == p) break;
        p = next;
    }
    env->ReleaseStringUTFChars(jtext, text);
    return env->NewStringUTF(out.c_str());
}

// ---------------- tiny-voca inference on the ONNX Runtime sherpa already ships ----------------
// There is exactly one libonnxruntime.so in this APK: the one that arrives with sherpa-onnx. The
// app's own tiny-voca path goes through that same runtime here, so nothing has to satisfy two
// different versioned symbols at once. The C API is resolved at run time, so a missing or
// mismatched runtime is an error string instead of a load failure.
#include "ort/onnxruntime_c_api.h"

// OrtGetApiBase has a fixed signature; the header does not name it, so name it here.
typedef const OrtApiBase *(ORT_API_CALL *OrtGetApiBaseFn)(void);

namespace {
const OrtApi * ort = nullptr;
OrtEnv * ort_env = nullptr;
OrtSession * ort_session = nullptr;
OrtSessionOptions * ort_opts = nullptr;
OrtMemoryInfo * ort_mem = nullptr;
std::string ort_error;

bool ort_start() {
    if (ort != nullptr && ort_session != nullptr) return true;
    void * h = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_GLOBAL);
    if (h == nullptr) { ort_error = std::string("dlopen: ") + dlerror(); return false; }
    auto get_base = (OrtGetApiBaseFn) dlsym(h, "OrtGetApiBase");
    if (get_base == nullptr) { ort_error = "OrtGetApiBase missing"; return false; }
    const OrtApiBase * base = get_base();
    ort = base->GetApi(ORT_API_VERSION);
    if (ort == nullptr) { ort_error = "no API for version " + std::to_string(ORT_API_VERSION); return false; }
    OrtStatus * st = ort->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "soulmind", &ort_env);
    if (st != nullptr) { ort_error = ort->GetErrorMessage(st); ort->ReleaseStatus(st); return false; }
    st = ort->CreateSessionOptions(&ort_opts);
    if (st == nullptr) st = ort->SetIntraOpNumThreads(ort_opts, 4);
    if (st != nullptr) { ort_error = ort->GetErrorMessage(st); ort->ReleaseStatus(st); return false; }
    st = ort->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &ort_mem);
    if (st != nullptr) { ort_error = ort->GetErrorMessage(st); ort->ReleaseStatus(st); return false; }
    return true;
}

void ort_stop() {
    if (ort == nullptr) return;
    if (ort_session != nullptr) { ort->ReleaseSession(ort_session); ort_session = nullptr; }
    if (ort_opts != nullptr) { ort->ReleaseSessionOptions(ort_opts); ort_opts = nullptr; }
    if (ort_mem != nullptr) { ort->ReleaseMemoryInfo(ort_mem); ort_mem = nullptr; }
}
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeVocaVersion(JNIEnv * env, jobject) {
    void * h = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_GLOBAL);
    if (h == nullptr) return env->NewStringUTF("");
    auto get_base = (OrtGetApiBaseFn) dlsym(h, "OrtGetApiBase");
    if (get_base == nullptr) return env->NewStringUTF("");
    const OrtApiBase * base = get_base();
    return env->NewStringUTF(base->GetVersionString());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeVocaLoad(JNIEnv * env, jobject, jstring jpath) {
    ort_error.clear();
    ort_stop();
    if (!ort_start()) return env->NewStringUTF(ort_error.c_str());
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    OrtStatus * st = ort->CreateSession(ort_env, path, ort_opts, &ort_session);
    env->ReleaseStringUTFChars(jpath, path);
    if (st != nullptr) {
        ort_error = ort->GetErrorMessage(st);
        ort->ReleaseStatus(st);
        ort_session = nullptr;
        return env->NewStringUTF(ort_error.c_str());
    }
    return nullptr;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeVocaRun(
        JNIEnv * env, jobject, jlongArray jtokens, jlongArray jstress, jlong jvoice, jfloat jspeed) {
    if (ort == nullptr || ort_session == nullptr) return nullptr;
    jsize n = env->GetArrayLength(jtokens);
    jlong * tokens = env->GetLongArrayElements(jtokens, nullptr);
    jlong * stress = env->GetLongArrayElements(jstress, nullptr);
    jlong shape[2] = { 1, (jlong) n };
    jlong one[1] = { 1 };
    jlong voice = jvoice;
    float speed = jspeed;
    OrtValue * t_tok = nullptr; OrtValue * t_str = nullptr; OrtValue * t_voice = nullptr; OrtValue * t_speed = nullptr;
    OrtValue * out = nullptr;
    jfloatArray result = nullptr;
    OrtStatus * st = ort->CreateTensorWithDataAsOrtValue(ort_mem, tokens, sizeof(jlong) * n, shape, 2,
                                                         ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &t_tok);
    if (st == nullptr) st = ort->CreateTensorWithDataAsOrtValue(ort_mem, stress, sizeof(jlong) * n, shape, 2,
                                                                ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &t_str);
    if (st == nullptr) st = ort->CreateTensorWithDataAsOrtValue(ort_mem, &voice, sizeof(jlong), one, 1,
                                                                ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &t_voice);
    if (st == nullptr) st = ort->CreateTensorWithDataAsOrtValue(ort_mem, &speed, sizeof(float), one, 1,
                                                                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &t_speed);
    if (st == nullptr) {
        const char * in_names[4] = { "tokens", "stress", "voice", "speed" };
        const OrtValue * inputs[4] = { t_tok, t_str, t_voice, t_speed };
        const char * out_names[1] = { "audio" };
        st = ort->Run(ort_session, nullptr, in_names, inputs, 4, out_names, 1, &out);
        if (st == nullptr) {
            float * audio = nullptr;
            st = ort->GetTensorMutableData(out, (void **) &audio);
            if (st == nullptr) {
                OrtTensorTypeAndShapeInfo * info = nullptr;
                st = ort->GetTensorTypeAndShape(out, &info);
                if (st == nullptr) {
                    size_t dims = 0;
                    ort->GetDimensionsCount(info, &dims);
                    std::vector<int64_t> d(dims, 0);
                    ort->GetDimensions(info, d.data(), dims);
                    size_t total = 1;
                    for (auto v : d) total *= (size_t) (v > 0 ? v : 1);
                    ort->ReleaseTensorTypeAndShapeInfo(info);
                    result = env->NewFloatArray((jsize) total);
                    if (result != nullptr && audio != nullptr)
                        env->SetFloatArrayRegion(result, 0, (jsize) total, audio);
                }
            }
        }
        if (st != nullptr) {
            ort_error = ort->GetErrorMessage(st);
            ort->ReleaseStatus(st);
        }
    }
    if (t_tok) ort->ReleaseValue(t_tok);
    if (t_str) ort->ReleaseValue(t_str);
    if (t_voice) ort->ReleaseValue(t_voice);
    if (t_speed) ort->ReleaseValue(t_speed);
    if (out) ort->ReleaseValue(out);
    env->ReleaseLongArrayElements(jtokens, tokens, JNI_ABORT);
    env->ReleaseLongArrayElements(jstress, stress, JNI_ABORT);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeVocaError(JNIEnv * env, jobject) {
    return env->NewStringUTF(ort_error.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_com_soultechnologies_soulmind_Engine_nativeVocaClose(JNIEnv *, jobject) {
    ort_stop();
}
