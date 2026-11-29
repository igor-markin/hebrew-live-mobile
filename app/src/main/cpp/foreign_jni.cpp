// English and Russian speech in a Hebrew call: NeMo Parakeet TDT 0.6B v3 through the sherpa-onnx C API.
//
// The sherpa-onnx AAR's Kotlin API gives no token log-probabilities, and they are what tells a real English or
// Russian phrase from Hebrew the model wrote down in Latin or Cyrillic letters. The C API's JSON result has
// them (ys_log_probs), so this bridge opens libsherpa-onnx-c-api.so from the same AAR at run time.
// sherpa/c-api.h is the header of that very version (2.0.3): the config struct must match it.

#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <cstring>
#include <string>
#include <vector>

#include "sherpa/c-api.h"

#define TAG "HebrewLiveForeign"

namespace {

struct Api {
    bool ok = false;
    std::string error;
    decltype(&SherpaOnnxCreateOfflineRecognizer) create = nullptr;
    decltype(&SherpaOnnxDestroyOfflineRecognizer) destroy = nullptr;
    decltype(&SherpaOnnxCreateOfflineStream) stream = nullptr;
    decltype(&SherpaOnnxDestroyOfflineStream) destroyStream = nullptr;
    decltype(&SherpaOnnxAcceptWaveformOffline) accept = nullptr;
    decltype(&SherpaOnnxDecodeOfflineStream) decode = nullptr;
    decltype(&SherpaOnnxGetOfflineStreamResultAsJson) json = nullptr;
    decltype(&SherpaOnnxDestroyOfflineStreamResultJson) freeJson = nullptr;
};

Api &api() {
    static Api a = [] {
        Api r;
        void *lib = dlopen("libsherpa-onnx-c-api.so", RTLD_NOW);
        if (lib == nullptr) {
            const char *e = dlerror();
            r.error = e ? e : "dlopen failed";
            return r;
        }
        auto sym = [&](const char *name) {
            void *p = dlsym(lib, name);
            if (p == nullptr && r.error.empty()) r.error = std::string("no symbol ") + name;
            return p;
        };
        r.create = reinterpret_cast<decltype(r.create)>(sym("SherpaOnnxCreateOfflineRecognizer"));
        r.destroy = reinterpret_cast<decltype(r.destroy)>(sym("SherpaOnnxDestroyOfflineRecognizer"));
        r.stream = reinterpret_cast<decltype(r.stream)>(sym("SherpaOnnxCreateOfflineStream"));
        r.destroyStream = reinterpret_cast<decltype(r.destroyStream)>(sym("SherpaOnnxDestroyOfflineStream"));
        r.accept = reinterpret_cast<decltype(r.accept)>(sym("SherpaOnnxAcceptWaveformOffline"));
        r.decode = reinterpret_cast<decltype(r.decode)>(sym("SherpaOnnxDecodeOfflineStream"));
        r.json = reinterpret_cast<decltype(r.json)>(sym("SherpaOnnxGetOfflineStreamResultAsJson"));
        r.freeJson = reinterpret_cast<decltype(r.freeJson)>(sym("SherpaOnnxDestroyOfflineStreamResultJson"));
        r.ok = r.error.empty();
        return r;
    }();
    return a;
}

std::string str(JNIEnv *env, jstring s) {
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_markin_hebrewlive_NativeForeign_loadError(JNIEnv *env, jobject) {
    return env->NewStringUTF(api().error.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_markin_hebrewlive_NativeForeign_create(JNIEnv *env, jobject, jstring encoder, jstring decoder, jstring joiner,
                                               jstring tokens, jint threads) {
    Api &a = api();
    if (!a.ok) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "C API: %s", a.error.c_str());
        return 0;
    }
    std::string enc = str(env, encoder), dec = str(env, decoder), joi = str(env, joiner), tok = str(env, tokens);
    SherpaOnnxOfflineRecognizerConfig config;
    memset(&config, 0, sizeof(config));
    config.feat_config.sample_rate = 16000;
    config.feat_config.feature_dim = 80;
    config.model_config.transducer.encoder = enc.c_str();
    config.model_config.transducer.decoder = dec.c_str();
    config.model_config.transducer.joiner = joi.c_str();
    config.model_config.tokens = tok.c_str();
    config.model_config.num_threads = threads;
    config.model_config.provider = "cpu";
    config.model_config.model_type = "nemo_transducer";
    config.decoding_method = "greedy_search";
    const SherpaOnnxOfflineRecognizer *r = a.create(&config);
    return reinterpret_cast<jlong>(r);
}

/** 16 kHz samples in [-1, 1] -> the result as UTF-8 JSON (text, tokens, timestamps, ys_log_probs). */
JNIEXPORT jbyteArray JNICALL
Java_com_markin_hebrewlive_NativeForeign_decode(JNIEnv *env, jobject, jlong handle, jfloatArray samples) {
    Api &a = api();
    auto *r = reinterpret_cast<const SherpaOnnxOfflineRecognizer *>(handle);
    auto bytes = [&](const char *text) {
        // NewStringUTF wants modified UTF-8: the bytes go as they are and Kotlin decodes them
        jsize len = static_cast<jsize>(strlen(text));
        jbyteArray out = env->NewByteArray(len);
        env->SetByteArrayRegion(out, 0, len, reinterpret_cast<const jbyte *>(text));
        return out;
    };
    if (!a.ok || r == nullptr) return bytes("{}");
    jsize n = env->GetArrayLength(samples);
    std::vector<float> buffer(n);
    env->GetFloatArrayRegion(samples, 0, n, buffer.data());
    const SherpaOnnxOfflineStream *s = a.stream(r);
    a.accept(s, 16000, buffer.data(), n);
    a.decode(r, s);
    const char *json = a.json(s);
    jbyteArray out = bytes(json ? json : "{}");
    if (json) a.freeJson(json);
    a.destroyStream(s);
    return out;
}

JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeForeign_destroy(JNIEnv *, jobject, jlong handle) {
    if (handle != 0 && api().ok) api().destroy(reinterpret_cast<const SherpaOnnxOfflineRecognizer *>(handle));
}

}  // extern "C"
