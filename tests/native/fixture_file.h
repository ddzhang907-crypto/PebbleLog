#pragma once
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <vector>

// Use C file I/O in fixtures. The NDK's prebuilt iostream RTTI differs across sanitizer builds.
namespace fixture {
inline std::vector<uint8_t> read(const char* path) {
    FILE* in = std::fopen(path, "rb");
    if (!in) std::abort();
    std::vector<uint8_t> bytes;
    uint8_t block[8192];
    while (const size_t n = std::fread(block, 1, sizeof(block), in))
        bytes.insert(bytes.end(), block, block + n);
    if (std::ferror(in) || std::fclose(in) != 0) std::abort();
    return bytes;
}
inline void write(const char* path, const void* data, size_t size) {
    FILE* out = std::fopen(path, "wb");
    if (!out || std::fwrite(data, 1, size, out) != size || std::fclose(out) != 0) std::abort();
}
}
