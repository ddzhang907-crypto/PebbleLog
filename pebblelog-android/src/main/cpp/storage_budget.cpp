#include "storage_budget.h"
#include "recovery.h"
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <time.h>
#include <unistd.h>

namespace pebblelog {
namespace {
int lastReason;
constexpr char policyName[] = ".pebblelog-disk-policy";
constexpr int dirFlags = O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC;
constexpr int fileFlags = O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC;
struct Fd {
    explicit Fd(int value = -1) : fd(value) {}
    ~Fd() { if (fd >= 0) close(fd); }
    Fd(const Fd&) = delete;
    Fd& operator=(const Fd&) = delete;
    int fd;
};

bool ends(const char* name, const char* suffix) {
    const size_t n = strlen(name), m = strlen(suffix);
    return n >= m && !memcmp(name + n - m, suffix, m);
}
bool hex(char c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'); }
bool diagnosticName(const char* name) {
    if (strncmp(name, "d-", 2)) return false;
    const char* p = name + 2;
    while (*p >= '0' && *p <= '9') ++p;
    if (p == name + 2 || p - name > 21 || *p++ != '-' || strlen(p) != 38) return false;
    for (int i = 0; i < 32; ++i) if (!hex(p[i])) return false;
    return !strcmp(p + 32, ".pdiag");
}
bool exportName(const char* name) {
    const char* p;
    if (!strncmp(name, "pb-export-", 10)) p = name + 10;
    else if (!strncmp(name, "pb-diag-", 8)) p = name + 8;
    else return false;
    if (strlen(p) < 37) return false;
    for (int i = 0; i < 36; ++i) {
        if (i == 8 || i == 13 || i == 18 || i == 23) { if (p[i] != '-') return false; }
        else if (!hex(p[i])) return false;
    }
    const char* ext = p + 36;
    return !strcmp(ext,".txt") || !strcmp(ext,".jsonl") || !strcmp(ext,".pblog") || !strcmp(ext,".pending") || !strcmp(ext,".pbe");
}

bool segmentIdentity(int fd, const char* name, const char* directory) {
    uint8_t bytes[format::kMaxHeader];
    ssize_t n;
    do { n = pread(fd, bytes, sizeof(bytes), 0); } while (n < 0 && errno == EINTR);
    format::FileInfo header{};
    size_t length = 0;
    char stem[108];
    if (n <= 0 || format::decodeHeader(bytes, static_cast<size_t>(n), header, length) != format::ScanResult::Complete ||
        !segmentStem(header, stem, sizeof(stem))) return false;
    const size_t stemLength = strlen(stem);
    if (strncmp(name, stem, stemLength) || name[stemLength] != '.') return false;
    // Cross-check the encoded process directory as well as the segment's file ID.
    if (strncmp(directory, "p-", 2)) return false;
    const char* p = directory + 2;
    static constexpr char digits[] = "0123456789abcdef";
    for (size_t i = 0; i < header.processSize; ++i) {
        const unsigned char c = header.process[i];
        if (*p == '%' && p[1] == digits[c >> 4] && p[2] == digits[c & 15]) p += 3;
        else if (*p && static_cast<unsigned char>(*p) == c) ++p;
        else return false;
    }
    return !*p;
}

struct Candidate {
    Fd directory;
    char name[NAME_MAX + 1]{};
    struct stat file{};
    bool segment = false;
    bool removed() const {
        if (directory.fd < 0) return false;
        const Fd names(segment ? lockSegmentNames(directory.fd, true) : -1);
        if (segment && names.fd < 0) return false;
        const Fd source(openat(directory.fd, name, fileFlags));
        struct stat now{}, named{};
        return source.fd >= 0 && flock(source.fd, LOCK_EX | LOCK_NB) == 0 &&
            fstat(source.fd, &now) == 0 && fstatat(directory.fd, name, &named, AT_SYMLINK_NOFOLLOW) == 0 &&
            now.st_dev == file.st_dev && now.st_ino == file.st_ino && now.st_nlink == 1 && now.st_uid == geteuid() &&
            named.st_dev == file.st_dev && named.st_ino == file.st_ino &&
            unlinkat(directory.fd, name, 0) == 0 && fsync(directory.fd) == 0;
    }
    void consider(int dir, const char* entry, const struct stat& st, bool isSegment) {
        if (directory.fd >= 0 && (st.st_mtime > file.st_mtime ||
            (st.st_mtime == file.st_mtime && strcmp(entry, name) >= 0))) return;
        const int copy = fcntl(dir, F_DUPFD_CLOEXEC, 0);
        if (copy < 0) return;
        if (directory.fd >= 0) close(directory.fd);
        directory.fd = copy;
        strcpy(name, entry);
        file = st;
        segment = isSegment;
    }
};

struct Scan {
    DiskUsage usage{};
    DiskClass target = DiskClass::Count; // Count selects a candidate from any category.
    Candidate* oldest = nullptr;
    time_t now = time(nullptr);

    bool file(int dir, const char* proc, const char* name, const struct stat& st, DiskClass directoryClass) {
        DiskClass kind = DiskClass::Unknown;
        bool eligible = false;
        if (directoryClass == DiskClass::Log && !strncmp(name, "pb-", 3)) {
            const bool partial = ends(name, ".partial.pblog");
            const bool sealed = ends(name, ".pblog");
            if (sealed || ends(name, ".active")) {
                const Fd fd(openat(dir, name, fileFlags));
                if (fd.fd < 0) return errno == ENOENT;
                const bool owned = segmentIdentity(fd.fd, name, proc);
                kind = partial || !owned ? DiskClass::Damaged : DiskClass::Log;
                eligible = oldest && owned && sealed && flock(fd.fd, LOCK_EX | LOCK_NB) == 0;
            }
        } else if (directoryClass == DiskClass::Diagnostic) {
            if (diagnosticName(name)) {
                kind = DiskClass::Diagnostic;
                if (oldest) {
                    const Fd fd(openat(dir, name, fileFlags));
                    char magic[4];
                    eligible = fd.fd >= 0 && pread(fd.fd, magic, sizeof(magic), 0) == 4 &&
                        !memcmp(magic, "PBD1", 4) && flock(fd.fd, LOCK_EX | LOCK_NB) == 0;
                }
            } else if (!strncmp(name, ".pbd-", 5) && ends(name, ".pending")) {
                kind = DiskClass::Diagnostic;
                eligible = now > st.st_mtime && now - st.st_mtime > 86400;
            }
        } else if (directoryClass == DiskClass::Export && exportName(name)) {
            kind = DiskClass::Export;
            ++usage.exportFiles;
            eligible = now > st.st_mtime && now - st.st_mtime > 86400;
        }
        if (st.st_size < 0 || static_cast<uint64_t>(st.st_size) > UINT64_MAX - usage.total) return false;
        usage.total += static_cast<uint64_t>(st.st_size);
        usage.bytes[static_cast<int>(kind)] += static_cast<uint64_t>(st.st_size);
        if (oldest && eligible && (target == DiskClass::Count || kind == target) && (st.st_size > 0 || kind == DiskClass::Export))
            oldest->consider(dir, name, st, directoryClass == DiskClass::Log);
        return true;
    }

    bool walk(int parent, const char* name, DiskClass kind, bool processes) {
        const int opened = openat(parent, name, dirFlags);
        if (opened < 0) return errno == ENOENT;
        const Fd names(kind == DiskClass::Log && !processes ? lockSegmentNames(opened, false) : -1);
        if (kind == DiskClass::Log && !processes && names.fd < 0) { close(opened); return false; }
        DIR* d = fdopendir(opened);
        if (!d) { close(opened); return false; }
        bool ok = true;
        for (;;) {
            errno = 0;
            const auto* entry = readdir(d);
            if (!entry) { ok = errno == 0; break; }
            const char* child = entry->d_name;
            if (!strcmp(child, ".") || !strcmp(child, "..")) continue;
            struct stat st{};
            if (fstatat(opened, child, &st, AT_SYMLINK_NOFOLLOW)) {
                if (errno == ENOENT) continue;
                ok = false; break;
            }
            if (S_ISDIR(st.st_mode) && processes && !strncmp(child, "p-", 2))
                ok = walk(opened, child, kind, false);
            else if (S_ISREG(st.st_mode))
                ok = file(opened, name, child, st, processes ? DiskClass::Unknown : kind);
            if (!ok) break;
        }
        closedir(d);
        return ok;
    }
    bool run(int root, int cache) {
        return walk(root, "pebblelog", DiskClass::Log, true) &&
               walk(root, "pebblelog-diagnostics", DiskClass::Diagnostic, true) &&
               (cache < 0 || walk(cache, "pebblelog-exports", DiskClass::Export, false));
    }
};
bool exceeds(uint64_t used, uint64_t growth, uint64_t cap) { return used > cap || growth > cap - used; }
DiskReason limit(const DiskUsage& u, DiskClass kind, uint64_t growth, const DiskLimits& caps, DiskClass& target, int volume, bool newExport) {
    if (newExport && u.exportFiles >= 128) { target = DiskClass::Export; return DiskReason::ExportLimit; }
    constexpr DiskClass categories[]{DiskClass::Diagnostic, DiskClass::Export, DiskClass::Damaged};
    for (DiskClass c : categories) {
        if (kind != c && !(kind == DiskClass::Log && c == DiskClass::Damaged)) continue;
        const uint64_t cap = c == DiskClass::Diagnostic ? caps.diagnostic : (c == DiskClass::Export ? caps.exports : caps.damaged);
        if (exceeds(u.bytes[static_cast<int>(c)], kind == c ? growth : 0, cap)) {
            target = c;
            return c == DiskClass::Diagnostic ? DiskReason::DiagnosticLimit :
                   (c == DiskClass::Export ? DiskReason::ExportLimit : DiskReason::DamagedLimit);
        }
    }
    target = DiskClass::Count;
    if (exceeds(u.total, growth, caps.total)) return DiskReason::TotalLimit;
    struct statvfs fs{};
    if (fstatvfs(volume, &fs) != 0 || !fs.f_frsize) return DiskReason::IoError;
    return (growth / fs.f_frsize + (growth % fs.f_frsize != 0) > fs.f_bavail) ? DiskReason::NoSpace : DiskReason::Available;
}
bool valid(const DiskLimits& c) {
    return c.total > 0 && c.total <= INT64_MAX && c.diagnostic > 0 && c.diagnostic <= c.total &&
           c.exports > 0 && c.exports <= c.total && c.damaged > 0 && c.damaged <= c.total;
}

bool readLimits(int root, DiskLimits& c) {
    const Fd file(openat(root, policyName, fileFlags));
    if (file.fd < 0) return errno == ENOENT;
    char data[128]{};
    struct stat st{};
    if (fstat(file.fd, &st) || !S_ISREG(st.st_mode) || st.st_nlink != 1 || st.st_uid != geteuid() ||
        st.st_size <= 0 || static_cast<size_t>(st.st_size) >= sizeof(data) ||
        pread(file.fd, data, static_cast<size_t>(st.st_size), 0) != st.st_size) return false;
    unsigned long long total, diagnostic, exports, damaged;
    int consumed = 0;
    if (sscanf(data, "PB1 %llu %llu %llu %llu%n", &total, &diagnostic, &exports, &damaged, &consumed) != 4 ||
        consumed != st.st_size) return false;
    c = {total, diagnostic, exports, damaged};
    return valid(c);
}

void setReason(DiskReason reason) { __atomic_store_n(&lastReason, static_cast<int>(reason), __ATOMIC_RELAXED); }
}  // namespace

bool setDiskLimits(int root, const DiskLimits& limits) {
    if (!valid(limits)) return false;
    const Fd guard(lockStorageFile(root, kBudgetLockName, LOCK_EX));
    if (guard.fd < 0) return false;
    static constexpr char pending[] = ".pebblelog-disk-policy.pending";
    if (unlinkat(root, pending, 0) != 0 && errno != ENOENT) return false;
    const Fd fd(openat(root, pending, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600));
    char data[128];
    const int n = snprintf(data, sizeof(data), "PB1 %llu %llu %llu %llu",
        static_cast<unsigned long long>(limits.total), static_cast<unsigned long long>(limits.diagnostic),
        static_cast<unsigned long long>(limits.exports), static_cast<unsigned long long>(limits.damaged));
    const bool ok = fd.fd >= 0 && n > 0 && static_cast<size_t>(n) < sizeof(data) &&
        write(fd.fd, data, n) == n && fdatasync(fd.fd) == 0 &&
        renameat(root, pending, root, policyName) == 0 && fsync(root) == 0;
    if (!ok) unlinkat(root, pending, 0);
    return ok;
}

void expireExportCache(int root, int cache) {
    if (cache < 0) return;
    const Fd guard(lockStorageFile(root, kBudgetLockName, LOCK_EX));
    const Fd lease(guard.fd >= 0 ? lockRetention(root, true) : -1);
    if (lease.fd < 0) return;
    for (;;) {
        Candidate oldest;
        Scan scan;
        scan.oldest = &oldest;
        scan.target = DiskClass::Export;
        if (!scan.walk(cache, "pebblelog-exports", DiskClass::Export, false) || !oldest.removed()) break;
    }
}

bool diskUsage(int root, int cache, DiskUsage& usage, DiskLimits* limits) {
    Scan scan;
    const Fd guard(lockStorageFile(root, kBudgetLockName, LOCK_EX));
    if (guard.fd < 0 || (limits && !readLimits(root, *limits)) || !scan.run(root, cache)) return false;
    usage = scan.usage;
    return true;
}

int reserveDisk(int root, int cache, DiskClass kind, uint64_t growth, const DiskLimits& defaults, DiskReason* denied, bool newExport) {
    const int guard = lockStorageFile(root, kBudgetLockName, LOCK_EX);
    if (guard < 0) {
        if (denied) *denied = DiskReason::IoError;
        setReason(DiskReason::IoError);
        return -1;
    }
    Scan scan;
    DiskReason reason = DiskReason::IoError;
    DiskLimits caps = defaults;
    if (readLimits(root, caps) && scan.run(root, cache)) {
        DiskClass target;
        const int volume = kind == DiskClass::Export && cache >= 0 ? cache : root;
        reason = limit(scan.usage, kind, growth, caps, target, volume, newExport);
        const bool canFit = growth <= caps.total && (kind != DiskClass::Export || growth <= caps.exports) &&
            (kind != DiskClass::Diagnostic || growth <= caps.diagnostic);
        if (canFit && reason != DiskReason::Available && reason != DiskReason::IoError) {
            const Fd maintenance(lockRetention(root, true));
            while (maintenance.fd >= 0) {
                Candidate oldest;
                Scan next;
                next.target = target;
                next.oldest = &oldest;
                if (!next.run(root, cache)) { reason = DiskReason::IoError; break; }
                reason = limit(next.usage, kind, growth, caps, target, volume, newExport);
                if (reason == DiskReason::IoError) break;
                if (reason == DiskReason::Available || target != next.target) {
                    if (reason == DiskReason::Available) break;
                    continue;
                }
                if (!oldest.removed()) break;
            }
        }
    }
    if (denied) *denied = reason;
    setReason(reason);
    if (reason == DiskReason::Available) return guard;
    close(guard);
    errno = reason == DiskReason::IoError ? EIO : EDQUOT;
    return -1;
}
DiskReason lastDiskReason() { return static_cast<DiskReason>(__atomic_load_n(&lastReason, __ATOMIC_RELAXED)); }
void reportDiskError(int error) { if (error == ENOSPC) setReason(DiskReason::NoSpace); }
}  // namespace pebblelog
