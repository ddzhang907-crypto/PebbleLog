#pragma once

#include "write_result.h"
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>

namespace pebblelog {

struct RecordView {
    uint64_t sequence;
    int64_t wallMillis;
    uint64_t elapsedNanos;
    int32_t pid;
    int32_t tid;
    uint8_t priority;
    uint8_t source;
    uint16_t flags;
    const uint8_t* tag;
    size_t tagSize;
    const uint8_t* message;
    size_t messageSize;
};

struct QueueLimits {
    size_t records, bytes, reservedRecords, reservedBytes, controls;
};

struct WriterSink {
    void* context;
    bool (*write)(void*, const RecordView&);
    bool (*flush)(void*, uint64_t target, bool sync);
};

enum class FlushResult { Completed, Scheduled, Busy, Timeout, Closed, Failed };

struct QueueStats {
    uint64_t accepted, written, committed, synced;
    uint64_t fullByPriority[8];
    size_t queuedRecords, queuedBytes, activeControls;
    bool failed, closing;
};

uint64_t monotonicNanos();

class WriterQueue {
public:
    WriterQueue() = default;
    ~WriterQueue();
    WriterQueue(const WriterQueue&) = delete;
    WriterQueue& operator=(const WriterQueue&) = delete;

    // Start once before sharing. Destroy only after all external callers have left.
    bool start(QueueLimits limits, WriterSink sink);
    int offer(const RecordView& record, uint64_t* acceptedSequence = nullptr);
    FlushResult flush(bool synchronous, uint64_t deadlineNanos);
    FlushResult close(uint64_t deadlineNanos);
    QueueStats stats();

#ifdef PEBBLELOG_QUEUE_TEST
    struct Hooks {
        void* context;
        bool (*beforePublish)(void*, uint64_t proposed);
        void (*afterPublish)(void*, uint64_t accepted);
        uint64_t (*clock)();
    } hooks{};
#endif

private:
    struct Entry {
        RecordView record;
        uint8_t* storage;
        size_t control; // SIZE_MAX for data.
    };
    struct Control {
        bool used, waiting, synchronous, done, success;
        uint64_t target, completedAt;
    };
    static void* run(void* queue);
    void consume();
    uint64_t now() const;
    void append(const Entry& entry);
    void release(Control& control);
    int unavailable() const;

    pthread_mutex_t mutex_ = PTHREAD_MUTEX_INITIALIZER;
    pthread_cond_t changed_{};
    pthread_t worker_{};
    bool started_ = false, stopped_ = false, condReady_ = false;
    QueueLimits limits_{};
    WriterSink sink_{};
    QueueStats stats_{};
    Entry* ring_ = nullptr;
    Control* controls_ = nullptr;
    size_t capacity_ = 0, head_ = 0, count_ = 0;
};

}  // namespace pebblelog
