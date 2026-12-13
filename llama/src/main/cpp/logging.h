#pragma once

#include <android/log.h>
#include "ggml.h"

#ifndef SAE_LOG_TAG
#define SAE_LOG_TAG "SaeLlama"
#endif

#ifndef SAE_LOG_MIN_LEVEL
#if defined(NDEBUG)
#define SAE_LOG_MIN_LEVEL ANDROID_LOG_INFO
#else
#define SAE_LOG_MIN_LEVEL ANDROID_LOG_DEBUG
#endif
#endif

static inline int sae_should_log(int prio) {
    return prio >= SAE_LOG_MIN_LEVEL;
}

#define SAE_LOGD(...) do { if (sae_should_log(ANDROID_LOG_DEBUG)) __android_log_print(ANDROID_LOG_DEBUG, SAE_LOG_TAG, __VA_ARGS__); } while (0)
#define SAE_LOGI(...) do { if (sae_should_log(ANDROID_LOG_INFO))  __android_log_print(ANDROID_LOG_INFO,  SAE_LOG_TAG, __VA_ARGS__); } while (0)
#define SAE_LOGW(...) do { if (sae_should_log(ANDROID_LOG_WARN))  __android_log_print(ANDROID_LOG_WARN,  SAE_LOG_TAG, __VA_ARGS__); } while (0)
#define SAE_LOGE(...) do { if (sae_should_log(ANDROID_LOG_ERROR)) __android_log_print(ANDROID_LOG_ERROR, SAE_LOG_TAG, __VA_ARGS__); } while (0)

static inline int sae_log_prio_from_ggml(enum ggml_log_level level) {
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: return ANDROID_LOG_ERROR;
        case GGML_LOG_LEVEL_WARN:  return ANDROID_LOG_WARN;
        case GGML_LOG_LEVEL_INFO:  return ANDROID_LOG_INFO;
        case GGML_LOG_LEVEL_DEBUG: return ANDROID_LOG_DEBUG;
        default:                   return ANDROID_LOG_DEFAULT;
    }
}

static inline void sae_android_log_callback(enum ggml_log_level level, const char * text, void * /*user*/) {
    const int prio = sae_log_prio_from_ggml(level);
    if (!sae_should_log(prio)) return;
    __android_log_write(prio, SAE_LOG_TAG, text);
}
