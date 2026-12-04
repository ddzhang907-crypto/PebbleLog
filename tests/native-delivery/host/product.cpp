#define PEBBLELOG_INCLUDE_LOCATION
#include <pebblelog/log.h>
#include <jni.h>
#include <string>

extern "C" int exercise_c(const char* tag);

extern "C" JNIEXPORT jint JNICALL
Java_dev_pebblelog_delivery_DeliveryRunner_status(JNIEnv*, jclass) {
    return pb_log_write(PB_LOG_INFO, "status", "probe");
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_pebblelog_delivery_DeliveryRunner_produce(JNIEnv* env, jclass, jstring label) {
    const char* value = env->GetStringUTFChars(label, nullptr);
    if (!value) return PB_LOG_UNAVAILABLE;
    std::string tag(value);
    env->ReleaseStringUTFChars(label, value);
    const int c = exercise_c(tag.c_str());
    if (c != PB_LOG_ACCEPTED) return c;
    return PB_LOGW(tag.c_str(), "cpp");
}
