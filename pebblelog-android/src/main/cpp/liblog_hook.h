#pragma once
#include <stdint.h>

namespace pebblelog {
void hookStats(uint64_t (&values)[6]);
bool hookProbe(bool arm);
bool setHookEnabled(bool enabled);
}
