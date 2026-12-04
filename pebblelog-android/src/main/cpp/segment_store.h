#pragma once
#include "format.h"
#include "engine.h"
#include "recovery.h"
#include "writer_queue.h"
#include <limits.h>
#include <sys/types.h>

namespace pebblelog {

class SegmentStore {
public:
    SegmentStore() = default;
    ~SegmentStore();
    SegmentStore(const SegmentStore&) = delete;
    SegmentStore& operator=(const SegmentStore&) = delete;
    bool open(const char* privateRoot, const char* process, size_t maxFileBytes,
              uint64_t maxStorageBytes = 64 * 1024 * 1024, uint32_t retentionDays = 7, uint32_t features = 0, const uint8_t* descriptor = nullptr, const char* cachePath = nullptr);
    WriterSink sink();
    bool snapshot(SnapshotVisit visit, void* context);
    uint64_t compressionNanos() const { return __atomic_load_n(&compressionNanos_, __ATOMIC_RELAXED); }
    uint64_t encryptionNanos() const { return __atomic_load_n(&encryptionNanos_, __ATOMIC_RELAXED); }
    uint32_t cleanupErrors() const { return __atomic_load_n(&cleanupErrors_, __ATOMIC_RELAXED); }
    RecoveryReport recover(CancelRecovery cancel = nullptr, void* context = nullptr) const;
    const char* name() const { return sealed_; }
    size_t length() const { return used_; }
#ifdef PEBBLELOG_STORE_TEST
    int (*reserve)(int, off_t, off_t) = nullptr;
    int (*syncFile)(int, bool oldSegment) = nullptr;
#endif

private:
    static bool write(void*, const RecordView&);
    static bool flush(void*, uint64_t target, bool synchronous);
    static bool finish(void*, uint64_t target);
    static bool putFrame(void*, const uint8_t*, size_t);
    static uint64_t committed(void*);
    bool append(const uint8_t* data, size_t n);
    bool mapWindow();
    bool unmap();
    bool sync();
    bool createSegment(uint64_t first, uint64_t frame);
    bool rotate();
    bool sealFile(bool syncSize);
    bool syncPending();
    bool syncData(int fd, bool old);
    void releasePending();
    void cleanup();
    struct Pending { int fd; uint64_t through; Pending* next; };
    Pending* pending_ = nullptr;
    Pending* lastPending_ = nullptr;
    size_t pendingCount_ = 0;
    uint64_t storageLimit_ = 0, pendingBytes_ = 0;
    uint32_t retentionDays_ = 0;
    bool cleanupDue_ = false;
    uint32_t cleanupErrors_ = 0;
    uint64_t compressionNanos_ = 0, encryptionNanos_ = 0;
    int root_ = -1, cache_ = -1, dir_ = -1, fd_ = -1;
    char process_[NAME_MAX + 1]{}, active_[128]{}, sealed_[128]{};
    size_t max_ = 0, used_ = 0, window_ = 0, base_ = 0, mapped_ = 0;
    uint8_t* map_ = nullptr;
    pthread_mutex_t files_ = PTHREAD_MUTEX_INITIALIZER;
    bool finished_ = false;
    uint32_t features_ = 0;
    uint8_t descriptor_[format::kDescriptorBytes]{}, header_[format::kMaxHeader]{};
    size_t headerSize_ = 0;
    format::Block block_;
    format::FrameBatch batch_;
};

struct ReadRange { int64_t length = -1, verified = -1; };
const char* readSegmentRange(int fd, int64_t limit, format::VisitRecord visit, void* context,
                             ReadRange& range, const char* expectedStem = nullptr, const char* process = nullptr);
const char* readSealedSegment(const char* path, format::VisitRecord visit, void* context,
                              ReadRange* range = nullptr, const char* stem = nullptr, const char* process = nullptr);

}  // namespace pebblelog
