#include "writer_queue.h"

#include <stdlib.h>
#include <string.h>
#include <time.h>

namespace pebblelog {
namespace {

thread_local WriterQueue* activeWriter = nullptr;
constexpr uint64_t kBillion = 1000000000;

struct Lock {
    pthread_mutex_t* mutex;
    explicit Lock(pthread_mutex_t& m, bool nonblocking = false) : mutex(&m) {
        if (nonblocking ? pthread_mutex_trylock(&m) != 0 : pthread_mutex_lock(&m) != 0) mutex = nullptr;
    }
    ~Lock() { if (mutex) pthread_mutex_unlock(mutex); }
};

timespec absoluteTime(uint64_t nanos) {
    if (sizeof(time_t) <= 4 && nanos / kBillion > INT32_MAX) return {INT32_MAX, 999999999};
    return {static_cast<time_t>(nanos / kBillion), static_cast<long>(nanos % kBillion)};
}
}  // namespace

uint64_t monotonicNanos() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<uint64_t>(ts.tv_sec) * kBillion + ts.tv_nsec;
}

uint64_t WriterQueue::now() const {
#ifdef PEBBLELOG_QUEUE_TEST
    if (hooks.clock) return hooks.clock();
#endif
    return monotonicNanos();
}

bool WriterQueue::start(QueueLimits limits, WriterSink sink, bool waitForSink) {
    if (ring_ || controls_ || !sink.write || !sink.flush || !limits.records || !limits.bytes ||
        !limits.controls || limits.reservedRecords > limits.records ||
        limits.reservedBytes > limits.bytes || limits.records > SIZE_MAX - limits.controls) return false;
    capacity_ = limits.records + limits.controls;
    ring_ = static_cast<Entry*>(calloc(capacity_, sizeof(Entry)));
    controls_ = static_cast<Control*>(calloc(limits.controls, sizeof(Control)));
    if (!ring_ || !controls_) return false;
    pthread_condattr_t attr;
    if (pthread_condattr_init(&attr) != 0) return false;
    condReady_ = pthread_condattr_setclock(&attr, CLOCK_MONOTONIC) == 0 &&
                 pthread_cond_init(&changed_, &attr) == 0;
    pthread_condattr_destroy(&attr);
    if (!condReady_) return false;
    limits_ = limits;
    sink_ = sink;
    waitingForSink_ = waitForSink;
    started_ = pthread_create(&worker_, nullptr, run, this) == 0;
    return started_;
}

void WriterQueue::openSink(bool success) {
    Lock lock(mutex_);
    if (!waitingForSink_) return;
    stats_.failed = !success;
    waitingForSink_ = false;
    pthread_cond_broadcast(&changed_);
}

WriterQueue::~WriterQueue() {
    if (started_) {
        {
            Lock lock(mutex_);
            stats_.closing = true;
            pthread_cond_broadcast(&changed_);
        }
        pthread_join(worker_, nullptr);
    }
    if (condReady_) pthread_cond_destroy(&changed_);
    pthread_mutex_destroy(&mutex_);
    free(controls_);
    free(ring_);
}

int WriterQueue::unavailable() const {
    if (stats_.closing) return kClosed;
    return !started_ || stats_.failed ? kUnavailable : kAccepted;
}

void WriterQueue::append(const Entry& entry) {
    ring_[(head_ + count_) % capacity_] = entry;
    ++count_;
    pthread_cond_broadcast(&changed_);
}

