#pragma once
#include "format.h"
#include <sys/types.h>

namespace pebblelog {

struct RecoveryReport {
    uint32_t recovered = 0, partial = 0, unknown = 0, busy = 0, errors = 0;
    bool finished = false;
};
using CancelRecovery = bool (*)(void*);
constexpr char kSegmentLockName[] = ".pebblelog.lock";
constexpr char kRetentionLockName[] = ".pebblelog-retention.lock";
// Each caller obtains its own open description. Close the returned fd to release the lock.
int lockSegmentNames(int dir, bool exclusive);
int lockRetention(int privateRoot, bool cleanup);
int lockStorageFile(int dir, const char* name, int operation);
bool segmentStem(const format::FileInfo& info, char* output, size_t capacity);
bool matchesSegment(const format::FileInfo& file, const char* stem, const char* process);
bool publishSegment(int dir, int file, const char* active, const char* sealed);
RecoveryReport recoverDirectory(int dir, const char* process, CancelRecovery cancel = nullptr, void* context = nullptr);

}  // namespace pebblelog
