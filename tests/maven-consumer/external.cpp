#include <jni.h>
#include <pebblelog/log.h>

extern "C" JNIEXPORT jint JNICALL
Java_dev_pebblelog_external_Consumer_writeNative(JNIEnv*, jclass) {
    return pb_log_write(PB_LOG_INFO, "External", "native");
}
