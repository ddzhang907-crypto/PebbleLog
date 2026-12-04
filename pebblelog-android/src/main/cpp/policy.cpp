#include "policy.h"
#include "format.h"
#include <android/log.h>
#include <pthread.h>
#include <string.h>

namespace pebblelog {
namespace {
pthread_rwlock_t policyLock = PTHREAD_RWLOCK_INITIALIZER;
IngressPolicy policy;
uint32_t failures = 0;
thread_local bool mirroring = false;

size_t width(uint8_t first) {
    if (first < 0x80) return 1;
    if (first < 0xe0) return 2;
    return first < 0xf0 ? 3 : 4;
}

// Render NUL visibly and split only between complete UTF-8 scalars.
size_t copyText(char* out, size_t capacity, const uint8_t* src, size_t n) {
    size_t read = 0, written = 0;
    while (read < n) {
        const size_t scalar = width(src[read]);
        const size_t display = src[read] ? scalar : 2;
        if (display >= capacity - written || scalar > n - read) break;
        if (src[read]) memcpy(out + written, src + read, scalar);
        else { out[written] = '\\'; out[written + 1] = '0'; }
        written += display;
        read += scalar;
    }
    out[written] = 0;
    return read;
}
}  // namespace

#ifdef PEBBLELOG_POLICY_TEST
int (*emitLogcat)(int, const char*, const char*) = __android_log_write;
#else
constexpr auto emitLogcat = __android_log_write;
#endif

bool installPolicy(const IngressPolicy& p) {
    if (p.minimum < 2 || p.minimum > 8 || p.count > kMaxRules || !p.records || p.records > 65536 ||
        !p.bytes || p.bytes > 64 * 1024 * 1024 || p.interval < 1 || p.interval > 60000) return false;
    for (size_t i = 0; i < p.count; ++i) {
        const auto& r = p.rules[i];
        if (!r.size || r.size > kMaxRuleBytes || r.minimum < 2 || r.minimum > 8 ||
            !format::validUtf8(r.text, r.size)) return false;
    }
    pthread_rwlock_wrlock(&policyLock);
    policy = p;
    __atomic_store_n(&failures, 0U, __ATOMIC_RELAXED);
    pthread_rwlock_unlock(&policyLock);
    return true;
}

static Outputs selectOutputs(int priority, const uint8_t* tag, size_t n) {
    int minimum = policy.minimum;
    size_t longest = 0;
    for (size_t i = 0; i < policy.count; ++i) {
        const auto& r = policy.rules[i];
        if (n < r.size || memcmp(tag, r.text, r.size)) continue;
        if (!r.prefix && n == r.size) { minimum = r.minimum; break; }
        if (r.prefix && r.size > longest) { longest = r.size; minimum = r.minimum; }
    }
    return {priority >= minimum && priority <= 7, policy.mirror, policy.storage};
}

bool tryOutputsFor(int priority, const uint8_t* tag, size_t n, Outputs& out) {
    if (pthread_rwlock_tryrdlock(&policyLock) != 0) return false;
    out = selectOutputs(priority, tag, n);
    pthread_rwlock_unlock(&policyLock);
    return true;
}

Outputs outputsFor(int priority, const uint8_t* tag, size_t n) {
    pthread_rwlock_rdlock(&policyLock);
    const Outputs result = selectOutputs(priority, tag, n);
    pthread_rwlock_unlock(&policyLock);
    return result;
}

void queueSettings(uint32_t& records, uint32_t& bytes, uint32_t& interval) {
    pthread_rwlock_rdlock(&policyLock);
    records = policy.records;
    bytes = policy.bytes;
    interval = policy.interval;
    pthread_rwlock_unlock(&policyLock);
}

bool mirrorLog(int priority, const uint8_t* tag, size_t tagSize, const uint8_t* message, size_t size) {
    char label[24], chunk[3001];
    copyText(label, sizeof(label), tag, tagSize);
    bool ok = true;
    mirroring = true;
    do {
        const size_t consumed = copyText(chunk, sizeof(chunk), message, size);
        if ((size && consumed == 0) || emitLogcat(priority, label, chunk) <= 0) { ok = false; break; }
        if (consumed) message += consumed;
        size -= consumed;
    } while (size);
    mirroring = false;
    if (!ok) __atomic_fetch_add(&failures, 1U, __ATOMIC_RELAXED);
    return ok;
}

bool inLogcatMirror() { return mirroring; }
uint32_t mirrorFailures() { return __atomic_load_n(&failures, __ATOMIC_RELAXED); }
}  // namespace pebblelog
