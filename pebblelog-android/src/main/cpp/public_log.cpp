#include <pebblelog/log.h>
#include "engine.h"
#include "format.h"
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

using namespace pebblelog;
static_assert(static_cast<int>(PB_LOG_ACCEPTED) == kAccepted && static_cast<int>(PB_LOG_FILTERED) == kFiltered &&
              static_cast<int>(PB_LOG_LOGCAT_ONLY) == kLogcatOnly && static_cast<int>(PB_LOG_NOT_READY) == kNotReady &&
              static_cast<int>(PB_LOG_QUEUE_FULL) == kQueueFull && static_cast<int>(PB_LOG_INVALID_ARGUMENT) == kInvalidArgument &&
              static_cast<int>(PB_LOG_CLOSED) == kClosed && static_cast<int>(PB_LOG_UNAVAILABLE) == kUnavailable,
              "Public C and JVM admission codes must agree");

namespace {
const uint8_t* bytes(const char* p) { return reinterpret_cast<const uint8_t*>(p); }
int gate(int priority, const char* tag, size_t n) {
    if (!tag || !n || n > kMaxTagBytes || priority < 2 || priority > 7 || !format::validUtf8(bytes(tag), n))
        return kInvalidArgument;
    return admissionEngine(priority, bytes(tag), n);
}
}

extern "C" uint32_t pb_log_abi_version(void) { return PB_LOG_ABI_VERSION; }

extern "C" int pb_log_is_loggable(int priority, const char* tag) {
    return tag && gate(priority, tag, strnlen(tag, kMaxTagBytes + 1)) == kAccepted;
}

extern "C" int pb_log_write_bytes(int priority, const char* tag, size_t tagSize, const char* message, size_t messageSize) {
    if (!message) return kInvalidArgument;
    const int result = gate(priority, tag, tagSize);
    if (result != kAccepted) return result;
    const size_t n = format::utf8Prefix(bytes(message), messageSize, kMaxMessageBytes);
    if (!format::validUtf8(bytes(message), n)) return kInvalidArgument;
    return writeEngine(priority, 2, n < messageSize ? kTruncated : 0, bytes(tag), tagSize, bytes(message), n);
}

extern "C" int pb_log_write(int priority, const char* tag, const char* message) {
    if (!tag || !message) return kInvalidArgument;
    return pb_log_write_bytes(priority, tag, strnlen(tag, kMaxTagBytes + 1), message,
                              strnlen(message, kMaxMessageBytes + 1));
}

extern "C" int pb_log_write_at(int priority, const char* tag, const char* message, const char* file, uint32_t line) {
    if (!tag || !message || !file || !*file) return kInvalidArgument;
    const size_t tagSize = strnlen(tag, kMaxTagBytes + 1);
    const int result = gate(priority, tag, tagSize);
    if (result != kAccepted) return result;
    const size_t pathSize = strnlen(file, PATH_MAX);
    if (pathSize == PATH_MAX) return kInvalidArgument;
    const char* name = file;
    for (size_t i = 0; i < pathSize; ++i) if (file[i] == '/' || file[i] == '\\') name = file + i + 1;
    const size_t fileBytes = format::utf8Prefix(bytes(name), pathSize - (name - file), 128);
    if (!fileBytes || !format::validUtf8(bytes(name), fileBytes)) return kInvalidArgument;
    char prefix[150];
    const int length = snprintf(prefix, sizeof(prefix), "[%.*s:%u] ", static_cast<int>(fileBytes), name, line);
    if (length <= 0 || static_cast<size_t>(length) >= sizeof(prefix)) return kInvalidArgument;
    const size_t available = kMaxMessageBytes - static_cast<size_t>(length);
    const size_t input = strnlen(message, available + 1);
    const size_t n = format::utf8Prefix(bytes(message), input, available);
    if (!format::validUtf8(bytes(message), n)) return kInvalidArgument;
    auto* owned = static_cast<uint8_t*>(malloc(length + n));
    if (!owned) return kUnavailable;
    memcpy(owned, prefix, length);
    memcpy(owned + length, message, n);
    const int written = writeEngine(priority, 2, n < input ? kTruncated : 0, bytes(tag), tagSize, owned, length + n);
    free(owned);
    return written;
}
