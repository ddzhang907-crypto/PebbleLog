#include <pebblelog/delivery_probe.h>

size_t call_candidate(const char* bytes, size_t length) {
    return pb_delivery_probe(bytes, length);
}
