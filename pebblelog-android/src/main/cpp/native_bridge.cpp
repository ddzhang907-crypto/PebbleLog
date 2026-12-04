#include "ingress.h"
#include "engine.h"
#include "liblog_hook.h"
#include "policy.h"
#include "format.h"

namespace pebblelog {
namespace {

uint32_t messageLimit = 0;

jint initialize(JNIEnv* env, jclass, jbyteArray config) {
    constexpr jint invalidConfig = 2;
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
#ifdef PEBBLELOG_CONTRACT_TEST
    return 1;  // In-memory contract receiver.
#else
    return 3;  // Ask Kotlin to open storage on a background thread.
#endif
}

jboolean beginIngress(JNIEnv*, jclass) { return startIngress(); }
void abortIngress(JNIEnv*, jclass) { cancelStorageOpen(); }

jboolean openStorage(JNIEnv* env, jclass, jstring path, jstring cachePath, jint maxFileBytes, jlong maxStorageBytes, jint retentionDays, jint features, jbyteArray wrapped) {
    char root[PATH_MAX], cache[PATH_MAX];
    uint8_t descriptor[format::kDescriptorBytes];
    if (((features & format::kAesGcm) != 0) != (wrapped != nullptr)) return false;
    if (wrapped) {
        if (env->GetArrayLength(wrapped) != sizeof(descriptor)) return false;
        env->GetByteArrayRegion(wrapped, 0, sizeof(descriptor), reinterpret_cast<jbyte*>(descriptor));
        if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
    }
    return maxFileBytes > 0 && maxStorageBytes >= maxFileBytes && retentionDays > 0 && readPath(env, path, root) && readPath(env, cachePath, cache) &&
           startEngine(root, static_cast<size_t>(maxFileBytes), static_cast<uint64_t>(maxStorageBytes), retentionDays, static_cast<uint32_t>(features), wrapped ? descriptor : nullptr, cache);
}

uint64_t deadline(jlong millis) {
    const uint64_t now = monotonicNanos();
    if (millis <= 0) return now;
    const auto duration = static_cast<uint64_t>(millis);
    return duration > (UINT64_MAX - now) / 1000000 ? UINT64_MAX : now + duration * 1000000;
}

jlongArray hookStatistics(JNIEnv* env, jclass) {
    uint64_t counters[6];
    hookStats(counters);
    jlong values[6];
    for (size_t i = 0; i < 6; ++i) values[i] = static_cast<jlong>(counters[i]);
    auto result = env->NewLongArray(6);
    if (result) env->SetLongArrayRegion(result, 0, 6, values);
    return result;
}

jboolean probeHook(JNIEnv*, jclass, jboolean arm) { return hookProbe(arm); }
jboolean hookEnabled(JNIEnv*, jclass, jboolean enabled) { return setHookEnabled(enabled); }

jint flushStorage(JNIEnv*, jclass, jboolean synchronous, jlong timeout) {
    return static_cast<jint>(flushEngine(synchronous, deadline(timeout)));
}

jint closeStorage(JNIEnv*, jclass, jlong timeout) {
    return static_cast<jint>(closeEngine(deadline(timeout)));
}

jint write(JNIEnv* env, jclass, jint priority, jstring tag, jstring message, jint source) {
    constexpr jint javaSource = 1;
    if (priority < 2 || priority > 7 || (source != javaSource && source != 6) || tag == nullptr || message == nullptr ||
        env->GetStringLength(tag) == 0) return kInvalidArgument;
    const uint32_t limit = __atomic_load_n(&messageLimit, __ATOMIC_ACQUIRE);
    if (limit == 0) return kNotReady;

    Utf8Text encodedTag, encodedMessage;
    if (!encodeUtf8(env, tag, kMaxTagBytes, encodedTag)) return kUnavailable;
    if (encodedTag.truncated) return kInvalidArgument;
    if (!outputsFor(priority, encodedTag.data, encodedTag.size).allowed) return kFiltered;
    if (!encodeUtf8(env, message, limit, encodedMessage)) return kUnavailable;
#ifdef PEBBLELOG_CONTRACT_TEST
    return capture(priority, source, encodedTag, encodedMessage);
#else
    const uint16_t flags = (encodedMessage.truncated ? kTruncated : 0) |
                           (encodedTag.replaced || encodedMessage.replaced ? kReplaced : 0);
    if (source == 6) return writeCaptured(priority, source, flags, encodedTag.data, encodedTag.size,
                                          encodedMessage.data, encodedMessage.size);
    return writeEngine(priority, source, flags, encodedTag.data, encodedTag.size,
                       encodedMessage.data, encodedMessage.size);
#endif
}

jlongArray statistics(JNIEnv* env, jclass) {
    const auto s = engineStats();
    jlong values[30] = {
        static_cast<jlong>(s.queue.accepted), static_cast<jlong>(s.queue.written),
        static_cast<jlong>(s.queue.committed), static_cast<jlong>(s.queue.synced),
        static_cast<jlong>(s.queue.queuedRecords), static_cast<jlong>(s.queue.queuedBytes),
        static_cast<jlong>(s.queue.activeControls), s.queue.failed, s.queue.closing,
        s.recovery.recovered, s.recovery.partial, s.recovery.unknown, s.recovery.busy,
        s.recovery.errors, s.recovery.finished
    };
    for (unsigned i = 0; i < 8; ++i) values[15 + i] = static_cast<jlong>(s.queue.fullByPriority[i]);
    values[23] = s.cleanupErrors;
    values[24] = mirrorFailures();
    values[25] = static_cast<jlong>(s.queue.truncated);
    values[26] = static_cast<jlong>(s.queue.peakRecords);
    values[27] = static_cast<jlong>(s.queue.peakBytes);
    values[28] = static_cast<jlong>(s.compressionNanos);
    values[29] = static_cast<jlong>(s.encryptionNanos);
    jlongArray array = env->NewLongArray(30);
    if (array) env->SetLongArrayRegion(array, 0, 30, values);
    return array;
}

const JNINativeMethod methods[] = {
    {"nativeInit", "([B)I", reinterpret_cast<void*>(initialize)},
    {"nativeConfigure", "([I[Ljava/lang/String;[I)Z", reinterpret_cast<void*>(configure)},
    {"nativeBeginIngress", "()Z", reinterpret_cast<void*>(beginIngress)},
    {"nativeAbortIngress", "()V", reinterpret_cast<void*>(abortIngress)},
    {"nativeOpen", "(Ljava/lang/String;Ljava/lang/String;IJII[B)Z", reinterpret_cast<void*>(openStorage)},
    {"nativeFlush", "(ZJ)I", reinterpret_cast<void*>(flushStorage)},
    {"nativeHookStats", "()[J", reinterpret_cast<void*>(hookStatistics)},
    {"nativeHookProbe", "(Z)Z", reinterpret_cast<void*>(probeHook)},
    {"nativeHookEnabled", "(Z)Z", reinterpret_cast<void*>(hookEnabled)},
    {"nativeStats", "()[J", reinterpret_cast<void*>(statistics)},
    {"nativeClose", "(J)I", reinterpret_cast<void*>(closeStorage)},
    {"nativeExpireCache", "(Ljava/lang/String;Ljava/lang/String;)V", reinterpret_cast<void*>(expireStorageCache)},
    {"nativeSetStorageLimits", "(Ljava/lang/String;[J)Z", reinterpret_cast<void*>(setStorageLimits)},
    {"nativeReserveStorage", "(Ljava/lang/String;Ljava/lang/String;IJ)I", reinterpret_cast<void*>(reserveStorage)},
    {"nativeStorageUsage", "(Ljava/lang/String;Ljava/lang/String;)[J", reinterpret_cast<void*>(storageUsage)},
    {"nativeLockStorage", "(Ljava/lang/String;I)I", reinterpret_cast<void*>(lockStorage)},
    {"nativeSnapshot", "(Ldev/pebblelog/internal/SnapshotVisitor;)Z", reinterpret_cast<void*>(snapshotStorage)},
    {"nativeInspect", "(Ljava/lang/String;IJLjava/lang/String;Ljava/lang/String;Ldev/pebblelog/internal/RecordVisitor;[J)Ljava/lang/String;", reinterpret_cast<void*>(inspectSegment)},
    {"nativeCopyEncrypted", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;", reinterpret_cast<void*>(copyEncrypted)},
    {"nativeReadSegment", "(Ljava/lang/String;Ldev/pebblelog/internal/RecordVisitor;)Ljava/lang/String;", reinterpret_cast<void*>(readSegment)},
    {"nativeWrite", "(ILjava/lang/String;Ljava/lang/String;I)I", reinterpret_cast<void*>(write)},
};

}  // namespace
}  // namespace pebblelog

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    using namespace pebblelog;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    bool registered = registerMethods(env, "dev/pebblelog/internal/NativeBridge", methods) &&
                      registerSmoke(env) && registerCrypto(vm, env);
#ifdef PEBBLELOG_CONTRACT_TEST
    registered = registered && registerCapture(env);
#endif
    if (!registered) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
