#include "format.h"
#include <jni.h>

namespace pebblelog {
namespace {

JavaVM* runtime = nullptr;
jclass bridge = nullptr;
jmethodID method = nullptr;

jbyteArray array(JNIEnv* env, const uint8_t* data, size_t n) {
    jbyteArray result = env->NewByteArray(static_cast<jsize>(n));
    if (result && data)
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte*>(data));
    return result;
}

format::ScanResult transform(bool encrypt, const uint8_t* file, size_t fileSize, const uint8_t* head,
                             size_t headSize, const uint8_t* input, size_t inputSize, uint8_t* out, size_t outSize) {
    using Result = format::ScanResult;
    JNIEnv* env = nullptr;
    const int state = runtime->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (state != JNI_OK && (state != JNI_EDETACHED || runtime->AttachCurrentThread(&env, nullptr) != JNI_OK))
        return Result::KeyUnavailable;
    Result result = Result::OutOfMemory;
    if (env->PushLocalFrame(4) == 0) {
        jbyteArray f = array(env, file, fileSize);
        jbyteArray h = f && !env->ExceptionCheck() ? array(env, head, headSize) : nullptr;
        jbyteArray i = h && !env->ExceptionCheck() ? array(env, input, inputSize) : nullptr;
        jbyteArray o = i && !env->ExceptionCheck() ? array(env, nullptr, outSize) : nullptr;
        if (o && !env->ExceptionCheck()) {
            const jint code = env->CallStaticIntMethod(bridge, method, static_cast<jboolean>(encrypt), f, h, i, o);
            switch (code) {
                case 0:
                    if (!env->ExceptionCheck())
                        env->GetByteArrayRegion(o, 0, static_cast<jsize>(outSize), reinterpret_cast<jbyte*>(out));
                    result = env->ExceptionCheck() ? Result::KeyUnavailable : Result::Complete;
                    break;
                case 1: result = Result::KeyMissing; break;
                case 2: result = Result::KeyRejected; break;
                case 4: result = Result::AuthenticationFailed; break;
                default: result = Result::KeyUnavailable; break;
            }
        }
        env->PopLocalFrame(nullptr);
    }
    if (env->ExceptionCheck()) { env->ExceptionClear(); result = Result::KeyUnavailable; }
    if (state == JNI_EDETACHED) runtime->DetachCurrentThread();
    return result;
}
}  // namespace

bool registerCrypto(JavaVM* vm, JNIEnv* env) {
    jclass local = env->FindClass("dev/pebblelog/internal/FrameCrypto");
    if (!local) return false;
    method = env->GetStaticMethodID(local, "transform", "(Z[B[B[B[B)I");
    if (method) bridge = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (!bridge) return false;
    runtime = vm;
    format::installTransform(transform);
    return true;
}
}  // namespace pebblelog
