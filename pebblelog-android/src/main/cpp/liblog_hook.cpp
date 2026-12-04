#include "liblog_hook.h"
#include "engine.h"
#include "format.h"
#include "policy.h"
#include <android/log.h>
#include <dlfcn.h>
#include <string.h>

namespace pebblelog {
namespace {
using Setter = void (*)(__android_logger_function);
__android_logger_function platformLogger = nullptr;
bool enabled = false;
thread_local bool inCallback = false;
thread_local bool probing = false, observed = false;
enum Bucket { Accepted, Filtered, Dropped, Skipped, Invalid, Truncated };
uint64_t counters[6]{};

void count(Bucket bucket) { __atomic_fetch_add(&counters[bucket], uint64_t{1}, __ATOMIC_RELAXED); }

// Android Java Log can supply JNI modified UTF-8, including encoded NUL and surrogate pairs.
size_t copyText(const char* text, uint8_t* out, size_t limit, uint16_t& flags) {
    const auto* input = reinterpret_cast<const uint8_t*>(text);
    const size_t n = strnlen(text, limit + 1);
    size_t pos = 0, size = 0;
    while (pos < n && size < limit) {
        const uint8_t first = input[pos];
        const size_t left = n - pos;
        if (first == 0xc0 && left >= 2 && input[pos + 1] == 0x80) {
            out[size++] = 0;
            pos += 2;
            continue;
        }
        if (first == 0xed && left >= 6 && (input[pos + 1] & 0xf0) == 0xa0 &&
            (input[pos + 2] & 0xc0) == 0x80 && input[pos + 3] == 0xed &&
            (input[pos + 4] & 0xf0) == 0xb0 && (input[pos + 5] & 0xc0) == 0x80) {
            if (limit - size < 4) break;
            const uint32_t scalar = 0x10000 + (((input[pos + 1] & 15) * 64 + (input[pos + 2] & 63)) << 10) +
                                    (input[pos + 4] & 15) * 64 + (input[pos + 5] & 63);
            out[size++] = 0xf0 | (scalar >> 18);
            out[size++] = 0x80 | ((scalar >> 12) & 63);
            out[size++] = 0x80 | ((scalar >> 6) & 63);
            out[size++] = 0x80 | (scalar & 63);
            pos += 6;
            continue;
        }
        const size_t width = first < 0x80 ? 1 : first < 0xe0 ? 2 : first < 0xf0 ? 3 : 4;
        if (n > limit && width > left) break;
        if (width <= left && format::validUtf8(input + pos, width)) {
            if (width > limit - size) break;
            memcpy(out + size, input + pos, width);
            size += width;
            pos += width;
        } else {
            if (limit - size < 3) break;
            out[size++] = 0xef;
            out[size++] = 0xbf;
            out[size++] = 0xbd;
            ++pos;
            flags |= kReplaced;
        }
    }
    if (pos != n || n > limit) flags |= kTruncated;
    return size;
}

void receive(const __android_log_message* item) {
    const auto forward = __atomic_load_n(&platformLogger, __ATOMIC_ACQUIRE);
    forward(item);
    if (!__atomic_load_n(&enabled, __ATOMIC_ACQUIRE)) return;
    if (inCallback || inLogcatMirror()) { count(Skipped); return; }
    if (item->struct_size < sizeof(*item) || !item->tag || !item->message ||
        item->priority < ANDROID_LOG_VERBOSE || item->priority > ANDROID_LOG_FATAL) {
        count(Invalid);
        return;
    }
    if (probing && strcmp(item->tag, "PebbleLogProbe") == 0 && strcmp(item->message, "availability") == 0) {
        observed = true;
        return;
    }
    inCallback = true;
    uint8_t tag[128], message[8192];
    uint16_t flags = 0;
    const size_t label = copyText(item->tag, tag, sizeof(tag), flags);
    // Truncated or malformed tags cannot safely match exact host rules.
    if (label && flags == 0) {
        const size_t size = copyText(item->message, message, sizeof(message), flags);
        const int result = writeCaptured(item->priority, 3, flags, tag, label, message, size);
        if (result == kAccepted) {
            count(Accepted);
            if (flags & kTruncated) count(Truncated);
        } else if (result == kFiltered) count(Filtered);
        else count(Dropped);
    } else count(Invalid);
    inCallback = false;
}
}  // namespace

bool hookProbe(bool arm) {
    probing = arm;
    if (arm) observed = false;
    return observed;
}

void hookStats(uint64_t (&values)[6]) {
    for (size_t i = 0; i < 6; ++i) values[i] = __atomic_load_n(&counters[i], __ATOMIC_RELAXED);
}

// Kotlin serializes lifecycle changes. The default forwarder stays valid until process exit.
bool setHookEnabled(bool value) {
    if (value && !__atomic_load_n(&platformLogger, __ATOMIC_ACQUIRE)) {
        void* lib = dlopen("liblog.so", RTLD_NOW | RTLD_LOCAL);
        if (!lib) return false;
        auto set = reinterpret_cast<Setter>(dlsym(lib, "__android_log_set_logger"));
        auto forward = reinterpret_cast<__android_logger_function>(dlsym(lib, "__android_log_logd_logger"));
        if (!set || !forward) { dlclose(lib); return false; }
        __atomic_store_n(&platformLogger, forward, __ATOMIC_RELEASE);
        set(receive);
    }
    __atomic_store_n(&enabled, value, __ATOMIC_RELEASE);
    return true;
}
}  // namespace pebblelog
