/* JNI shim for Telegram's tinyasr, for Whisper+ (com.murrscribe.asr.TinyAsr).
 *
 * Adapted from Telegram-Android's TMessagesProj/jni/tinyasr_jni.c (GPLv3),
 * trimmed to what this app needs: load/free models (reading the .tzf pack
 * and silero_vad.onnx from disk), list languages, and the whole-recording
 * "file" API. Core pinning mirrors Telegram: big cores only, <= 4 threads.
 *
 * Built together with tinyasr's Rust staticlib into libtinyasr.so, e.g.:
 *   cargo build --release --target aarch64-linux-android --features c-api
 *   aarch64-linux-android21-clang -O2 -fPIC -shared tinyasr_jni.c \
 *       -I <tinyasr>/include <tinyasr>/target/.../libtinyasr.a \
 *       -lm -ldl -llog -o jniLibs/arm64-v8a/libtinyasr.so
 */
#define _GNU_SOURCE
#include <jni.h>
#include <android/log.h>
#include <pthread.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include "tinyasr.h"

#define TAG "WhisperTinyAsr"

static uint8_t *read_file(JNIEnv *env, jstring path, size_t *len) {
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    FILE *f = p != NULL ? fopen(p, "rb") : NULL;
    if (p != NULL) (*env)->ReleaseStringUTFChars(env, path, p);
    if (f == NULL) {
        *len = 0;
        return NULL;
    }
    fseek(f, 0, SEEK_END);
    const long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    uint8_t *buf = n > 0 ? (uint8_t *) malloc((size_t) n) : NULL;
    if (buf != NULL && fread(buf, 1, (size_t) n, f) != (size_t) n) {
        free(buf);
        buf = NULL;
    }
    fclose(f);
    *len = buf != NULL ? (size_t) n : 0;
    return buf;
}

#define MAX_THREADS 4

static cpu_set_t pin_set;
static int pin_cores, all_cores = 0, threads = 1;

/* Once: the cores tinyasr runs on and how many threads it splits its steps
 * over: big cores only, at most MAX_THREADS. Steps wait for their slowest
 * task, so the biggest cluster alone when it has 2+ cores (capacity within
 * 90% of the biggest, e.g. Snapdragon 8 Elite's 2 prime cores); a single
 * prime core (1+3+4) takes the performance cores too (within 60%). */
static void read_cores(void) {
    int cap[CPU_SETSIZE], n = 0, max = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    all_cores = n;
    if (max <= 0) {
        /* No cpu_capacity (emulators, old kernels): don't pin, use online cores. */
        long online = sysconf(_SC_NPROCESSORS_ONLN);
        if (online > 1) threads = online < MAX_THREADS ? (int) online : MAX_THREADS;
        return;
    }
    int big = 0;
    for (int i = 0; i < n; i++) {
        if (cap[i] * 10 >= max * 9) big++;
    }
    const int pct = big >= 2 ? 9 : 6;
    CPU_ZERO(&pin_set);
    pin_cores = 0;
    for (int i = 0; i < n; i++) {
        if (cap[i] * 10 >= max * pct) {
            CPU_SET(i, &pin_set);
            pin_cores++;
        }
    }
    threads = pin_cores;
    if (threads > MAX_THREADS) threads = MAX_THREADS;
    if (threads < 1) threads = 1;
}

static void pin_to_big_cores(void) {
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, read_cores);
    if (pin_cores > 0 && pin_cores < all_cores) {
        sched_setaffinity(0, sizeof(pin_set), &pin_set);
    }
}

JNIEXPORT jint JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeVersion(JNIEnv *env, jclass clazz) {
    (void) env; (void) clazz;
    return (jint) tinyasr_version();
}

JNIEXPORT jlong JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeLoad(JNIEnv *env, jclass clazz, jstring asrPath, jstring vadPath) {
    (void) clazz;
    size_t asr_len = 0, vad_len = 0;
    uint8_t *asr = read_file(env, asrPath, &asr_len);
    uint8_t *vad = read_file(env, vadPath, &vad_len);
    tinyasr_models *m = NULL;
    char err[256] = {0};
    if (asr != NULL && vad != NULL) {
        m = tinyasr_load(asr, asr_len, vad, vad_len, err, sizeof(err));
        if (m == NULL) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "tinyasr_load: %s", err);
        } else {
            pin_to_big_cores();
            /* Before any session/file of m runs; extra threads inherit this
             * thread's affinity, and nativeFileNew pins again per call. */
            tinyasr_set_threads(m, (uint32_t) threads);
            __android_log_print(ANDROID_LOG_DEBUG, TAG, "tinyasr: %d thread(s), pinned to %d of %d cores",
                                threads, pin_cores, all_cores);
        }
    } else {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "could not read model files: asr=%p vad=%p", (void *) asr, (void *) vad);
    }
    free(asr); /* copied by the library */
    free(vad);
    return (jlong) (intptr_t) m;
}

JNIEXPORT void JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeFree(JNIEnv *env, jclass clazz, jlong models) {
    (void) env; (void) clazz;
    tinyasr_free((tinyasr_models *) (intptr_t) models);
}

JNIEXPORT jobjectArray JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeLangs(JNIEnv *env, jclass clazz, jlong models) {
    (void) clazz;
    const tinyasr_models *m = (const tinyasr_models *) (intptr_t) models;
    const uint32_t n = tinyasr_lang_count(m);
    jobjectArray out = (*env)->NewObjectArray(env, (jsize) n, (*env)->FindClass(env, "java/lang/String"), NULL);
    if (out == NULL) return NULL;
    for (uint32_t i = 0; i < n; i++) {
        const char *code = tinyasr_lang(m, i);
        if (code == NULL) continue;
        jstring s = (*env)->NewStringUTF(env, code);
        (*env)->SetObjectArrayElement(env, out, (jsize) i, s);
        (*env)->DeleteLocalRef(env, s);
    }
    return out;
}

JNIEXPORT jlong JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeFileNew(JNIEnv *env, jclass clazz, jlong models,
                                               jfloatArray pcm, jstring langs, jint beam) {
    (void) clazz;
    const jsize n = (*env)->GetArrayLength(env, pcm);
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (samples == NULL) return 0;
    const char *l = langs != NULL ? (*env)->GetStringUTFChars(env, langs, NULL) : NULL;
    pin_to_big_cores(); /* inference bursts look "light" to the scheduler; keep this thread on big cores */
    tinyasr_file *f = tinyasr_file_new((const tinyasr_models *) (intptr_t) models,
                                       samples, (size_t) n, l, (uint32_t) beam);
    if (l != NULL) (*env)->ReleaseStringUTFChars(env, langs, l);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    return (jlong) (intptr_t) f;
}

JNIEXPORT jstring JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeFileNext(JNIEnv *env, jclass clazz, jlong file) {
    (void) clazz;
    const char *words = tinyasr_file_next((tinyasr_file *) (intptr_t) file);
    return words != NULL ? (*env)->NewStringUTF(env, words) : NULL;
}

JNIEXPORT jstring JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeFileLang(JNIEnv *env, jclass clazz, jlong file) {
    (void) clazz;
    const char *lang = tinyasr_file_lang((const tinyasr_file *) (intptr_t) file);
    return lang != NULL ? (*env)->NewStringUTF(env, lang) : NULL;
}

JNIEXPORT void JNICALL
Java_com_murrscribe_asr_TinyAsr_nativeFileFree(JNIEnv *env, jclass clazz, jlong file) {
    (void) env; (void) clazz;
    tinyasr_file_free((tinyasr_file *) (intptr_t) file);
}
