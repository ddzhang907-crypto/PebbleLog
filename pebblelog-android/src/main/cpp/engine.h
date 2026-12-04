#pragma once
#include "writer_queue.h"
#include "recovery.h"

namespace pebblelog {
struct EngineStats {
    QueueStats queue;
    RecoveryReport recovery;
};
EngineStats engineStats();
bool startEngine(const char* privateRoot, size_t maxFileBytes);
int writeEngine(int priority, int source, uint16_t flags, const uint8_t* tag, size_t tagSize,
                const uint8_t* message, size_t messageSize);
FlushResult flushEngine(bool synchronous, uint64_t deadline);
FlushResult closeEngine(uint64_t deadline);
}  // namespace pebblelog
