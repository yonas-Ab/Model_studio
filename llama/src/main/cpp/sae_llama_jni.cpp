#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <unistd.h>
#include <vector>

#include "chat.h"
#include "common.h"
#include "llama.h"
#include "logging.h"
#include "sampling.h"

namespace {

std::mutex g_chat_mutex;
std::mutex g_emb_mutex;

llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
common_chat_templates_ptr g_chat_templates;
int g_n_batch = 256;
std::vector<llama_token> g_cached_tokens;
std::vector<llama_adapter_lora *> g_lora_adapters;
std::vector<float> g_lora_scales;

llama_model * g_emb_model = nullptr;
llama_context * g_emb_context = nullptr;
long g_last_emb_tokens = 0;
long g_last_emb_ms = 0;

std::atomic<bool> g_abort_generation{false};
std::atomic<bool> g_backend_initialized{false};

bool sae_abort_callback(void * data) {
    auto * flag = static_cast<std::atomic<bool> *>(data);
    return flag != nullptr && flag->load(std::memory_order_relaxed);
}

std::string jstring_to_std(JNIEnv * env, jstring jstr) {
    if (jstr == nullptr) return "";
    const char * chars = env->GetStringUTFChars(jstr, nullptr);
    if (chars == nullptr) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

jobjectArray make_string_array(JNIEnv * env, const std::vector<std::string> & items) {
    jclass strClass = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(items.size()), strClass, nullptr);
    for (size_t i = 0; i < items.size(); ++i) {
        jstring s = env->NewStringUTF(items[i].c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    env->DeleteLocalRef(strClass);
    return arr;
}

std::string get_model_meta(const llama_model * model, const char * key) {
    if (!model) return "";
    char buf[512];
    int32_t len = llama_model_meta_val_str(model, key, buf, sizeof(buf));
    if (len < 0) return "";
    return std::string(buf);
}

std::string get_loaded_backends_summary() {
    std::vector<std::string> names;
    const size_t count = ggml_backend_reg_count();
    for (size_t i = 0; i < count; ++i) {
        auto * reg = ggml_backend_reg_get(i);
        if (!reg) continue;
        const char * name = ggml_backend_reg_name(reg);
        if (name && std::strlen(name) > 0) {
            std::string s(name);
            if (std::find(names.begin(), names.end(), s) == names.end()) {
                names.push_back(s);
            }
        }
    }
    if (names.empty()) return "CPU";
    std::ostringstream oss;
    for (size_t i = 0; i < names.size(); ++i) {
        if (i > 0) oss << ", ";
        oss << names[i];
    }
    return oss.str();
}

enum llama_load_mode map_load_mode(int mode) {
    switch (mode) {
        case 0: return LLAMA_LOAD_MODE_AUTO;
        case 1: return LLAMA_LOAD_MODE_MMAP;
        case 2: return LLAMA_LOAD_MODE_NONE;
        case 3: return LLAMA_LOAD_MODE_MMAP_MLOCK;
        default: return LLAMA_LOAD_MODE_MMAP;
    }
}

enum llama_flash_attn_type map_flash_attn(int mode) {
    switch (mode) {
        case 0: return LLAMA_FLASH_ATTN_TYPE_DISABLED;
        case 1: return LLAMA_FLASH_ATTN_TYPE_ENABLED;
        default: return LLAMA_FLASH_ATTN_TYPE_AUTO;
    }
}

void free_lora_adapters_locked() {
    if (g_context != nullptr) {
        llama_set_adapters_lora(g_context, nullptr, 0, nullptr);
    }
    for (auto * adapter : g_lora_adapters) {
        if (adapter != nullptr) {
            llama_adapter_lora_free(adapter);
        }
    }
    g_lora_adapters.clear();
    g_lora_scales.clear();
}

void unload_chat_model_locked() {
    free_lora_adapters_locked();
    g_cached_tokens.clear();
    g_chat_templates.reset();
    if (g_context != nullptr) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

void unload_embedding_model_locked() {
    if (g_emb_context != nullptr) {
        llama_free(g_emb_context);
        g_emb_context = nullptr;
    }
    if (g_emb_model != nullptr) {
        llama_model_free(g_emb_model);
        g_emb_model = nullptr;
    }
}

bool is_valid_utf8(const char * str) {
    if (!str) return true;
    const auto * bytes = reinterpret_cast<const unsigned char *>(str);
    while (*bytes != 0x00) {
        int num = 0;
        if ((*bytes & 0x80) == 0x00) num = 1;
        else if ((*bytes & 0xE0) == 0xC0) num = 2;
        else if ((*bytes & 0xF0) == 0xE0) num = 3;
        else if ((*bytes & 0xF8) == 0xF0) num = 4;
        else return false;
        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) return false;
            bytes += 1;
        }
    }
    return true;
}

bool ends_with(const std::string & value, const std::string & suffix) {
    if (suffix.empty() || suffix.size() > value.size()) return false;
    return std::equal(suffix.rbegin(), suffix.rend(), value.rbegin());
}

llama_model * load_model_from_path_or_fd(const std::string & path, int fd, const llama_model_params & mparams) {
    if (fd >= 0) {
        int dupFd = dup(fd);
        if (dupFd < 0) {
            SAE_LOGE("dup(%d) failed: %s", fd, strerror(errno));
            return nullptr;
        }
        FILE * fp = fdopen(dupFd, "rb");
        if (!fp) {
            SAE_LOGE("fdopen(%d) failed: %s", dupFd, strerror(errno));
            close(dupFd);
            return nullptr;
        }
        std::rewind(fp);
        llama_model * model = llama_model_load_from_file_ptr(fp, mparams);
        std::fclose(fp);
        return model;
    }
    return llama_model_load_from_file(path.c_str(), mparams);
}

jobjectArray load_chat_model_common(
        JNIEnv * env,
        const std::string & path,
        int fd,
        jint nCtx,
        jint nBatch,
        jint nUbatch,
        jint nThreads,
        jint loadMode,
        jint flashAttn,
        const std::string & tmplOverride) {
    std::lock_guard<std::mutex> lock(g_chat_mutex);
    unload_chat_model_locked();

    if (fd < 0 && path.empty()) {
        return make_string_array(env, {"ERR", "Model file path is empty."});
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0; // CPU-first for Unisoc T606 / Mali-G57 stability
    mparams.load_mode = map_load_mode(loadMode);

    SAE_LOGI("Loading model: %s (fd=%d, loadMode=%d)", path.c_str(), fd, loadMode);
    llama_model * model = load_model_from_path_or_fd(path, fd, mparams);
    if (!model) {
        return make_string_array(env, {"ERR", "Failed to load GGUF model. Verify file access, integrity, and available RAM."});
    }

    const int safeBatch = std::max(32, std::min(1024, static_cast<int>(nBatch)));
    const int safeUbatch = std::max(32, std::min(safeBatch, static_cast<int>(nUbatch)));
    const int safeCtx = std::max(256, static_cast<int>(nCtx));
    const int onlineCores = std::max(1, static_cast<int>(sysconf(_SC_NPROCESSORS_ONLN)));
    const int safeThreads = std::max(1, std::min(onlineCores, static_cast<int>(nThreads)));

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(safeCtx);
    cparams.n_batch = static_cast<uint32_t>(safeBatch);
    cparams.n_ubatch = static_cast<uint32_t>(safeUbatch);
    cparams.n_threads = safeThreads;
    cparams.n_threads_batch = safeThreads;
    cparams.flash_attn_type = map_flash_attn(flashAttn);
    cparams.abort_callback = sae_abort_callback;
    cparams.abort_callback_data = &g_abort_generation;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        llama_model_free(model);
        return make_string_array(env, {"ERR", "Failed to allocate llama_context. Try reducing context size (e.g. 1024 or 2048)."});
    }

    g_model = model;
    g_context = ctx;
    g_n_batch = safeBatch;
    g_cached_tokens.clear();
    g_chat_templates = common_chat_templates_init(model, tmplOverride == "auto" || tmplOverride == "raw" ? "" : tmplOverride);

    char descBuf[256] = {0};
    llama_model_desc(model, descBuf, sizeof(descBuf));
    const std::string arch = get_model_meta(model, "general.architecture");
    const std::string modelName = get_model_meta(model, "general.name");
    const uint64_t nParams = llama_model_n_params(model);
    const uint64_t sizeBytes = llama_model_size(model);
    const int32_t nCtxTrain = llama_model_n_ctx_train(model);
    const uint32_t nCtxActual = llama_n_ctx(ctx);
    const int32_t nEmbd = llama_model_n_embd(model);
    const bool hasTemplate = common_chat_templates_was_explicit(g_chat_templates.get());

    return make_string_array(env, {
        "OK",
        std::string(descBuf),
        arch,
        std::to_string(nParams),
        std::to_string(sizeBytes),
        std::to_string(nCtxTrain),
        std::to_string(nCtxActual),
        std::to_string(nEmbd),
        hasTemplate ? "true" : "false",
        get_loaded_backends_summary(),
        modelName
    });
}

jobjectArray load_embedding_model_common(
        JNIEnv * env,
        const std::string & path,
        int fd,
        jint nCtx,
        jint nThreads,
        jint poolingType,
        jint loadMode) {
    std::lock_guard<std::mutex> lock(g_emb_mutex);
    unload_embedding_model_locked();

    if (fd < 0 && path.empty()) {
        return make_string_array(env, {"ERR", "Embedding model path is empty."});
    }

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    mparams.load_mode = map_load_mode(loadMode);

    llama_model * model = load_model_from_path_or_fd(path, fd, mparams);
    if (!model) {
        return make_string_array(env, {"ERR", "Failed to load embedding GGUF model."});
    }

    const int safeCtx = std::max(128, static_cast<int>(nCtx));
    const int onlineCores = std::max(1, static_cast<int>(sysconf(_SC_NPROCESSORS_ONLN)));
    const int safeThreads = std::max(1, std::min(onlineCores, static_cast<int>(nThreads)));

    llama_context_params cparams = llama_context_default_params();
    cparams.embeddings = true;
    cparams.pooling_type = static_cast<enum llama_pooling_type>(poolingType);
    cparams.n_ctx = static_cast<uint32_t>(safeCtx);
    cparams.n_batch = static_cast<uint32_t>(safeCtx);
    cparams.n_ubatch = static_cast<uint32_t>(safeCtx);
    cparams.n_threads = safeThreads;
    cparams.n_threads_batch = safeThreads;

    llama_context * ctx = llama_init_from_model(model, cparams);
    if (!ctx) {
        llama_model_free(model);
        return make_string_array(env, {"ERR", "Failed to create embedding context."});
    }

    if (llama_model_has_encoder(model) && llama_model_has_decoder(model)) {
        llama_free(ctx);
        llama_model_free(model);
        return make_string_array(env, {"ERR", "Encoder-decoder models are not supported for embeddings in llama.cpp."});
    }

    g_emb_model = model;
    g_emb_context = ctx;

    const int32_t nEmbdOut = llama_model_n_embd_out(model) > 0 ? llama_model_n_embd_out(model) : llama_model_n_embd(model);
    const int actualPooling = static_cast<int>(llama_pooling_type(ctx));
    const int32_t nCtxTrain = llama_model_n_ctx_train(model);
    const uint32_t nCtxActual = llama_n_ctx(ctx);
    const uint64_t sizeBytes = llama_model_size(model);
    const bool encoderOnly = llama_model_has_encoder(model) && !llama_model_has_decoder(model);

    return make_string_array(env, {
        "OK",
        std::to_string(nEmbdOut),
        std::to_string(actualPooling),
        std::to_string(nCtxTrain),
        std::to_string(nCtxActual),
        std::to_string(sizeBytes),
        encoderOnly ? "true" : "false"
    });
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_sae_llama_LlamaNative_nativeInit(JNIEnv * env, jobject /*thiz*/, jstring jNativeLibDir) {
    if (g_backend_initialized.exchange(true)) {
        return;
    }
    llama_log_set(sae_android_log_callback, nullptr);
    const std::string nativeLibDir = jstring_to_std(env, jNativeLibDir);
#ifdef GGML_USE_BACKEND_DL
    if (!nativeLibDir.empty()) {
        SAE_LOGI("Loading ggml backends from: %s", nativeLibDir.c_str());
        ggml_backend_load_all_from_path(nativeLibDir.c_str());
    }
#else
    (void) nativeLibDir;
#endif
    llama_backend_init();
    SAE_LOGI("llama_backend_init complete. Backends: %s", get_loaded_backends_summary().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_sae_llama_LlamaNative_nativeGetSystemInfo(JNIEnv * env, jobject /*thiz*/) {
    const char * info = llama_print_system_info();
    std::string result = info ? info : "";
    result += "\nLoaded Backends: " + get_loaded_backends_summary();
#ifdef GGML_USE_KLEIDIAI
    result += "\nKleidiAI: Enabled";
#endif
    return env->NewStringUTF(result.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_sae_llama_LlamaNative_nativeGetLoadedBackends(JNIEnv * env, jobject /*thiz*/) {
    return env->NewStringUTF(get_loaded_backends_summary().c_str());
}

JNIEXPORT jobjectArray JNICALL
Java_com_sae_llama_LlamaNative_nativeLoadModel(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring jPath,
        jint nCtx,
        jint nBatch,
        jint nUbatch,
        jint nThreads,
        jint loadMode,
        jint flashAttn,
        jstring jChatTemplateOverride) {
    const std::string path = jstring_to_std(env, jPath);
    const std::string tmplOverride = jstring_to_std(env, jChatTemplateOverride);
    return load_chat_model_common(env, path, -1, nCtx, nBatch, nUbatch, nThreads, loadMode, flashAttn, tmplOverride);
}

JNIEXPORT jobjectArray JNICALL
Java_com_sae_llama_LlamaNative_nativeLoadModelFd(
        JNIEnv * env,
        jobject /*thiz*/,
        jint fd,
        jstring jDisplayPath,
        jint nCtx,
        jint nBatch,
        jint nUbatch,
        jint nThreads,
        jint loadMode,
        jint flashAttn,
        jstring jChatTemplateOverride) {
    const std::string path = jstring_to_std(env, jDisplayPath);
    const std::string tmplOverride = jstring_to_std(env, jChatTemplateOverride);
    return load_chat_model_common(env, path, static_cast<int>(fd), nCtx, nBatch, nUbatch, nThreads, loadMode, flashAttn, tmplOverride);
}

JNIEXPORT void JNICALL
Java_com_sae_llama_LlamaNative_nativeUnloadModel(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_chat_mutex);
    unload_chat_model_locked();
}

JNIEXPORT jobjectArray JNICALL
Java_com_sae_llama_LlamaNative_nativeApplyLoraAdapters(
        JNIEnv * env,
        jobject /*thiz*/,
        jobjectArray jPaths,
        jintArray jFds,
        jfloatArray jScales) {
    std::lock_guard<std::mutex> lock(g_chat_mutex);
    if (!g_model || !g_context) {
        return make_string_array(env, {"ERR", "No active base model is loaded."});
    }

    free_lora_adapters_locked();

    const jsize count = jPaths ? env->GetArrayLength(jPaths) : 0;
    if (count == 0) {
        return make_string_array(env, {"OK", "0", ""});
    }

    jint * fdsPtr = jFds ? env->GetIntArrayElements(jFds, nullptr) : nullptr;
    const jsize fdsLen = jFds ? env->GetArrayLength(jFds) : 0;
    jfloat * scalesPtr = jScales ? env->GetFloatArrayElements(jScales, nullptr) : nullptr;
    std::vector<llama_adapter_lora *> loaded;
    std::vector<float> scales;
    std::ostringstream metaSummary;

    for (jsize i = 0; i < count; ++i) {
        auto jPath = static_cast<jstring>(env->GetObjectArrayElement(jPaths, i));
        std::string path = jstring_to_std(env, jPath);
        env->DeleteLocalRef(jPath);

        const int fd = (fdsPtr && i < fdsLen) ? static_cast<int>(fdsPtr[i]) : -1;
        float scale = (scalesPtr && i < env->GetArrayLength(jScales)) ? scalesPtr[i] : 1.0f;

        llama_adapter_lora * adapter = nullptr;
        if (fd >= 0) {
            int dupFd = dup(fd);
            if (dupFd >= 0) {
                FILE * fp = fdopen(dupFd, "rb");
                if (fp) {
                    std::rewind(fp);
                    adapter = llama_adapter_lora_init_from_file_ptr(g_model, fp);
                    std::fclose(fp);
                } else {
                    close(dupFd);
                }
            }
        } else {
            adapter = llama_adapter_lora_init(g_model, path.c_str());
        }

        if (!adapter) {
            for (auto * a : loaded) llama_adapter_lora_free(a);
            if (fdsPtr) env->ReleaseIntArrayElements(jFds, fdsPtr, JNI_ABORT);
            if (scalesPtr) env->ReleaseFloatArrayElements(jScales, scalesPtr, JNI_ABORT);
            return make_string_array(env, {
                "ERR",
                "Incompatible or invalid LoRA GGUF for active base model: " + path
            });
        }
        loaded.push_back(adapter);
        scales.push_back(scale);

        char archBuf[128] = {0};
        llama_adapter_meta_val_str(adapter, "general.architecture", archBuf, sizeof(archBuf));
        if (i > 0) metaSummary << "|";
        metaSummary << (archBuf[0] ? archBuf : "unknown");
    }

    if (fdsPtr) {
        env->ReleaseIntArrayElements(jFds, fdsPtr, JNI_ABORT);
    }
    if (scalesPtr) {
        env->ReleaseFloatArrayElements(jScales, scalesPtr, JNI_ABORT);
    }

    const int32_t rc = llama_set_adapters_lora(
        g_context,
        loaded.data(),
        loaded.size(),
        scales.data()
    );
    if (rc != 0) {
        for (auto * a : loaded) llama_adapter_lora_free(a);
        return make_string_array(env, {
            "ERR",
            "llama_set_adapters_lora rejected adapter set (code " + std::to_string(rc) + ")."
        });
    }

    g_lora_adapters = std::move(loaded);
    g_lora_scales = std::move(scales);
    g_cached_tokens.clear();
    llama_memory_clear(llama_get_memory(g_context), false);

    return make_string_array(env, {
        "OK",
        std::to_string(g_lora_adapters.size()),
        metaSummary.str()
    });
}

JNIEXPORT void JNICALL
Java_com_sae_llama_LlamaNative_nativeClearLoraAdapters(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_chat_mutex);
    free_lora_adapters_locked();
    if (g_context) {
        g_cached_tokens.clear();
        llama_memory_clear(llama_get_memory(g_context), false);
    }
}

JNIEXPORT void JNICALL
Java_com_sae_llama_LlamaNative_nativeRequestStop(JNIEnv * /*env*/, jobject /*thiz*/) {
    g_abort_generation.store(true, std::memory_order_relaxed);
}

JNIEXPORT jobjectArray JNICALL
Java_com_sae_llama_LlamaNative_nativeGenerateChatCompletion(
        JNIEnv * env,
        jobject /*thiz*/,
        jobjectArray jRoles,
        jobjectArray jContents,
        jstring jTemplateMode,
        jfloat temp,
        jfloat topP,
        jint topK,
        jfloat minP,
        jfloat repeatPenalty,
        jint repeatLastN,
        jint maxTokens,
        jobjectArray jStopSequences,
        jobject jListener) {
    std::lock_guard<std::mutex> lock(g_chat_mutex);
    g_abort_generation.store(false, std::memory_order_relaxed);

    if (!g_model || !g_context) {
        return make_string_array(env, {"ERR", "error", "0", "0", "0", "0", "No model loaded"});
    }

    jclass listenerCls = jListener ? env->GetObjectClass(jListener) : nullptr;
    jmethodID onTokenMethod = listenerCls ? env->GetMethodID(listenerCls, "onToken", "(Ljava/lang/String;)V") : nullptr;

    auto emit_token = [&](const std::string & text) {
        if (!jListener || !onTokenMethod || text.empty()) return;
        jstring jPiece = env->NewStringUTF(text.c_str());
        env->CallVoidMethod(jListener, onTokenMethod, jPiece);
        env->DeleteLocalRef(jPiece);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    };

    const jsize msgCount = jRoles ? env->GetArrayLength(jRoles) : 0;
    std::vector<common_chat_msg> chatMsgs;
    chatMsgs.reserve(static_cast<size_t>(msgCount));
    for (jsize i = 0; i < msgCount; ++i) {
        auto jRole = static_cast<jstring>(env->GetObjectArrayElement(jRoles, i));
        auto jContent = static_cast<jstring>(env->GetObjectArrayElement(jContents, i));
        common_chat_msg msg;
        msg.role = jstring_to_std(env, jRole);
        msg.content = jstring_to_std(env, jContent);
        env->DeleteLocalRef(jRole);
        env->DeleteLocalRef(jContent);
        chatMsgs.push_back(std::move(msg));
    }

    const std::string templateMode = jstring_to_std(env, jTemplateMode);
    std::vector<std::string> stopSeqs;
    if (jStopSequences) {
        const jsize stopLen = env->GetArrayLength(jStopSequences);
        for (jsize i = 0; i < stopLen; ++i) {
            auto js = static_cast<jstring>(env->GetObjectArrayElement(jStopSequences, i));
            std::string s = jstring_to_std(env, js);
            env->DeleteLocalRef(js);
            if (!s.empty()) stopSeqs.push_back(std::move(s));
        }
    }

    std::string formattedPrompt;
    if (templateMode == "raw") {
        std::ostringstream oss;
        for (const auto & m : chatMsgs) {
            if (m.role == "system") {
                oss << m.content << "\n\n";
            } else if (m.role == "user") {
                oss << "User: " << m.content << "\n";
            } else {
                oss << "Assistant: " << m.content << "\n";
            }
        }
        oss << "Assistant:";
        formattedPrompt = oss.str();
    } else {
        common_chat_templates * activeTemplates = g_chat_templates.get();
        common_chat_templates_ptr overrideTemplates;
        if (!templateMode.empty() && templateMode != "auto") {
            overrideTemplates = common_chat_templates_init(g_model, templateMode);
            if (overrideTemplates) {
                activeTemplates = overrideTemplates.get();
            }
        }

        common_chat_templates_inputs inputs;
        inputs.messages = chatMsgs;
        inputs.add_generation_prompt = true;
        inputs.use_jinja = true;

        try {
            auto params = common_chat_templates_apply(activeTemplates, inputs);
            formattedPrompt = params.prompt.str();
            for (const auto & s : params.additional_stops) {
                if (!s.empty()) stopSeqs.push_back(s);
            }
        } catch (const std::exception & e) {
            SAE_LOGW("Jinja template failed (%s), retrying with built-in template", e.what());
            inputs.use_jinja = false;
            try {
                auto params = common_chat_templates_apply(activeTemplates, inputs);
                formattedPrompt = params.prompt.str();
                for (const auto & s : params.additional_stops) {
                    if (!s.empty()) stopSeqs.push_back(s);
                }
            } catch (...) {
                std::ostringstream oss;
                for (const auto & m : chatMsgs) {
                    oss << m.role << ": " << m.content << "\n";
                }
                oss << "assistant:";
                formattedPrompt = oss.str();
            }
        }
    }

    auto promptTokens = common_tokenize(g_context, formattedPrompt, true, true);
    const int nCtx = static_cast<int>(llama_n_ctx(g_context));
    const int nMaxKeep = std::max(64, nCtx - 64);
    if (static_cast<int>(promptTokens.size()) > nMaxKeep) {
        const size_t drop = promptTokens.size() - static_cast<size_t>(nMaxKeep);
        promptTokens.erase(promptTokens.begin(), promptTokens.begin() + static_cast<std::ptrdiff_t>(drop));
        SAE_LOGW("Prompt truncated by %zu tokens to fit n_ctx=%d", drop, nCtx);
    }

    // Reuse KV cache prefix if matching
    size_t commonPrefix = 0;
    const size_t minLen = std::min(g_cached_tokens.size(), promptTokens.size());
    while (commonPrefix < minLen && g_cached_tokens[commonPrefix] == promptTokens[commonPrefix]) {
        commonPrefix++;
    }
    if (commonPrefix == promptTokens.size() && commonPrefix > 0) {
        commonPrefix -= 1; // Always decode at least the last prompt token for logits
    }

    llama_memory_t mem = llama_get_memory(g_context);
    if (commonPrefix > 0 && llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(commonPrefix), -1)) {
        SAE_LOGD("Reusing %zu KV prefix tokens (total prompt=%zu)", commonPrefix, promptTokens.size());
    } else {
        commonPrefix = 0;
        llama_memory_clear(mem, false);
        g_cached_tokens.clear();
    }

    const auto tPromptStart = std::chrono::steady_clock::now();
    common_batch batch(g_context);
    const int promptEvalTokens = static_cast<int>(promptTokens.size() - commonPrefix);

    for (size_t i = commonPrefix; i < promptTokens.size(); i += static_cast<size_t>(g_n_batch)) {
        if (g_abort_generation.load(std::memory_order_relaxed)) {
            if (listenerCls) env->DeleteLocalRef(listenerCls);
            return make_string_array(env, {"OK", "aborted", std::to_string(promptTokens.size()), "0", "0", "0", ""});
        }
        const size_t chunk = std::min(static_cast<size_t>(g_n_batch), promptTokens.size() - i);
        batch.clear();
        for (size_t j = 0; j < chunk; ++j) {
            const bool wantLogits = (i + j == promptTokens.size() - 1);
            batch.add(promptTokens[i + j], static_cast<llama_pos>(i + j), 0, wantLogits);
        }
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            g_cached_tokens.clear();
            if (listenerCls) env->DeleteLocalRef(listenerCls);
            if (g_abort_generation.load(std::memory_order_relaxed)) {
                return make_string_array(env, {"OK", "aborted", std::to_string(promptTokens.size()), "0", "0", "0", ""});
            }
            return make_string_array(env, {"ERR", "error", std::to_string(promptTokens.size()), "0", "0", "0", "llama_process failed during prompt evaluation"});
        }
    }
    const auto tPromptEnd = std::chrono::steady_clock::now();
    const long promptMs = std::max(1L, static_cast<long>(
        std::chrono::duration_cast<std::chrono::milliseconds>(tPromptEnd - tPromptStart).count()));

    common_params_sampling sparams;
    sparams.temp = temp;
    sparams.top_p = topP;
    sparams.top_k = topK;
    sparams.min_p = minP;
    sparams.penalty_repeat = repeatPenalty;
    sparams.penalty_last_n = repeatLastN;
    common_sampler * sampler = common_sampler_init(g_model, sparams);
    if (!sampler) {
        if (listenerCls) env->DeleteLocalRef(listenerCls);
        return make_string_array(env, {"ERR", "error", std::to_string(promptTokens.size()), "0", std::to_string(promptMs), "0", "Failed to initialize sampler"});
    }

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    int generatedCount = 0;
    int pos = static_cast<int>(promptTokens.size());
    std::string utf8Pending;
    std::string generatedAll;
    std::string finishReason = "length";
    std::vector<llama_token> sessionTokens = promptTokens;

    const int maxAllowedGen = std::min(static_cast<int>(maxTokens), std::max(1, nCtx - pos - 2));
    const auto tGenStart = std::chrono::steady_clock::now();

    for (int step = 0; step < maxAllowedGen; ++step) {
        if (g_abort_generation.load(std::memory_order_relaxed)) {
            finishReason = "aborted";
            break;
        }

        const llama_token nextTok = common_sampler_sample(sampler, g_context, -1);
        common_sampler_accept(sampler, nextTok, true);

        if (llama_vocab_is_eog(vocab, nextTok)) {
            finishReason = "stop";
            break;
        }

        batch.clear();
        batch.add(nextTok, static_cast<llama_pos>(pos), 0, true);
        if (llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            finishReason = g_abort_generation.load(std::memory_order_relaxed) ? "aborted" : "error";
            break;
        }
        pos++;
        generatedCount++;
        sessionTokens.push_back(nextTok);

        std::string piece = common_token_to_piece(g_context, nextTok, false);
        utf8Pending += piece;
        if (is_valid_utf8(utf8Pending.c_str())) {
            generatedAll += utf8Pending;

            bool hitStop = false;
            for (const auto & stop : stopSeqs) {
                if (ends_with(generatedAll, stop)) {
                    hitStop = true;
                    break;
                }
            }
            if (!hitStop) {
                emit_token(utf8Pending);
            }
            utf8Pending.clear();
            if (hitStop) {
                finishReason = "stop";
                break;
            }
        }
    }

    if (!utf8Pending.empty() && is_valid_utf8(utf8Pending.c_str())) {
        emit_token(utf8Pending);
    }

    const auto tGenEnd = std::chrono::steady_clock::now();
    const long genMs = std::max(1L, static_cast<long>(
        std::chrono::duration_cast<std::chrono::milliseconds>(tGenEnd - tGenStart).count()));

    common_sampler_free(sampler);
    if (finishReason == "aborted" || finishReason == "error") {
        g_cached_tokens.clear();
    } else {
        g_cached_tokens = std::move(sessionTokens);
    }

    if (listenerCls) env->DeleteLocalRef(listenerCls);

    return make_string_array(env, {
        "OK",
        finishReason,
        std::to_string(promptEvalTokens),
        std::to_string(generatedCount),
        std::to_string(promptMs),
        std::to_string(genMs),
        ""
    });
}

JNIEXPORT jobjectArray JNICALL
Java_com_sae_llama_LlamaNative_nativeLoadEmbeddingModel(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring jPath,
        jint nCtx,
        jint nThreads,
        jint poolingType,
        jint loadMode) {
    const std::string path = jstring_to_std(env, jPath);
    return load_embedding_model_common(env, path, -1, nCtx, nThreads, poolingType, loadMode);
}

JNIEXPORT jobjectArray JNICALL
Java_com_sae_llama_LlamaNative_nativeLoadEmbeddingModelFd(
        JNIEnv * env,
        jobject /*thiz*/,
        jint fd,
        jstring jDisplayPath,
        jint nCtx,
        jint nThreads,
        jint poolingType,
        jint loadMode) {
    const std::string path = jstring_to_std(env, jDisplayPath);
    return load_embedding_model_common(env, path, static_cast<int>(fd), nCtx, nThreads, poolingType, loadMode);
}

JNIEXPORT jfloatArray JNICALL
Java_com_sae_llama_LlamaNative_nativeComputeEmbedding(
        JNIEnv * env,
        jobject /*thiz*/,
        jstring jText,
        jint normalizeMode) {
    std::lock_guard<std::mutex> lock(g_emb_mutex);
    if (!g_emb_model || !g_emb_context) {
        return nullptr;
    }

    const std::string text = jstring_to_std(env, jText);
    const auto tStart = std::chrono::steady_clock::now();

    auto tokens = common_tokenize(g_emb_context, text, true, true);
    const int nCtx = static_cast<int>(llama_n_ctx(g_emb_context));
    if (static_cast<int>(tokens.size()) > nCtx) {
        tokens.resize(static_cast<size_t>(nCtx));
    }
    if (tokens.empty()) {
        return nullptr;
    }

    llama_memory_clear(llama_get_memory(g_emb_context), true);

    common_batch batch(g_emb_context);
    for (size_t i = 0; i < tokens.size(); ++i) {
        batch.add(tokens[i], static_cast<llama_pos>(i), 0, true);
    }

    const bool encoderOnly = llama_model_has_encoder(g_emb_model) && !llama_model_has_decoder(g_emb_model);
    const enum llama_process_type procType = encoderOnly ? LLAMA_PROCESS_TYPE_ENCODE : LLAMA_PROCESS_TYPE_DECODE;
    if (llama_process(g_emb_context, procType, batch.get()) < 0) {
        SAE_LOGE("Embedding llama_process failed");
        return nullptr;
    }

    const enum llama_pooling_type pooling = llama_pooling_type(g_emb_context);
    const float * raw = nullptr;
    if (pooling == LLAMA_POOLING_TYPE_NONE) {
        raw = llama_get_embeddings_ith(g_emb_context, batch.size() - 1);
    } else {
        raw = llama_get_embeddings_seq(g_emb_context, 0);
    }
    if (!raw) {
        SAE_LOGE("llama_get_embeddings returned null (pooling=%d)", static_cast<int>(pooling));
        return nullptr;
    }

    const int32_t nEmbd = llama_model_n_embd_out(g_emb_model) > 0
        ? llama_model_n_embd_out(g_emb_model)
        : llama_model_n_embd(g_emb_model);

    std::vector<float> normalized(static_cast<size_t>(nEmbd), 0.0f);
    common_embd_normalize(raw, normalized.data(), nEmbd, normalizeMode);

    const auto tEnd = std::chrono::steady_clock::now();
    g_last_emb_tokens = static_cast<long>(tokens.size());
    g_last_emb_ms = std::max(1L, static_cast<long>(
        std::chrono::duration_cast<std::chrono::milliseconds>(tEnd - tStart).count()));

    jfloatArray outArr = env->NewFloatArray(nEmbd);
    env->SetFloatArrayRegion(outArr, 0, nEmbd, normalized.data());
    return outArr;
}

JNIEXPORT jlongArray JNICALL
Java_com_sae_llama_LlamaNative_nativeGetLastEmbeddingStats(JNIEnv * env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_emb_mutex);
    jlongArray arr = env->NewLongArray(2);
    jlong vals[2] = {g_last_emb_tokens, g_last_emb_ms};
    env->SetLongArrayRegion(arr, 0, 2, vals);
    return arr;
}

JNIEXPORT void JNICALL
Java_com_sae_llama_LlamaNative_nativeUnloadEmbeddingModel(JNIEnv * /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_emb_mutex);
    unload_embedding_model_locked();
}

JNIEXPORT void JNICALL
Java_com_sae_llama_LlamaNative_nativeShutdown(JNIEnv * /*env*/, jobject /*thiz*/) {
    {
        std::lock_guard<std::mutex> lock(g_chat_mutex);
        unload_chat_model_locked();
    }
    {
        std::lock_guard<std::mutex> lock(g_emb_mutex);
        unload_embedding_model_locked();
    }
    if (g_backend_initialized.exchange(false)) {
        llama_backend_free();
    }
}

} // extern "C"
