// JNI bridge to bergamot-translator (BergamotEngine.kt). One BlockingService for the process; a model is a
// TranslationModel built from a marian YAML config whose paths point at the files in the app's folder.
// Not thread safe: one caller at a time (the live engine's call lock).
#include <jni.h>
#include <android/log.h>
#include <memory>
#include <string>
#include <vector>
#include "translator/parser.h"
#include "translator/response.h"
#include "translator/response_options.h"
#include "translator/service.h"
#include "translator/translation_model.h"
#include "tensors/cpu/ruy_threads.h"

using marian::bergamot::BlockingService;
using marian::bergamot::Response;
using marian::bergamot::ResponseOptions;
using marian::bergamot::TranslationModel;

namespace {
BlockingService& service() {
    static BlockingService::Config cfg = [] {
        BlockingService::Config c;
        c.cacheSize = 0;
        c.logger.level = "off";
        return c;
    }();
    static BlockingService s(cfg);
    return s;
}

std::string str(JNIEnv* env, jstring s) {
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

void throwJava(JNIEnv* env, const char* what) {
    env->ThrowNew(env->FindClass("java/lang/RuntimeException"), what);
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_markin_hebrewlive_NativeBergamot_load(JNIEnv* env, jobject, jstring config) {
    try {
        auto options = marian::bergamot::parseOptionsFromString(str(env, config), /*validate=*/false);
        auto* model = new std::shared_ptr<TranslationModel>(std::make_shared<TranslationModel>(options, 1));
        return reinterpret_cast<jlong>(model);
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_ERROR, "bergamot", "load: %s", e.what());
        throwJava(env, e.what());
        return 0;
    }
}

// Translates `text` with one model, or through two (the first's target is the second's source: he→en→ru).
extern "C" JNIEXPORT jstring JNICALL
Java_com_markin_hebrewlive_NativeBergamot_translate(JNIEnv* env, jobject, jlong first, jlong second, jstring text) {
    try {
        std::vector<std::string> sources{str(env, text)};
        ResponseOptions opts;
        opts.qualityScores = false;
        opts.alignment = false;
        opts.HTML = false;
        std::vector<Response> out;
        auto& a = *reinterpret_cast<std::shared_ptr<TranslationModel>*>(first);
        if (second != 0) {
            auto& b = *reinterpret_cast<std::shared_ptr<TranslationModel>*>(second);
            out = service().pivotMultiple(a, b, std::move(sources), {opts});
        } else {
            out = service().translateMultiple(a, std::move(sources), {opts});
        }
        return env->NewStringUTF(out.empty() ? "" : out[0].target.text.c_str());
    } catch (const std::exception& e) {
        __android_log_print(ANDROID_LOG_ERROR, "bergamot", "translate: %s", e.what());
        throwJava(env, e.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeBergamot_free(JNIEnv*, jobject, jlong model) {
    delete reinterpret_cast<std::shared_ptr<TranslationModel>*>(model);
}

// Cores of each matrix multiply (ruy; scripts/patches/ruy-threads.patch, 08.12). 1 is the engine's own.
extern "C" JNIEXPORT void JNICALL
Java_com_markin_hebrewlive_NativeBergamot_setThreads(JNIEnv*, jobject, jint threads) {
    marian::cpu::ruyThreads().store(threads < 1 ? 1 : threads);
}
