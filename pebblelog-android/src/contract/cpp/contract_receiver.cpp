#include "ingress.h"

#include <pthread.h>

namespace pebblelog {
namespace {

constexpr size_t kSlots = 8;
constexpr size_t kBytes = 1024 * 1024;
struct Captured {
    jlong sequence;
    jint priority, source, flags;
    uint8_t *tag, *message;
    size_t tagSize, messageSize;
};

pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
Captured slots[kSlots]{};
size_t head = 0;
size_t count = 0;
size_t usedBytes = 0;
jlong lastAccepted = 0;

struct QueueLock {
    QueueLock() { pthread_mutex_lock(&mutex); }
    ~QueueLock() { pthread_mutex_unlock(&mutex); }
};

jbyteArray toArray(JNIEnv* env, const uint8_t* bytes, size_t size) {
    const auto length = static_cast<jsize>(size);
    jbyteArray result = env->NewByteArray(length);
    if (result != nullptr && length > 0) {
        env->SetByteArrayRegion(result, 0, length, reinterpret_cast<const jbyte*>(bytes));
    }
    return result;
}

jobject take(JNIEnv* env, jclass) {
    QueueLock lock;
    if (count == 0) return nullptr;
    const Captured& item = slots[head];
    jclass type = env->FindClass("dev/pebblelog/contract/CapturedRecord");
    if (type == nullptr) return nullptr;
    jmethodID ctor = env->GetMethodID(type, "<init>", "(JIII[B[B)V");
    if (ctor == nullptr) return nullptr;
    jbyteArray tag = toArray(env, item.tag, item.tagSize);
    if (env->ExceptionCheck() || tag == nullptr) return nullptr;
    jbyteArray message = toArray(env, item.message, item.messageSize);
    if (env->ExceptionCheck() || message == nullptr) return nullptr;
    jobject result = env->NewObject(type, ctor, item.sequence, item.priority, item.source,
                                    item.flags, tag, message);
    if (result != nullptr && !env->ExceptionCheck()) {
        usedBytes -= item.tagSize + item.messageSize;
        free(item.tag);
        free(item.message);
        slots[head] = {};
        head = (head + 1) % kSlots;
        --count;
    }
    return result;
}

}  // namespace

jint capture(jint priority, jint source, Utf8Text& tag, Utf8Text& message) {
    QueueLock lock;
    const size_t freeBytes = kBytes - usedBytes;
    if (count == kSlots || tag.size > freeBytes || message.size > freeBytes - tag.size) {
        return kQueueFull;
    }
    if (lastAccepted == INT64_MAX) return kUnavailable;
    const jint flags = (message.truncated ? 1 : 0) | (tag.replaced || message.replaced ? 2 : 0);
    slots[(head + count) % kSlots] = {++lastAccepted, priority, source, flags,
                                      tag.data, message.data, tag.size, message.size};
    // Ownership and sequence become visible together when the lock is released.
    tag.data = nullptr;
    message.data = nullptr;
    usedBytes += tag.size + message.size;
    ++count;
    return kAccepted;
}

bool registerCapture(JNIEnv* env) {
    const JNINativeMethod methods[] = {
        {"take", "()Ldev/pebblelog/contract/CapturedRecord;", reinterpret_cast<void*>(take)},
    };
    return registerMethods(env, "dev/pebblelog/contract/ContractCapture", methods);
}

}  // namespace pebblelog
