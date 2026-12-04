#include "ingress.h"

#include <string.h>

namespace pebblelog {
namespace {

bool highSurrogate(jchar unit) { return unit >= 0xd800 && unit <= 0xdbff; }
bool lowSurrogate(jchar unit) { return unit >= 0xdc00 && unit <= 0xdfff; }

size_t encodeScalar(uint32_t scalar, uint8_t (&bytes)[4]) {
    if (scalar <= 0x7f) {
        bytes[0] = scalar;
        return 1;
    }
    if (scalar <= 0x7ff) {
        bytes[0] = 0xc0 | (scalar >> 6);
        bytes[1] = 0x80 | (scalar & 0x3f);
        return 2;
    }
    if (scalar <= 0xffff) {
        bytes[0] = 0xe0 | (scalar >> 12);
        bytes[1] = 0x80 | ((scalar >> 6) & 0x3f);
        bytes[2] = 0x80 | (scalar & 0x3f);
        return 3;
    }
    bytes[0] = 0xf0 | (scalar >> 18);
    bytes[1] = 0x80 | ((scalar >> 12) & 0x3f);
    bytes[2] = 0x80 | ((scalar >> 6) & 0x3f);
    bytes[3] = 0x80 | (scalar & 0x3f);
    return 4;
}

}  // namespace

bool encodeUtf8(JNIEnv* env, jstring input, size_t limit, Utf8Text& output) {
    const jsize length = env->GetStringLength(input);
    if (length == 0) return true;
    const uint64_t worst = static_cast<uint64_t>(length) * 3;
    const size_t capacity = worst > limit ? limit : static_cast<size_t>(worst);
    output.data = static_cast<uint8_t*>(malloc(capacity));
    if (output.data == nullptr) return false;

    jchar units[256];
    for (jsize offset = 0; offset < length;) {
        constexpr jsize chunk = sizeof(units) / sizeof(units[0]);
        jsize count = length - offset < chunk ? length - offset : chunk;
        env->GetStringRegion(input, offset, count, units);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        // Re-read a trailing high surrogate with its possible partner in the next chunk.
        if (offset + count < length && highSurrogate(units[count - 1])) --count;
        for (jsize i = 0; i < count; ++i) {
            uint32_t scalar = units[i];
            bool replaced = false;
            if (highSurrogate(units[i]) && i + 1 < count && lowSurrogate(units[i + 1])) {
                const uint32_t high = scalar - 0xd800;
                scalar = 0x10000 + (high << 10) + (units[++i] - 0xdc00);
            } else if (highSurrogate(units[i]) || lowSurrogate(units[i])) {
                scalar = 0xfffd;
                replaced = true;
            }
            uint8_t bytes[4];
            const size_t width = encodeScalar(scalar, bytes);
            if (width > capacity - output.size) {
                output.truncated = true;
                return true;
            }
            memcpy(output.data + output.size, bytes, width);
            output.size += width;
            output.replaced |= replaced;
        }
        offset += count;
    }
    return true;
}

}  // namespace pebblelog
