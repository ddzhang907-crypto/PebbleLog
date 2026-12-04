#include "ingress.h"

namespace pebblelog {
namespace {

constexpr uint32_t kMaxMessageBytes = 256 * 1024;
uint32_t messageLimit = 0;

jint initialize(JNIEnv* env, jclass, jbyteArray config) {
    constexpr jint engineNotReady = 1, invalidConfig = 2;
    if (config == nullptr || env->GetArrayLength(config) != 4) return invalidConfig;
    jbyte bytes[4];
    env->GetByteArrayRegion(config, 0, 4, bytes);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return invalidConfig;
    }
    uint32_t limit = 0;
    for (unsigned i = 0; i < sizeof(bytes); ++i) {
        limit |= static_cast<uint32_t>(static_cast<uint8_t>(bytes[i])) << (8 * i);
    }
    if (limit != kMaxMessageBytes) return invalidConfig;
    __atomic_store_n(&messageLimit, limit, __ATOMIC_RELEASE);
    // The bridge is configured. READY requires a running Writer and usable storage.
    return engineNotReady;
}

using Receiver = jint (*)(jint, jint, Utf8Text&, Utf8Text&);
#ifdef PEBBLELOG_CONTRACT_TEST
constexpr Receiver receiver = capture;
#else
constexpr Receiver receiver = nullptr;
#endif

jint write(JNIEnv* env, jclass, jint priority, jstring tag, jstring message, jint source) {
    constexpr jint debug = 3, javaSource = 1;
    if (priority != debug || source != javaSource || tag == nullptr || message == nullptr ||
        env->GetStringLength(tag) == 0) return kInvalidArgument;
    const uint32_t limit = __atomic_load_n(&messageLimit, __ATOMIC_ACQUIRE);
    if (limit == 0) return kNotReady;
    if (receiver == nullptr) return kUnavailable;

    Utf8Text encodedTag, encodedMessage;
    if (!encodeUtf8(env, tag, SIZE_MAX, encodedTag) ||
        !encodeUtf8(env, message, limit, encodedMessage)) return kUnavailable;
    return receiver(priority, source, encodedTag, encodedMessage);
}

const JNINativeMethod methods[] = {
    {"nativeInit", "([B)I", reinterpret_cast<void*>(initialize)},
    {"nativeWrite", "(ILjava/lang/String;Ljava/lang/String;I)I", reinterpret_cast<void*>(write)},
};

}  // namespace
}  // namespace pebblelog

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    using namespace pebblelog;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    bool registered = registerMethods(env, "dev/pebblelog/internal/NativeBridge", methods) &&
                      registerSmoke(env);
#ifdef PEBBLELOG_CONTRACT_TEST
    registered = registered && registerCapture(env);
#endif
    if (!registered) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