int WriterQueue::offer(const RecordView& input, uint64_t* acceptedSequence, bool nonblocking) {
    if (input.priority < 2 || input.priority > 7 || !input.tag || !input.tagSize ||
        (input.messageSize && !input.message)) return kInvalidArgument;
    const bool high = input.priority >= 5;
    const size_t byteLimit = limits_.bytes - (high ? 0 : limits_.reservedBytes);
    const size_t recordLimit = limits_.records - (high ? 0 : limits_.reservedRecords);
    const bool oversize = input.tagSize > byteLimit || input.messageSize > byteLimit - input.tagSize;
    uint8_t* copy = nullptr;
    if (!oversize) {
        copy = static_cast<uint8_t*>(malloc(input.tagSize + input.messageSize));
        if (!copy) return kUnavailable;
        memcpy(copy, input.tag, input.tagSize);
        if (input.messageSize) memcpy(copy + input.tagSize, input.message, input.messageSize);
    }

    uint64_t sequence;
    {
        Lock lock(mutex_, nonblocking);
        if (!lock.mutex) { free(copy); return kQueueFull; }
        int result = unavailable();
        if (result == kAccepted && (oversize || stats_.queuedRecords >= recordLimit ||
            stats_.queuedBytes > byteLimit - input.tagSize - input.messageSize)) {
            ++stats_.fullByPriority[input.priority];
            result = kQueueFull;
        }
        if (result == kAccepted && stats_.accepted == INT64_MAX) result = kUnavailable;
        sequence = stats_.accepted + 1;
#ifdef PEBBLELOG_QUEUE_TEST
        if (result == kAccepted && hooks.beforePublish &&
            !hooks.beforePublish(hooks.context, sequence)) result = kUnavailable;
#endif
        if (result != kAccepted) {
            free(copy);
            return result;
        }
        RecordView record = input;
        record.tag = copy;
        record.message = copy + record.tagSize;
        record.sequence = sequence;
        append({record, copy, SIZE_MAX});
        stats_.accepted = sequence;
        if (record.flags & kTruncated) ++stats_.truncated;
        ++stats_.queuedRecords;
        stats_.queuedBytes += record.tagSize + record.messageSize;
        if (stats_.queuedRecords > stats_.peakRecords) stats_.peakRecords = stats_.queuedRecords;
        if (stats_.queuedBytes > stats_.peakBytes) stats_.peakBytes = stats_.queuedBytes;
    }
#ifdef PEBBLELOG_QUEUE_TEST
    if (hooks.afterPublish) hooks.afterPublish(hooks.context, sequence);
#endif
    if (acceptedSequence) *acceptedSequence = sequence;
    return kAccepted;
}

void WriterQueue::release(Control& control) {
    control = {};
    --stats_.activeControls;
}

FlushResult WriterQueue::flush(bool synchronous, uint64_t deadline) {
    if (activeWriter == this) {
        if (synchronous || pthread_mutex_trylock(&mutex_) != 0) return FlushResult::Busy;
    } else {
        pthread_mutex_lock(&mutex_);
    }
    FlushResult result = FlushResult::Scheduled;
    if (stats_.closing) result = FlushResult::Closed;
    else if (!started_ || stats_.failed) result = FlushResult::Failed;
    else if (now() >= deadline) result = FlushResult::Timeout;
    else if (stats_.activeControls == limits_.controls) result = FlushResult::Busy;

    if (result != FlushResult::Scheduled) {
        pthread_mutex_unlock(&mutex_);
        return result;
    }
    size_t i = 0;
    while (controls_[i].used) ++i;
    auto& control = controls_[i];
    if (now() >= deadline) {
        pthread_mutex_unlock(&mutex_);
        return FlushResult::Timeout;
    }
    control = {true, synchronous, synchronous, false, false, stats_.accepted, 0};
    ++stats_.activeControls;
    append({{}, nullptr, i});
    if (synchronous) {
        const timespec until = absoluteTime(deadline);
        while (!control.done && now() < deadline) {
            if (pthread_cond_timedwait(&changed_, &mutex_, &until) != 0) break;
        }
        if (!control.done || control.completedAt > deadline) result = FlushResult::Timeout;
        else result = control.success ? FlushResult::Completed : FlushResult::Failed;
        control.waiting = false;
        if (control.done) release(control);
    }
    pthread_mutex_unlock(&mutex_);
    return result;
}

