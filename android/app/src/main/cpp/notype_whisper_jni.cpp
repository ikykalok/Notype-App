#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <algorithm>
#include "whisper.h"
#include "ggml.h"

#define TAG "NotypeWhisperJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeInitContext(
        JNIEnv *env, jobject /*thiz*/, jstring modelPath) {
    if (!modelPath) return 0;
    const char *pathChars = env->GetStringUTFChars(modelPath, nullptr);
    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.flash_attn = true;
    struct whisper_context *ctx = whisper_init_from_file_with_params(pathChars, cparams);
    env->ReleaseStringUTFChars(modelPath, pathChars);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeFreeContext(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    if (ctx) {
        whisper_free(ctx);
    }
}

JNIEXPORT jstring JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeDetectLanguage(
        JNIEnv *env, jobject /*thiz*/, jlong contextPtr, jint numThreads, jfloatArray audioData) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    if (!ctx || !audioData) return env->NewStringUTF("");
    jsize nSamples = env->GetArrayLength(audioData);
    jfloat *samples = env->GetFloatArrayElements(audioData, nullptr);
    int melRc = whisper_pcm_to_mel(ctx, samples, nSamples, std::max(1, static_cast<int>(numThreads)));
    env->ReleaseFloatArrayElements(audioData, samples, JNI_ABORT);
    if (melRc != 0) return env->NewStringUTF("");

    int maxLangId = whisper_lang_max_id();
    std::vector<float> probs(maxLangId + 1, 0.0f);
    int langId = whisper_lang_auto_detect(ctx, 0, std::max(1, static_cast<int>(numThreads)), probs.data());
    if (langId < 0 || langId > maxLangId) return env->NewStringUTF("");
    const char *langStr = whisper_lang_str(langId);
    std::string out = (langStr ? std::string(langStr) : "") + ":" + std::to_string(probs[langId]);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jint JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeFullTranscribe(
        JNIEnv *env, jobject /*thiz*/, jlong contextPtr, jint numThreads, jfloatArray audioData,
        jstring languageStr, jstring initialPromptStr, jboolean translate, jboolean tdrzEnable,
        jboolean tokenTimestamps, jboolean vadEnable, jstring vadModelPathStr,
        jfloat vadThreshold, jint vadMinSpeechMs, jint vadMinSilenceMs,
        jfloat vadMaxSpeechS, jint vadSpeechPadMs) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    if (!ctx || !audioData) return -1;

    jfloat *samples = env->GetFloatArrayElements(audioData, nullptr);
    jsize nSamples = env->GetArrayLength(audioData);

    const char *langChars = languageStr ? env->GetStringUTFChars(languageStr, nullptr) : nullptr;
    const char *promptChars = initialPromptStr ? env->GetStringUTFChars(initialPromptStr, nullptr) : nullptr;
    const char *vadPathChars = vadModelPathStr ? env->GetStringUTFChars(vadModelPathStr, nullptr) : nullptr;

    struct whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = std::max(1, static_cast<int>(numThreads));
    params.greedy.best_of = 1;
    params.translate = (translate == JNI_TRUE);
    params.tdrz_enable = (tdrzEnable == JNI_TRUE);
    params.token_timestamps = (tokenTimestamps == JNI_TRUE);
    params.no_timestamps = (tokenTimestamps == JNI_FALSE);
    // Avoid stale hallucination carry-over on short single-utterance dictations (< 20s)
    params.no_context = (nSamples < 16000 * 20);
    params.single_segment = false;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;
    params.print_timestamps = false;
    params.suppress_blank = true;
    params.suppress_nst = true;
    params.temperature = 0.0f;
    params.temperature_inc = 0.2f;
    params.entropy_thold = 2.4f;
    params.logprob_thold = -1.0f;
    params.no_speech_thold = 0.6f;

    if (promptChars && promptChars[0] != '\0') {
        params.initial_prompt = promptChars;
    }

    if (langChars && langChars[0] != '\0') {
        params.language = langChars;
        params.detect_language = false;
    } else {
        params.language = "auto";
    }

    if (vadEnable == JNI_TRUE && vadPathChars && vadPathChars[0] != '\0') {
        params.vad = true;
        params.vad_model_path = vadPathChars;
        params.vad_params = whisper_vad_default_params();
        params.vad_params.threshold = vadThreshold;
        params.vad_params.min_speech_duration_ms = vadMinSpeechMs;
        params.vad_params.min_silence_duration_ms = vadMinSilenceMs;
        params.vad_params.max_speech_duration_s = vadMaxSpeechS;
        params.vad_params.speech_pad_ms = vadSpeechPadMs;
    }

    whisper_reset_timings(ctx);
    int rc = whisper_full(ctx, params, samples, nSamples);

    if (langChars) env->ReleaseStringUTFChars(languageStr, langChars);
    if (promptChars) env->ReleaseStringUTFChars(initialPromptStr, promptChars);
    if (vadPathChars) env->ReleaseStringUTFChars(vadModelPathStr, vadPathChars);
    env->ReleaseFloatArrayElements(audioData, samples, JNI_ABORT);
    return rc;
}

