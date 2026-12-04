#pragma once
#include "record.h"

namespace pebblelog {
constexpr size_t kMaxRules = 64, kMaxRuleBytes = 128;
struct TagRule {
    uint8_t text[kMaxRuleBytes];
    uint16_t size;
    uint8_t minimum;
    bool prefix;
};
struct IngressPolicy {
    int minimum = 3;
    bool mirror = true, storage = true;
    uint32_t records = 8192, bytes = 4 * 1024 * 1024, interval = 1000;
    size_t count = 0;
    TagRule rules[kMaxRules]{};
};
struct Outputs { bool allowed, mirror, storage; };
bool installPolicy(const IngressPolicy& policy);
bool tryOutputsFor(int priority, const uint8_t* tag, size_t size, Outputs& out);
Outputs outputsFor(int priority, const uint8_t* tag, size_t n);
void queueSettings(uint32_t& records, uint32_t& bytes, uint32_t& interval);
bool mirrorLog(int priority, const uint8_t* tag, size_t tagSize, const uint8_t* message, size_t size);
bool inLogcatMirror();
uint32_t mirrorFailures();
#ifdef PEBBLELOG_POLICY_TEST
extern int (*emitLogcat)(int, const char*, const char*);
#endif
}  // namespace pebblelog
