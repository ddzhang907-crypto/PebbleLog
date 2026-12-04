#pragma once
#include <stdint.h>

namespace pebblelog {
struct CleanupReport {
    uint64_t removed = 0, remainingBytes = 0;
    uint32_t errors = 0;
};
CleanupReport pruneSegments(int directory, const char* process, uint64_t maxBytes,
                            uint32_t days, int64_t nowMillis);
}  // namespace pebblelog
