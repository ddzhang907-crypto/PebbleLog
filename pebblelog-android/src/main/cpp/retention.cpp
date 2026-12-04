#include "retention.h"
#include "recovery.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

namespace pebblelog {
namespace {

constexpr size_t kCandidates = 128;
struct Candidate { char name[128]; int64_t created; uint64_t bytes; dev_t device; ino_t inode; };
struct Inventory { size_t count; uint64_t bytes; bool overflow; Candidate oldest[kCandidates]; };

int compare(const void* a, const void* b) {
    const auto& left = *static_cast<const Candidate*>(a);
    const auto& right = *static_cast<const Candidate*>(b);
    if (left.created != right.created) return left.created < right.created ? -1 : 1;
    return strcmp(left.name, right.name);
}

void consider(Inventory& files, const Candidate& c) {
    if (files.count < kCandidates) { files.oldest[files.count++] = c; return; }
    files.overflow = true;
    size_t newest = 0;
    for (size_t i = 1; i < files.count; ++i) if (compare(&files.oldest[i], &files.oldest[newest]) > 0) newest = i;
    if (compare(&c, &files.oldest[newest]) < 0) files.oldest[newest] = c;
}

void inspect(int dir, const char* name, const char* process, Inventory& files) {
    const size_t length = strlen(name);
    if (length >= sizeof(Candidate::name) || strncmp(name, "pb-", 3)) return;
    const char* suffix = strchr(name, '.');
    if (!suffix || (strcmp(suffix, ".pblog") && strcmp(suffix, ".active") && strcmp(suffix, ".partial.pblog"))) return;
    const int fd = openat(dir, name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return;
    struct stat st{};
    uint8_t bytes[format::kMaxHeader];
    const ssize_t n = fstat(fd, &st) == 0 && S_ISREG(st.st_mode) ? pread(fd, bytes, sizeof(bytes), 0) : -1;
    format::FileInfo header{};
    char stem[108];
    size_t size = 0;
    if (n > 0 && format::decodeHeader(bytes, static_cast<size_t>(n), header, size) == format::ScanResult::Complete &&
        header.processSize == strlen(process) && !memcmp(header.process, process, header.processSize) &&
        segmentStem(header, stem, sizeof(stem)) && strlen(stem) == static_cast<size_t>(suffix - name) &&
        !strncmp(stem, name, strlen(stem))) {
        files.bytes += static_cast<uint64_t>(st.st_size);
        if (!strcmp(suffix, ".pblog") && flock(fd, LOCK_EX | LOCK_NB) == 0) {
            Candidate c{};
            memcpy(c.name, name, length + 1);
            c.created = header.createdMillis;
            c.bytes = static_cast<uint64_t>(st.st_size);
            c.device = st.st_dev;
            c.inode = st.st_ino;
            consider(files, c);
        }
    }
    close(fd);
}

enum class Erased { Removed, Skipped, Failed };

Erased erase(int dir, const Candidate& c) {
    const int fd = openat(dir, c.name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return errno == ENOENT ? Erased::Skipped : Erased::Failed;
    struct stat st{};
    Erased result = Erased::Failed;
    if (flock(fd, LOCK_EX | LOCK_NB) != 0) {
        if (errno == EWOULDBLOCK) result = Erased::Skipped;
    } else if (fstat(fd, &st) == 0) {
        if (st.st_dev != c.device || st.st_ino != c.inode) result = Erased::Skipped;
        else if (unlinkat(dir, c.name, 0) == 0) result = Erased::Removed;
        else if (errno == ENOENT) result = Erased::Skipped;
    }
    close(fd);
    return result;
}
}  // namespace

CleanupReport pruneSegments(int dir, const char* process, uint64_t maxBytes, uint32_t days, int64_t now) {
    CleanupReport report;
    const int owned = openat(dir, ".", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (owned < 0) { ++report.errors; return report; }
    DIR* entries = fdopendir(owned);
    if (!entries) { close(owned); ++report.errors; return report; }
    auto* files = static_cast<Inventory*>(calloc(1, sizeof(Inventory)));
    const int guard = lockSegmentNames(dir, true);
    if (!files || guard < 0) ++report.errors;
    while (!report.errors) {
        files->count = 0;
        files->bytes = 0;
        files->overflow = false;
        rewinddir(entries);
        for (;;) {
            errno = 0;
            const dirent* entry = readdir(entries);
            if (!entry) { if (errno) ++report.errors; break; }
            inspect(dir, entry->d_name, process, *files);
        }
        if (report.errors) break;
        qsort(files->oldest, files->count, sizeof(Candidate), compare);
        const int64_t cutoff = now - static_cast<int64_t>(days) * 86400000;
        bool removed = false;
        for (size_t i = 0; i < files->count; ++i) {
            const auto& c = files->oldest[i];
            if (files->bytes <= maxBytes && c.created >= cutoff) break;
            const auto result = erase(dir, c);
            if (result == Erased::Failed) ++report.errors;
            if (result == Erased::Removed) { ++report.removed; files->bytes -= c.bytes; removed = true; }
        }
        report.remainingBytes = files->bytes;
        if (removed && fsync(dir) != 0) ++report.errors;
        if (!files->overflow || !removed) break;
    }
    free(files);
    if (guard >= 0) close(guard);
    closedir(entries);
    return report;
}
}  // namespace pebblelog
