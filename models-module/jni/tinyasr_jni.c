#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include "tinyasr.h"

#define LOG_TAG "GBHW_TinyASR_JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

JNIEXPORT jlong JNICALL
Java_com_tech_gbhw_models_TinyAsrNative_nativeLoadFile(
        JNIEnv *env, jclass clazz, jstring asrPath, jstring vadPath, jint threads) {
    const char *asr = (*env)->GetStringUTFChars(env, asrPath, NULL);
    const char *vad = (*env)->GetStringUTFChars(env, vadPath, NULL);
    char err[512] = {0};

    tinyasr_models *m = tinyasr_load_file(asr, vad, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, asrPath, asr);
    (*env)->ReleaseStringUTFChars(env, vadPath, vad);

    if (!m) {
        LOGE("tinyasr_load_file failed: %s", err);
        return 0;
    }
    if (threads > 1) {
        tinyasr_set_threads(m, (uint32_t)threads);
    }
    LOGI("tinyasr_load_file OK, version=%u, chunk_ms=%u", tinyasr_version(), tinyasr_chunk_ms(m));
    return (jlong)(intptr_t)m;
}

JNIEXPORT void JNICALL
Java_com_tech_gbhw_models_TinyAsrNative_nativeFreeModels(JNIEnv *env, jclass clazz, jlong ptr) {
    if (ptr != 0) {
        tinyasr_free((tinyasr_models *)(intptr_t)ptr);
    }
}

JNIEXPORT jlong JNICALL
Java_com_tech_gbhw_models_TinyAsrNative_nativeSessionNew(
        JNIEnv *env, jclass clazz, jlong modelsPtr, jstring lang) {
    if (modelsPtr == 0) return 0;
    const char *langStr = (*env)->GetStringUTFChars(env, lang, NULL);
    char err[512] = {0};
    tinyasr_session *s = tinyasr_session_new(
            (const tinyasr_models *)(intptr_t)modelsPtr, langStr, NULL, 0, 0, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, lang, langStr);
    if (!s) {
        LOGE("tinyasr_session_new failed: %s", err);
        return 0;
    }
    return (jlong)(intptr_t)s;
}

JNIEXPORT jlong JNICALL
Java_com_tech_gbhw_models_TinyAsrNative_nativeSessionNewEx(
        JNIEnv *env, jclass clazz, jlong modelsPtr, jstring lang, jint beam, jint lowCpu) {
    if (modelsPtr == 0) return 0;
    const char *langStr = (*env)->GetStringUTFChars(env, lang, NULL);
    char err[512] = {0};
    tinyasr_session *s = tinyasr_session_new(
            (const tinyasr_models *)(intptr_t)modelsPtr, langStr, NULL, (uint32_t)beam, (int)lowCpu, err, sizeof(err));
    (*env)->ReleaseStringUTFChars(env, lang, langStr);
    if (!s) {
        LOGE("tinyasr_session_newEx failed: %s", err);
        return 0;
    }
    return (jlong)(intptr_t)s;
}

JNIEXPORT jstring JNICALL
Java_com_tech_gbhw_models_TinyAsrNative_nativeSessionPush(
        JNIEnv *env, jclass clazz, jlong sessionPtr, jfloatArray pcm, jint count) {
    if (sessionPtr == 0 || pcm == NULL || count <= 0) return NULL;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!samples) return NULL;
    const char *json = tinyasr_session_push((tinyasr_session *)(intptr_t)sessionPtr, samples, (size_t)count);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    if (!json) return NULL;
    return (*env)->NewStringUTF(env, json);
}

JNIEXPORT jstring JNICALL
Java_com_tech_gbhw_models_TinyAsrNative_nativeSessionFinish(
        JNIEnv *env, jclass clazz, jlong sessionPtr) {
    if (sessionPtr == 0) return NULL;
    const char *json = tinyasr_session_finish((tinyasr_session *)(intptr_t)sessionPtr);
    if (!json) return NULL;
    return (*env)->NewStringUTF(env, json);
}

JNIEXPORT void JNICALL
Java_com_tech_gbhw_models_TinyAsrNative_nativeSessionFree(JNIEnv *env, jclass clazz, jlong sessionPtr) {
    if (sessionPtr != 0) {
        tinyasr_session_free((tinyasr_session *)(intptr_t)sessionPtr);
    }
}
