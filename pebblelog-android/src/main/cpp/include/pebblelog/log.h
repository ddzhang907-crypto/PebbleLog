#ifndef PEBBLELOG_LOG_H
#define PEBBLELOG_LOG_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define PB_LOG_API __attribute__((visibility("default")))
#define PB_LOG_ABI_VERSION 1u

typedef enum pb_log_level {
    PB_LOG_VERBOSE = 2, PB_LOG_DEBUG = 3, PB_LOG_INFO = 4,
    PB_LOG_WARN = 5, PB_LOG_ERROR = 6, PB_LOG_ASSERT = 7
} pb_log_level_t;

typedef enum pb_log_result {
    PB_LOG_ACCEPTED = 0, PB_LOG_FILTERED = 1, PB_LOG_LOGCAT_ONLY = 2,
    PB_LOG_NOT_READY = -1, PB_LOG_QUEUE_FULL = -2, PB_LOG_INVALID_ARGUMENT = -3,
    PB_LOG_CLOSED = -4, PB_LOG_UNAVAILABLE = -5
} pb_log_result_t;

PB_LOG_API uint32_t pb_log_abi_version(void);
PB_LOG_API int pb_log_is_loggable(int priority, const char* tag);
/* Borrowed UTF-8 input only needs to remain valid until the call returns. */
PB_LOG_API int pb_log_write(int priority, const char* tag, const char* message);
PB_LOG_API int pb_log_write_bytes(int priority, const char* tag, size_t tag_size,
                                  const char* message, size_t message_size);
PB_LOG_API int pb_log_write_at(int priority, const char* tag, const char* message,
                               const char* file, uint32_t line);

#ifdef __cplusplus
}
#endif

#ifdef PEBBLELOG_INCLUDE_LOCATION
#define PB_LOG_CALL(level, tag, msg) pb_log_write_at((level), (tag), (msg), __FILE__, __LINE__)
#else
#define PB_LOG_CALL(level, tag, msg) pb_log_write((level), (tag), (msg))
#endif
#define PB_LOGV(tag, msg) PB_LOG_CALL(PB_LOG_VERBOSE, tag, msg)
#define PB_LOGD(tag, msg) PB_LOG_CALL(PB_LOG_DEBUG, tag, msg)
#define PB_LOGI(tag, msg) PB_LOG_CALL(PB_LOG_INFO, tag, msg)
#define PB_LOGW(tag, msg) PB_LOG_CALL(PB_LOG_WARN, tag, msg)
#define PB_LOGE(tag, msg) PB_LOG_CALL(PB_LOG_ERROR, tag, msg)
#define PB_LOGA(tag, msg) PB_LOG_CALL(PB_LOG_ASSERT, tag, msg)

#endif
