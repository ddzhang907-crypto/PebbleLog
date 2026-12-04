#pragma once
#include "format.h"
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
    bool open(const char* privateRoot, const char* process, size_t maxFileBytes);
    WriterSink sink();
    RecoveryReport recover(CancelRecovery cancel = nullptr, void* context = nullptr) const;
    const char* name() const { return sealed_; }
    size_t length() const { return used_; }
#ifdef PEBBLELOG_STORE_TEST
    int (*reserve)(int, off_t, off_t) = nullptr;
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
    int dir_ = -1, fd_ = -1;
    char process_[NAME_MAX + 1]{}, active_[128]{}, sealed_[128]{};
    size_t max_ = 0, used_ = 0, window_ = 0, base_ = 0, mapped_ = 0;
    uint8_t* map_ = nullptr;
    format::FrameBatch batch_;
};

const char* readSealedSegment(const char* path, format::VisitRecord visit, void* context);

}  // namespace pebblelog