FlushResult WriterQueue::close(uint64_t deadline) {
    if (activeWriter == this) return FlushResult::Busy;
    Lock lock(mutex_);
    if (!started_) return FlushResult::Failed;
    const bool alreadyStopped = stopped_;
    stats_.closing = true;
    pthread_cond_broadcast(&changed_);
    const timespec until = absoluteTime(deadline);
    while (!stopped_ && now() < deadline) {
        if (pthread_cond_timedwait(&changed_, &mutex_, &until) != 0) break;
    }
    if (!stopped_ || (!alreadyStopped && stoppedAt_ > deadline)) return FlushResult::Timeout;
    return stats_.failed ? FlushResult::Failed : FlushResult::Completed;
}

QueueStats WriterQueue::stats() {
    Lock lock(mutex_);
    return stats_;
}

void* WriterQueue::run(void* queue) {
    activeWriter = static_cast<WriterQueue*>(queue);
    activeWriter->consume();
    activeWriter = nullptr;
    return nullptr;
}

void WriterQueue::consume() {
    pthread_mutex_lock(&mutex_);
    while (waitingForSink_ && !stats_.closing) pthread_cond_wait(&changed_, &mutex_);
    if (waitingForSink_) stats_.failed = true;
    const uint64_t interval = static_cast<uint64_t>(limits_.flushIntervalMillis) * 1000000;
    uint64_t lastDequeued = 0, lastFlushed = 0, due = 0;
    for (;;) {
        const bool periodic = interval && !stats_.failed && !stats_.closing && lastDequeued > lastFlushed;
        if (periodic && now() >= due) {
            pthread_mutex_unlock(&mutex_);
            const bool ok = sink_.flush(sink_.context, lastDequeued, false);
            pthread_mutex_lock(&mutex_);
            if (ok) stats_.written = stats_.committed = lastFlushed = lastDequeued;
            else stats_.failed = true;
            continue;
        }
        if (!count_) {
            if (stats_.closing) break;
            if (periodic) {
                const timespec until = absoluteTime(due);
                pthread_cond_timedwait(&changed_, &mutex_, &until);
            } else pthread_cond_wait(&changed_, &mutex_);
            continue;
        }
        const Entry item = ring_[head_];
        head_ = (head_ + 1) % capacity_;
        --count_;
        const bool healthy = !stats_.failed;
        if (item.control == SIZE_MAX) {
            --stats_.queuedRecords;
            stats_.queuedBytes -= item.record.tagSize + item.record.messageSize;
            pthread_mutex_unlock(&mutex_);
            const bool ok = healthy && sink_.write(sink_.context, item.record);
            const uint64_t stored = ok && sink_.committed ? sink_.committed(sink_.context) : item.record.sequence;
            free(item.storage);
            pthread_mutex_lock(&mutex_);
            if (ok) {
                if (interval && lastDequeued == lastFlushed) due = now() + interval;
                lastDequeued = item.record.sequence;
                stats_.written = stored;
                if (sink_.committed) stats_.committed = stored;
            }
            else stats_.failed = true;
        } else {
            auto& control = controls_[item.control];
            const uint64_t target = control.target;
            const bool sync = control.synchronous;
            pthread_mutex_unlock(&mutex_);
            const bool ok = healthy && sink_.flush(sink_.context, target, sync);
            pthread_mutex_lock(&mutex_);
            if (ok) {
                stats_.written = stats_.committed = lastFlushed = target;
                if (sync) stats_.synced = target;
            } else {
                stats_.failed = true;
            }
            control.success = ok;
            control.completedAt = now();
            control.done = true;
            if (!control.waiting) release(control);
            pthread_cond_broadcast(&changed_);
        }
    }
    const uint64_t target = stats_.accepted;
    const bool healthy = !stats_.failed;
    pthread_mutex_unlock(&mutex_);
    const bool ok = healthy && (sink_.finish ? sink_.finish(sink_.context, target) :
                                sink_.flush(sink_.context, target, true));
    pthread_mutex_lock(&mutex_);
    if (ok) stats_.written = stats_.synced = stats_.committed = target;
    else stats_.failed = true;
    stoppedAt_ = now();
    stopped_ = true;
    pthread_cond_broadcast(&changed_);
    pthread_mutex_unlock(&mutex_);
}

}  // namespace pebblelog
