#include <pebblelog/log.h>
#include <string.h>

int exercise_c(const char* tag) {
    char message[] = {'c', 0, 'z'};
    if (pb_log_abi_version() != PB_LOG_ABI_VERSION || !pb_log_is_loggable(PB_LOG_INFO, tag) ||
        pb_log_is_loggable(PB_LOG_DEBUG, "quiet") || PB_LOGD("quiet", "filtered") != PB_LOG_FILTERED)
        return -100;
    if (pb_log_write(PB_LOG_INFO, NULL, "x") != PB_LOG_INVALID_ARGUMENT ||
        pb_log_write(0, tag, "x") != PB_LOG_INVALID_ARGUMENT ||
        pb_log_write_bytes(PB_LOG_INFO, tag, strlen(tag), "\xff", 1) != PB_LOG_INVALID_ARGUMENT)
        return -101;
    const int accepted = pb_log_write_bytes(PB_LOG_INFO, tag, strlen(tag), message, sizeof(message));
    memset(message, '?', sizeof(message));
    return accepted;
}
