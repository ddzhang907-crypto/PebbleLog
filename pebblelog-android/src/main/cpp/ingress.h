#pragma once

#include "write_result.h"
#include <jni.h>
#include <limits.h>
#include <stdint.h>
#include <stdlib.h>

namespace pebblelog {

struct Utf8Text {
    uint8_t* data = nullptr;
    size_t size = 0;
    bool replaced = false;
    bool truncated = false;

    Utf8Text() = default;
    ~Utf8Text() { free(data); }
    Utf8Text(const Utf8Text&) = delete;
    Utf8Text& operator=(const Utf8Text&) = delete;
};

bool encodeUtf8(JNIEnv* env, jstring input, size_t limit, Utf8Text& output);

template <size_t N>
bool registerMethods(JNIEnv* env, const char* name, const JNINativeMethod (&methods)[N]) {
    jclass type = env->FindClass(name);
    if (type == nullptr) return false;
    const jint result = env->RegisterNatives(type, methods, static_cast<jint>(N));
    env->DeleteLocalRef(type);
    return result == JNI_OK;
}

bool registerCrypto(JavaVM* vm, JNIEnv* env);
bool registerSmoke(JNIEnv* env);
jboolean configure(JNIEnv* env, jclass, jintArray settings, jobjectArray names, jintArray levels);
bool readPath(JNIEnv* env, jstring input, char (&result)[PATH_MAX]);
jstring copyEncrypted(JNIEnv* env, jclass, jstring path, jstring stem, jstring process, jint target);
jstring readSegment(JNIEnv* env, jclass, jstring path, jobject visitor);
void expireStorageCache(JNIEnv*, jclass, jstring root, jstring cache);
jboolean setStorageLimits(JNIEnv*, jclass, jstring root, jlongArray limits);
jint reserveStorage(JNIEnv*, jclass, jstring root, jstring cache, jint kind, jlong growth);
jlongArray storageUsage(JNIEnv*, jclass, jstring root, jstring cache);
jint lockStorage(JNIEnv* env, jclass, jstring directory, jint kind);
jboolean snapshotStorage(JNIEnv* env, jclass, jobject collector);
jstring inspectSegment(JNIEnv* env, jclass, jstring path, jint fd, jlong limit, jstring stem,
                       jstring process, jobject visitor, jlongArray range);

#ifdef PEBBLELOG_CONTRACT_TEST
bool registerCapture(JNIEnv* env);
jint capture(jint priority, jint source, Utf8Text& tag, Utf8Text& message);
#endif

}  // namespace pebblelog
