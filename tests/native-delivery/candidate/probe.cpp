#include <pebblelog/delivery_probe.h>
#ifdef DELIVERY_USE_STL
#include <string>
#endif

size_t pb_delivery_probe(const char* bytes, size_t length) {
#ifdef DELIVERY_USE_STL
    std::string owned(bytes, length);
    return owned.find_last_of('!') + 1;
#else
    for (size_t end = length; end > 0; --end) {
        if (bytes[end - 1] == '!') return end;
    }
    return 0;
#endif
}
