#include "ingress.h"
#include "segment_store.h"
#include <limits.h>
#include <string.h>

namespace pebblelog {

bool readPath(JNIEnv* env, jstring input, char (&result)[PATH_MAX]) {
    if (!input) return false;
    Utf8Text text;
    if (!encodeUtf8(env, input, PATH_MAX - 1, text) || text.replaced || text.truncated ||
        !text.size || memchr(text.data, 0, text.size)) return false;
    memcpy(result, text.data, text.size);
    result[text.size] = 0;
    return true;
}

namespace {
struct Visitor {
    JNIEnv* env;
    jobject java;
    jmethodID method;
};

bool visit(void* context, const RecordView& r) {
    auto& v = *static_cast<Visitor*>(context);
    JNIEnv* env = v.env;
    if (env->PushLocalFrame(2) < 0) return false;
    jbyteArray tag = env->NewByteArray(static_cast<jsize>(r.tagSize));
    jbyteArray message = tag ? env->NewByteArray(static_cast<jsize>(r.messageSize)) : nullptr;
    jboolean ok = JNI_FALSE;
    if (tag && message) {
        env->SetByteArrayRegion(tag, 0, static_cast<jsize>(r.tagSize), reinterpret_cast<const jbyte*>(r.tag));
        if (!env->ExceptionCheck() && r.messageSize) env->SetByteArrayRegion(message, 0,
            static_cast<jsize>(r.messageSize), reinterpret_cast<const jbyte*>(r.message));
        if (!env->ExceptionCheck()) ok = env->CallBooleanMethod(v.java, v.method,
            static_cast<jlong>(r.sequence), static_cast<jlong>(r.wallMillis), static_cast<jlong>(r.elapsedNanos),
            r.pid, r.tid, static_cast<jint>(r.priority), static_cast<jint>(r.source), static_cast<jint>(r.flags), tag, message);
    }
    env->PopLocalFrame(nullptr);
    return ok && !env->ExceptionCheck();
}
}  // namespace

jstring readSegment(JNIEnv* env, jclass, jstring path, jobject visitor) {
    char nativePath[PATH_MAX];
    if (!visitor || !readPath(env, path, nativePath)) return env->NewStringUTF("invalid_argument");
    jclass type = env->GetObjectClass(visitor);
    if (!type) return nullptr;
    jmethodID method = env->GetMethodID(type, "onRecord", "(JJJIIIII[B[B)Z");
    env->DeleteLocalRef(type);
    if (!method) return nullptr;
    Visitor v{env, visitor, method};
    const char* result = readSealedSegment(nativePath, visit, &v);
    return env->ExceptionCheck() ? nullptr : env->NewStringUTF(result);
}
}  // namespace pebblelog
