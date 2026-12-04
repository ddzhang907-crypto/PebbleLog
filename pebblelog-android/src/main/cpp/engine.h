#pragma once
#include "writer_queue.h"
#include "recovery.h"

namespace pebblelog {
struct EngineStats {
    QueueStats queue;
    RecoveryReport recovery;
    uint32_t cleanupErrors;
    uint64_t compressionNanos, encryptionNanos;
};
using SnapshotVisit = bool (*)(void*, const char* directory, const char* name, int fd, size_t length);
bool visitEngineSnapshot(SnapshotVisit visit, void* context);
EngineStats engineStats();
void prepareEngine();
bool startIngress();
void cancelStorageOpen();
bool startEngine(const char* privateRoot, size_t maxFileBytes, uint64_t maxStorageBytes, uint32_t retentionDays, uint32_t features = 0, const uint8_t* descriptor = nullptr, const char* cachePath = nullptr);
int admissionEngine(int priority, const uint8_t* tag, size_t tagSize);
int writeCaptured(int priority, int source, uint16_t flags, const uint8_t* tag, size_t tagSize,
                  const uint8_t* message, size_t messageSize);
int writeEngine(int priority, int source, uint16_t flags, const uint8_t* tag, size_t tagSize,
                const uint8_t* message, size_t messageSize);
FlushResult flushEngine(bool synchronous, uint64_t deadline);
FlushResult closeEngine(uint64_t deadline);
}  // namespace pebblelog
