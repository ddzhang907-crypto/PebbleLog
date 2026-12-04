#pragma once
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif
// This symbol belongs only to the mixed-host fixture.
__attribute__((visibility("default"))) size_t pb_delivery_probe(const char* bytes, size_t length);
#ifdef __cplusplus
}
#endif
