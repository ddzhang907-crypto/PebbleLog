#include "ingress.h"
#include <unistd.h>

namespace pebblelog {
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

bool registerSmoke(JNIEnv* env) {
    return registerMethods(env, "dev/pebblelog/internal/NativeSmoke", methods);
}

}  // namespace pebblelog
