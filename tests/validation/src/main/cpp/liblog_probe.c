#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <string.h>

static __android_logger_function platform;
static int hits;
static void other_logger(const struct __android_log_message* msg) {
    if (msg->tag && strcmp(msg->tag, "PebbleHook") == 0) __atomic_fetch_add(&hits, 1, __ATOMIC_RELAXED);
    platform(msg);
}

JNIEXPORT jboolean JNICALL Java_dev_pebblelog_validation_crypto_LiblogProbe_takeLogger(JNIEnv* env, jclass type) {
    void* lib = dlopen("liblog.so", RTLD_NOW);
    if (!lib) return JNI_FALSE;
    void (*set)(__android_logger_function) = dlsym(lib, "__android_log_set_logger");
    platform = dlsym(lib, "__android_log_logd_logger");
    if (!set || !platform) return JNI_FALSE;
    set(other_logger);
    return JNI_TRUE;
}
JNIEXPORT jint JNICALL Java_dev_pebblelog_validation_crypto_LiblogProbe_received(JNIEnv* env, jclass type) {
    return __atomic_load_n(&hits, __ATOMIC_RELAXED);
}

JNIEXPORT jint JNICALL Java_dev_pebblelog_validation_crypto_LiblogProbe_emit(
        JNIEnv* env, jclass type, jstring marker, jboolean sdk) {
    const char* text = (*env)->GetStringUTFChars(env, marker, NULL);
    if (!text) return -9;
    int result = -8;
    if (sdk) {
        void* lib = dlopen("libpebblelog.so", RTLD_NOW);
        if (lib) {
            int (*write)(int, const char*, const char*) = dlsym(lib, "pb_log_write");
            if (write) result = write(ANDROID_LOG_INFO, "PebbleHook", text);
            dlclose(lib);
        }
    } else {
        result = __android_log_write(ANDROID_LOG_INFO, "PebbleHook", text);
    }
    (*env)->ReleaseStringUTFChars(env, marker, text);
    return result;
}