JNIEXPORT jint JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetSegmentCount(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_n_segments(ctx) : 0;
}

JNIEXPORT jstring JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetSegmentText(
        JNIEnv *env, jobject /*thiz*/, jlong contextPtr, jint index) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    const char *txt = ctx ? whisper_full_get_segment_text(ctx, index) : "";
    return env->NewStringUTF(txt ? txt : "");
}

JNIEXPORT jlong JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetSegmentT0(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint index) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_get_segment_t0(ctx, index) : 0;
}

JNIEXPORT jlong JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetSegmentT1(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint index) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_get_segment_t1(ctx, index) : 0;
}

JNIEXPORT jboolean JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetSegmentSpeakerTurnNext(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint index) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return (ctx && whisper_full_get_segment_speaker_turn_next(ctx, index)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jfloat JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetSegmentNoSpeechProb(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint index) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_get_segment_no_speech_prob(ctx, index) : 0.0f;
}

JNIEXPORT jint JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetTokenCount(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint segIndex) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_n_tokens(ctx, segIndex) : 0;
}

JNIEXPORT jstring JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetTokenText(
        JNIEnv *env, jobject /*thiz*/, jlong contextPtr, jint segIndex, jint tokIndex) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    const char *txt = ctx ? whisper_full_get_token_text(ctx, segIndex, tokIndex) : "";
    return env->NewStringUTF(txt ? txt : "");
}

JNIEXPORT jfloat JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetTokenProb(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint segIndex, jint tokIndex) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_get_token_p(ctx, segIndex, tokIndex) : 1.0f;
}

JNIEXPORT jlong JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetTokenT0(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint segIndex, jint tokIndex) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_get_token_t0(ctx, segIndex, tokIndex) : 0;
}

JNIEXPORT jlong JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetTokenT1(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong contextPtr, jint segIndex, jint tokIndex) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    return ctx ? whisper_full_get_token_t1(ctx, segIndex, tokIndex) : 0;
}

JNIEXPORT jstring JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeGetDetectedLanguage(
        JNIEnv *env, jobject /*thiz*/, jlong contextPtr) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(contextPtr);
    if (!ctx) return env->NewStringUTF("");
    int id = whisper_full_lang_id(ctx);
    const char *lang = id >= 0 ? whisper_lang_str(id) : nullptr;
    return env->NewStringUTF(lang ? lang : "");
}

JNIEXPORT jstring JNICALL
Java_com_ikykalok_notype_offline_WhisperCppLib_nativeSystemInfo(
        JNIEnv *env, jobject /*thiz*/) {
    const char *info = whisper_print_system_info();
    return env->NewStringUTF(info ? info : "");
}

} // extern "C"
