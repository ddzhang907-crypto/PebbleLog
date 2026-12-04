#pragma once
#include "format.h"
#include <sys/types.h>

namespace pebblelog {

struct RecoveryReport {
    uint32_t recovered = 0, partial = 0, unknown = 0, busy = 0, errors = 0;
    bool finished = false;
};
using CancelRecovery = bool (*)(void*);
bool segmentStem(const format::FileInfo& info, char* output, size_t capacity);
bool publishSegment(int dir, int file, const char* active, const char* sealed);
RecoveryReport recoverDirectory(int dir, const char* process, CancelRecovery cancel = nullptr, void* context = nullptr);

}  // namespace pebblelog
