#include <jni.h>
#include <unistd.h>

namespace {

jstring buildInfo(JNIEnv* env, jclass) {
    return env->NewStringUTF("C++17/" PEBBLELOG_ABI);
}

jlong pageSize(JNIEnv*, jclass) {
    return static_cast<jlong>(sysconf(_SC_PAGESIZE));
}

jlong subtract(JNIEnv*, jclass, jint left, jint right) {
    return static_cast<jlong>(left) - static_cast<jlong>(right);
}

const JNINativeMethod methods[] = {
    {"buildInfo", "()Ljava/lang/String;", reinterpret_cast<void*>(buildInfo)},
    {"pageSize", "()J", reinterpret_cast<void*>(pageSize)},
    {"subtract", "(II)J", reinterpret_cast<void*>(subtract)},
};

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    jclass smoke = env->FindClass("dev/pebblelog/internal/NativeSmoke");
    if (smoke == nullptr) {
        return JNI_ERR;
    }
    const jint count = static_cast<jint>(sizeof(methods) / sizeof(methods[0]));
    const jint result = env->RegisterNatives(smoke, methods, count);
    env->DeleteLocalRef(smoke);
    return result == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}
