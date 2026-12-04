#include "segment_store.h"
#include "retention.h"
#include "storage_budget.h"
#include <stdlib.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdio.h>
#include <string.h>
#include <sys/file.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

namespace pebblelog {
namespace {

class FileLock {
public:
    explicit FileLock(pthread_mutex_t& mutex) : mutex_(mutex) { pthread_mutex_lock(&mutex_); }
    ~FileLock() { pthread_mutex_unlock(&mutex_); }
private:
    pthread_mutex_t& mutex_;
};

int directory(int parent, const char* name) {
    const bool created = mkdirat(parent, name, 0700) == 0;
    if (!created && errno != EEXIST) return -1;
    if (created && fsync(parent) != 0) return -1;
    return openat(parent, name, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
}

bool processDirectory(const char* process, char (&name)[NAME_MAX + 1]) {
    static constexpr char hex[] = "0123456789abcdef";
    size_t n = 2;
    name[0] = 'p';
    name[1] = '-';
    if (!process || !*process) return false;
    for (const unsigned char* p = reinterpret_cast<const unsigned char*>(process); *p; ++p) {
        const uint8_t c = *p;
        const bool safe = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                          (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_';
        const size_t needed = safe ? 1 : 3;
        if (needed > NAME_MAX - n) return false;
        if (safe) name[n++] = static_cast<char>(c);
        else {
            name[n++] = '%';
            name[n++] = hex[c >> 4];
            name[n++] = hex[c & 15];
        }
    }
    name[n] = 0;
    return true;
}

bool randomId(uint8_t (&id)[16]) {
    const int fd = ::open("/dev/urandom", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    size_t offset = 0;
    while (offset < sizeof(id)) {
        const ssize_t n = read(fd, id + offset, sizeof(id) - offset);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        offset += static_cast<size_t>(n);
    }
    ::close(fd);
    return offset == sizeof(id);
}

}  // namespace

SegmentStore::~SegmentStore() {
    releasePending();
    unmap();
    if (fd_ >= 0) ::close(fd_);
    if (dir_ >= 0) ::close(dir_);
    if (root_ >= 0) ::close(root_);
    if (cache_ >= 0) ::close(cache_);
    pthread_mutex_destroy(&files_);
}

bool SegmentStore::open(const char* root, const char* process, size_t maxBytes, uint64_t storageLimit, uint32_t days, uint32_t features, const uint8_t* descriptor, const char* cachePath) {
    const long page = sysconf(_SC_PAGESIZE);
    const bool encrypted = (features & format::kAesGcm) != 0;
    const size_t encryptionOverhead = encrypted ? format::kDescriptorBytes + format::kNonceBytes + format::kAuthBytes : 0;
    if (root_ >= 0 || !root || page <= 0 || maxBytes > INT32_MAX || storageLimit < maxBytes || !days ||
        (features & ~format::kFeatures) || encrypted != (descriptor != nullptr) ||
        maxBytes < format::kPlainMaxHeader + format::kMaxInnerFrame + encryptionOverhead +
        (features ? format::kBlockOverhead : 0)) return false;
    features_ = features;
    if (descriptor) memcpy(descriptor_, descriptor, sizeof(descriptor_));
    window_ = ((format::kBatchTarget + page - 1) / page) * page;
    max_ = maxBytes;
    char processDir[NAME_MAX + 1];
    if (!processDirectory(process, processDir)) return false;
    memcpy(process_, process, strlen(process) + 1);
    storageLimit_ = storageLimit;
    retentionDays_ = days;
    cleanupDue_ = true;
    root_ = ::open(root, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (root_ < 0) return false;
    if (cachePath) {
        cache_ = ::open(cachePath, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
        if (cache_ < 0) return false;
    }
    expireExportCache(root_, cache_);
    const int app = directory(root_, "pebblelog");
    if (app < 0) return false;
    dir_ = directory(app, processDir);
    ::close(app);
    if (dir_ < 0) return false;
    const int preflight = reserveDisk(root_, cache_, DiskClass::Log, window_);
    if (preflight < 0) return false;
    ::close(preflight);
    return createSegment(1, 1);
}

bool SegmentStore::createSegment(uint64_t first, uint64_t frame) {
    format::FileInfo file{};
    file.features = features_;
    file.descriptor = (features_ & format::kAesGcm) ? descriptor_ : nullptr;
    file.pid = getpid();
    file.firstSequence = first;
    file.firstFrame = frame;
    timespec ts{};
    if (clock_gettime(CLOCK_REALTIME, &ts) != 0 || !randomId(file.id)) return false;
    file.createdMillis = static_cast<int64_t>(ts.tv_sec) * 1000 + ts.tv_nsec / 1000000;
    file.process = reinterpret_cast<const uint8_t*>(process_);
    file.processSize = strlen(process_);
    headerSize_ = format::encodeHeader(file, header_, sizeof(header_));
    if (!headerSize_) return false;
    char stem[108];
    if (!segmentStem(file, stem, sizeof(stem))) return false;
    snprintf(active_, sizeof(active_), "%s.active", stem);
    snprintf(sealed_, sizeof(sealed_), "%s.pblog", stem);
    const int guard = lockSegmentNames(dir_, true);
    if (guard < 0) return false;
    fd_ = openat(dir_, active_, O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600);
    const bool opened = fd_ >= 0 && flock(fd_, LOCK_EX | LOCK_NB) == 0;
    ::close(guard);
    if (opened && append(header_, headerSize_)) return true;
    if (fd_ >= 0) {
        // A rejected first reservation must not leave an empty active file on every restart.
        const int names = lockSegmentNames(dir_, true);
        struct stat own{}, named{};
        if (names >= 0 && fstat(fd_, &own) == 0 && own.st_size == 0 &&
            fstatat(dir_, active_, &named, AT_SYMLINK_NOFOLLOW) == 0 &&
            named.st_dev == own.st_dev && named.st_ino == own.st_ino) unlinkat(dir_, active_, 0);
        if (names >= 0) ::close(names);
    }
    return false;
}

RecoveryReport SegmentStore::recover(CancelRecovery cancel, void* context) const {
    return recoverDirectory(dir_, process_, cancel, context);
}

bool SegmentStore::unmap() {
    if (!map_) return true;
    if (munmap(map_, mapped_) != 0) return false;
    map_ = nullptr;
    mapped_ = 0;
    return true;
}

bool SegmentStore::mapWindow() {
    if (!unmap() || used_ >= max_) return false;
    base_ = used_ / window_ * window_;
    const size_t left = max_ - base_;
    const size_t n = left < window_ ? left : window_;
    struct stat st{};
    if (fstat(fd_, &st) != 0 || st.st_size < 0) return false;
    const size_t end = base_ + n;
    const uint64_t growth = end > static_cast<uint64_t>(st.st_size) ? end - st.st_size : 0;
    const int budget = reserveDisk(root_, cache_, DiskClass::Log, growth);
    if (budget < 0) return false;
    int error;
    do {
#ifdef PEBBLELOG_STORE_TEST
        error = reserve ? reserve(fd_, base_, n) : posix_fallocate(fd_, base_, n);
#else
        error = posix_fallocate(fd_, base_, n);
#endif
    } while (error == EINTR);
    ::close(budget);
    if (error != 0) { reportDiskError(error); errno = error; return false; }
    void* mapping = mmap(nullptr, n, PROT_READ | PROT_WRITE, MAP_SHARED, fd_, base_);
    if (mapping == MAP_FAILED) return false;
    map_ = static_cast<uint8_t*>(mapping);
    mapped_ = n;
    return true;
}

bool SegmentStore::append(const uint8_t* bytes, size_t n) {
    if (fd_ < 0 || n > max_ - used_) return false;
    while (n) {
        if ((!map_ || used_ - base_ == mapped_) && !mapWindow()) return false;
        const size_t offset = used_ - base_;
        const size_t available = mapped_ - offset;
        const size_t chunk = n < available ? n : available;
        memcpy(map_ + offset, bytes, chunk);
        used_ += chunk;
        bytes += chunk;
        n -= chunk;
    }
    return true;
}

bool SegmentStore::syncData(int fd, bool old) {
#ifdef PEBBLELOG_STORE_TEST
    if (syncFile) return syncFile(fd, old) == 0;
#endif
    return fdatasync(fd) == 0;
}

bool SegmentStore::syncPending() {
    uint64_t previous = 0;
    for (Pending* p = pending_; p; p = p->next) {
        if (p->through <= previous || !syncData(p->fd, true)) return false;
        previous = p->through;
    }
    return true;
}

void SegmentStore::releasePending() {
    while (pending_) {
        auto* p = pending_;
        pending_ = p->next;
        ::close(p->fd);
        free(p);
    }
    lastPending_ = nullptr;
    pendingCount_ = 0;
    pendingBytes_ = 0;
}

void SegmentStore::cleanup() {
    if (!cleanupDue_) return;
    timespec ts{};
    if (clock_gettime(CLOCK_REALTIME, &ts) != 0) return;
    const int64_t now = static_cast<int64_t>(ts.tv_sec) * 1000 + ts.tv_nsec / 1000000;
    const int lease = lockRetention(root_, true);
    if (lease < 0) {
        if (errno != EWOULDBLOCK) __atomic_fetch_add(&cleanupErrors_, 1U, __ATOMIC_RELAXED);
        return;
    }
    const auto result = pruneSegments(dir_, process_, storageLimit_, retentionDays_, now);
    ::close(lease);
    __atomic_fetch_add(&cleanupErrors_, result.errors, __ATOMIC_RELAXED);
    cleanupDue_ = result.errors != 0 || result.remainingBytes > storageLimit_;
}

bool SegmentStore::sync() {
    if (!syncPending() || (map_ && msync(map_, mapped_, MS_SYNC) != 0) ||
        !syncData(fd_, false) || fsync(dir_) != 0) return false;
    releasePending();
    cleanup();
    return true;
}

bool SegmentStore::sealFile(bool syncSize) {
    return unmap() && ftruncate(fd_, used_) == 0 && (!syncSize || syncData(fd_, false)) &&
           publishSegment(dir_, fd_, active_, sealed_);
}

bool SegmentStore::rotate() {
    // Bound the number of locked descriptors even if the host never requests a sync.
    if (pending_ && (pendingCount_ == 8 || pendingBytes_ + used_ >= storageLimit_)) {
        if (!syncPending() || fsync(dir_) != 0) return false;
        releasePending();
        cleanup();
    }
    auto* p = static_cast<Pending*>(calloc(1, sizeof(Pending)));
    if (!p) return false;
    if (!sealFile(false)) { free(p); return false; }
    p->fd = fd_;
    p->through = batch_.lastSealed();
    if (lastPending_) lastPending_->next = p;
    else pending_ = p;
    lastPending_ = p;
    ++pendingCount_;
    pendingBytes_ += used_;
    cleanupDue_ = true;
    fd_ = -1;
    used_ = base_ = 0;
    return createSegment(batch_.firstInBatch(), batch_.frameNumber());
}

bool SegmentStore::putFrame(void* context, const uint8_t* p, size_t n) {
    auto& store = *static_cast<SegmentStore*>(context);
    if (store.features_) {
        if (!format::encodeBlock(p, n, store.features_, store.block_, monotonicNanos)) return false;
        if (store.block_.compressionNanos) __atomic_fetch_add(&store.compressionNanos_, store.block_.compressionNanos, __ATOMIC_RELAXED);
        p = store.block_.data;
        n = store.block_.size;
    }
    if (n > store.max_ - store.used_ && !store.rotate()) return false;
    if (store.features_ & format::kAesGcm) {
        const uint64_t begin = monotonicNanos();
        const bool ok = format::encryptBlock(store.block_, store.header_, store.headerSize_);
        __atomic_fetch_add(&store.encryptionNanos_, monotonicNanos() - begin, __ATOMIC_RELAXED);
        if (!ok) return false;
    }
    // Publish the commit marker only after all preceding frame bytes were copied.
    return store.append(p, n - 4) && store.append(p + n - 4, 4);
}

bool SegmentStore::snapshot(SnapshotVisit visit, void* context) {
    FileLock lock(files_);
    char dirName[NAME_MAX + 1];
    return !finished_ && fd_ >= 0 && processDirectory(process_, dirName) &&
           visit(context, dirName, active_, fd_, used_);
}

WriterSink SegmentStore::sink() { return {this, write, flush, finish, committed}; }

bool SegmentStore::write(void* context, const RecordView& r) {
    auto& store = *static_cast<SegmentStore*>(context);
    FileLock lock(store.files_);
    return store.batch_.add(r, putFrame, context);
}

bool SegmentStore::flush(void* context, uint64_t target, bool synchronous) {
    auto& store = *static_cast<SegmentStore*>(context);
    FileLock lock(store.files_);
    if (!store.batch_.seal(putFrame, context) || committed(context) != target) return false;
    return synchronous ? store.sync() : (!store.map_ || msync(store.map_, store.mapped_, MS_ASYNC) == 0);
}

bool SegmentStore::finish(void* context, uint64_t target) {
    auto& store = *static_cast<SegmentStore*>(context);
    if (!flush(context, target, true)) return false;
    FileLock lock(store.files_);
    store.finished_ = true;
    return store.sealFile(true);
}

uint64_t SegmentStore::committed(void* context) {
    return static_cast<SegmentStore*>(context)->batch_.lastSealed();
}

const char* readSegmentRange(int fd, int64_t limit, format::VisitRecord visit, void* context,
                             ReadRange& range, const char* expectedStem, const char* process) {
    struct stat st{};
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode)) return "invalid_file";
    range.length = limit < 0 ? st.st_size : limit;
    if (range.length < 0 || range.length > INT32_MAX || range.length > st.st_size) return "invalid_size";
    range.verified = 0;
    const auto size = static_cast<size_t>(range.length);
    if (!size) return "truncated";
    void* map = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (map == MAP_FAILED) return "map_failed";
    const auto* bytes = static_cast<const uint8_t*>(map);
    format::Cursor cursor{};
    const char* result = nullptr;
    if (expectedStem && process) {
        format::FileInfo file{};
        size_t header = 0;
        if (format::decodeHeader(bytes, size, file, header) == format::ScanResult::Complete) {
            if (!matchesSegment(file, expectedStem, process))
                result = "identity_mismatch";
        }
    }
    if (!result) result = format::label(format::scan(bytes, size, cursor, SIZE_MAX, visit, context));
    range.verified = static_cast<int64_t>(cursor.offset);
    munmap(map, size);
    return result;
}

const char* readSealedSegment(const char* path, format::VisitRecord visit, void* context,
                              ReadRange* range, const char* stem, const char* process) {
    if (!path) return "invalid_path";
    const size_t n = strlen(path);
    if (n < 6 || strcmp(path + n - 6, ".pblog") != 0) return "not_sealed";
    const int fd = ::open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return errno == ENOENT ? "vanished" : "open_failed";
    ReadRange local;
    const char* result = readSegmentRange(fd, -1, visit, context, range ? *range : local, stem, process);
    ::close(fd);
    return result;
}

}  // namespace pebblelog
