#pragma once
#include <stddef.h>
#include <stdint.h>

namespace pebblelog {

struct RecordView {
    uint64_t sequence;
    int64_t wallMillis;
    uint64_t elapsedNanos;
    int32_t pid;
    int32_t tid;
    uint8_t priority;
    uint8_t source;
    uint16_t flags;
    const uint8_t* tag;
    size_t tagSize;
    const uint8_t* message;
    size_t messageSize;
};

constexpr size_t kMaxMessageBytes = 256 * 1024;
constexpr size_t kMaxTagBytes = UINT16_MAX;
constexpr uint16_t kTruncated = 1;
constexpr uint16_t kReplaced = 2;

}  // namespace pebblelog
