#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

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
