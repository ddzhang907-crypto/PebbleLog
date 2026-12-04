#include "recovery.h"
#include "writer_queue.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <limits.h>
#include <stdio.h>
#include <string.h>
#include <sys/file.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

namespace pebblelog {
namespace {

bool activeName(const char* name) {
    if (strncmp(name, "pb-", 3)) return false;
    const char* p = name + 3;
    for (int field = 0; field < 2; ++field) {
        const char* start = p;
        while (*p >= '0' && *p <= '9') ++p;
        if (start == p || *p != '-') return false;
        ++p;
    }
    if (strlen(p) != 39 || strcmp(p + 32, ".active")) return false;
    return strspn(p, "0123456789abcdef") == 32;
}

void pauseIfDue(uint64_t& deadline) {
    if (monotonicNanos() >= deadline) {
        timespec rest{0, 1000000};
        nanosleep(&rest, nullptr);
        deadline = monotonicNanos() + 5000000;
    }
}

void recoverFile(int dir, int fd, const char* name, const char* process, RecoveryReport& report,
                 CancelRecovery cancel, void* context, uint64_t& deadline) {
    struct stat st{};
    if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size <= 0 || st.st_size > INT32_MAX) {
        ++report.unknown;
        return;
    }
    const size_t n = static_cast<size_t>(st.st_size);
    void* mapping = mmap(nullptr, n, PROT_READ, MAP_PRIVATE, fd, 0);
    if (mapping == MAP_FAILED) { ++report.errors; return; }
    const auto* bytes = static_cast<const uint8_t*>(mapping);
    format::FileInfo file{};
    size_t header = 0;
    char stem[108]{};
    const size_t processLength = strlen(process);
    const bool owned = format::decodeHeader(bytes, n, file, header) == format::ScanResult::Complete &&
                       file.processSize == processLength && !memcmp(file.process, process, processLength) &&
                       segmentStem(file, stem, sizeof(stem)) && strlen(name) == strlen(stem) + 7 &&
                       !strncmp(stem, name, strlen(stem));
    format::Cursor cursor{};
    auto result = format::ScanResult::Pending;
    while (owned && result == format::ScanResult::Pending && !(cancel && cancel(context))) {
        const size_t budget = cursor.offset < n && bytes[cursor.offset] ? 1 : 64 * 1024;
        result = format::scan(bytes, n, cursor, budget);
        pauseIfDue(deadline);
    }
    if (munmap(mapping, n)) { ++report.errors; return; }
    if (!owned) { ++report.unknown; return; }
    if (result == format::ScanResult::Pending) return;
    if (result == format::ScanResult::OutOfMemory || result == format::ScanResult::KeyRequired ||
        result == format::ScanResult::KeyMissing || result == format::ScanResult::KeyRejected ||
        result == format::ScanResult::KeyUnavailable) { ++report.errors; return; }
    const bool intact = result == format::ScanResult::Complete || result == format::ScanResult::EmptyTail;
    char sealed[128];
    snprintf(sealed, sizeof(sealed), "%s%s", stem, intact ? ".pblog" : ".partial.pblog");
    // Keep damaged bytes intact. Only a verified all-zero reservation may be trimmed.
    if ((intact && cursor.offset < n && ftruncate(fd, cursor.offset) != 0) ||
        fdatasync(fd) != 0 || !publishSegment(dir, fd, name, sealed)) ++report.errors;
    else if (intact) ++report.recovered;
    else ++report.partial;
}
}  // namespace

int lockStorageFile(int dir, const char* name, int operation) {
    const int fd = openat(dir, name, O_RDWR | O_CREAT | O_NONBLOCK | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd < 0) return -1;
    struct stat st{};
    if (fstat(fd, &st) == 0) {
        if (S_ISREG(st.st_mode) && st.st_nlink == 1 && st.st_uid == geteuid()) {
            int result;
            do { result = flock(fd, operation); } while (result != 0 && errno == EINTR);
            if (result == 0) return fd;
        } else errno = EINVAL;
    }
    const int error = errno;
    close(fd);
    errno = error;
    return -1;
}

int lockSegmentNames(int dir, bool exclusive) {
    return lockStorageFile(dir, kSegmentLockName, exclusive ? LOCK_EX : LOCK_SH);
}

int lockRetention(int privateRoot, bool cleanup) {
    return lockStorageFile(privateRoot, kRetentionLockName, cleanup ? (LOCK_EX | LOCK_NB) : LOCK_SH);
}

bool segmentStem(const format::FileInfo& file, char* output, size_t capacity) {
    char id[33];
    for (size_t i = 0; i < sizeof(file.id); ++i) snprintf(id + i * 2, 3, "%02x", file.id[i]);
    const int n = snprintf(output, capacity, "pb-%" PRId64 "-%d-%s", file.createdMillis, file.pid, id);
    return n > 0 && static_cast<size_t>(n) < capacity;
}

bool matchesSegment(const format::FileInfo& file, const char* stem, const char* process) {
    char actual[108];
    return segmentStem(file, actual, sizeof(actual)) && !strcmp(actual, stem) &&
           file.processSize == strlen(process) && !memcmp(file.process, process, file.processSize);
}

bool publishSegment(int dir, int fd, const char* active, const char* sealed) {
    const int lock = lockSegmentNames(dir, true);
    if (lock < 0) return false;
    struct stat source{}, named{}, target{};
    const bool owned = fstat(fd, &source) == 0 &&
        fstatat(dir, active, &named, AT_SYMLINK_NOFOLLOW) == 0 &&
        source.st_dev == named.st_dev && source.st_ino == named.st_ino;
    const bool vacant = owned && fstatat(dir, sealed, &target, AT_SYMLINK_NOFOLLOW) != 0 && errno == ENOENT;
    const bool published = vacant && renameat(dir, active, dir, sealed) == 0 && fsync(dir) == 0;
    close(lock);
    return published;
}

RecoveryReport recoverDirectory(int dir, const char* process, CancelRecovery cancel, void* context) {
    RecoveryReport report;
    const int owned = openat(dir, ".", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (owned < 0) { ++report.errors; return report; }
    DIR* entries = fdopendir(owned);
    if (!entries) { close(owned); ++report.errors; return report; }
    uint64_t deadline = monotonicNanos() + 5000000;
    while (!(cancel && cancel(context))) {
        errno = 0;
        const dirent* entry = readdir(entries);
        if (!entry) {
            if (errno) ++report.errors;
            else report.finished = true;
            break;
        }
        pauseIfDue(deadline);
        if (!activeName(entry->d_name)) continue;
        const int guard = lockSegmentNames(dir, false);
        if (guard < 0) { ++report.errors; break; }
        const int fd = openat(dir, entry->d_name, O_RDWR | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
        const bool locked = fd >= 0 && flock(fd, LOCK_EX | LOCK_NB) == 0;
        const int error = errno;
        close(guard);
        if (locked) recoverFile(dir, fd, entry->d_name, process, report, cancel, context, deadline);
        else if (fd >= 0 && error == EWOULDBLOCK) ++report.busy;
        else if (error != ENOENT) ++report.errors;
        if (fd >= 0) close(fd);
    }
    closedir(entries);
    return report;
}

}  // namespace pebblelog
