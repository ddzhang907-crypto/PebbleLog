#include <jni.h>
#include <string>
#ifdef DELIVERY_CONSUMER
extern "C" size_t call_candidate(const char*, size_t);
#endif

extern "C" JNIEXPORT jint JNICALL
Java_dev_pebblelog_delivery_DeliveryRunner_evaluate(JNIEnv* env, jclass, jstring message) {
    const char* input = env->GetStringUTFChars(message, nullptr);
    if (!input) return -1;
    std::string owned(input);
    env->ReleaseStringUTFChars(message, input);
#ifdef DELIVERY_CONSUMER
    return static_cast<jint>(call_candidate(owned.data(), owned.size()));
#else
    return static_cast<jint>(owned.find_last_of('!') + 1);
#endif
}
