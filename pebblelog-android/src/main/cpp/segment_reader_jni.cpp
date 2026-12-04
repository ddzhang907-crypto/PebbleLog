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
bool snapshotVisit(void* context, const char* dir, const char* name, int fd, size_t length) {
    auto& v = *static_cast<Visitor*>(context);
    JNIEnv* env = v.env;
    jstring directory = env->NewStringUTF(dir);
    jstring filename = directory ? env->NewStringUTF(name) : nullptr;
    return filename && env->CallBooleanMethod(v.java, v.method, directory, filename, fd,
                                               static_cast<jlong>(length)) && !env->ExceptionCheck();
}

jmethodID member(JNIEnv* env, jobject object, const char* name, const char* signature) {
    jclass type = env->GetObjectClass(object);
    if (!type) return nullptr;
    jmethodID method = env->GetMethodID(type, name, signature);
    env->DeleteLocalRef(type);
    return method;
}
}  // namespace

jboolean snapshotStorage(JNIEnv* env, jclass, jobject collector) {
    if (!collector) return false;
    Visitor v{env, collector, member(env, collector, "onSnapshot", "(Ljava/lang/String;Ljava/lang/String;IJ)Z")};
    return v.method && visitEngineSnapshot(snapshotVisit, &v);
}

jstring inspectSegment(JNIEnv* env, jclass, jstring path, jint fd, jlong limit, jstring stem,
                       jstring process, jobject visitor, jlongArray range) {
    char nativePath[PATH_MAX], nativeStem[PATH_MAX], nativeProc[PATH_MAX];
    if (!visitor || !range || env->GetArrayLength(range) != 2 ||
        !readPath(env, stem, nativeStem) || !readPath(env, process, nativeProc) ||
        (fd < 0 && !readPath(env, path, nativePath))) return env->NewStringUTF("invalid_argument");
    Visitor v{env, visitor, member(env, visitor, "onRecord", "(JJJIIIII[B[B)Z")};
    if (!v.method) return nullptr;
    ReadRange details;
    const char* result = fd < 0 ? readSealedSegment(nativePath, visit, &v, &details, nativeStem, nativeProc) :
        readSegmentRange(fd, limit, visit, &v, details, nativeStem, nativeProc);
    if (env->ExceptionCheck()) return nullptr;
    const jlong values[2]{details.length, details.verified};
    env->SetLongArrayRegion(range, 0, 2, values);
    return env->ExceptionCheck() ? nullptr : env->NewStringUTF(result);
}

jstring readSegment(JNIEnv* env, jclass, jstring path, jobject visitor) {
    char nativePath[PATH_MAX];
    if (!visitor || !readPath(env, path, nativePath)) return env->NewStringUTF("invalid_argument");
    jmethodID method = member(env, visitor, "onRecord", "(JJJIIIII[B[B)Z");
    if (!method) return nullptr;
    Visitor v{env, visitor, method};
    const char* result = readSealedSegment(nativePath, visit, &v);
    return env->ExceptionCheck() ? nullptr : env->NewStringUTF(result);
}
}  // namespace pebblelog
