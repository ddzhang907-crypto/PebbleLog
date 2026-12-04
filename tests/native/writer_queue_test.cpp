#include "writer_queue.h"

#include <atomic>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <thread>
#include <utility>
#include <vector>
#include <unistd.h>

using namespace pebblelog;
using F = FlushResult;

#define CHECK(expr) do { if (!(expr)) { std::fprintf(stderr, "line %d: %s\n", __LINE__, #expr); std::abort(); } } while (false)

namespace {
uint64_t deadline() { return monotonicNanos() + 5000000000ULL; }

struct Gate {
    std::mutex mutex;
    std::condition_variable changed;
    bool entered = false, open = false;

    void park() {
        std::unique_lock<std::mutex> lock(mutex);
        entered = true;
        changed.notify_all();
        changed.wait(lock, [&] { return open; });
    }
    void awaitEntry() {
        std::unique_lock<std::mutex> lock(mutex);
        changed.wait(lock, [&] { return entered; });
    }
    void resume() {
        std::lock_guard<std::mutex> lock(mutex);
        open = true;
        changed.notify_all();
    }
};

RecordView record(uint8_t priority, const uint8_t* value) {
    static const uint8_t tag = 'T';
    return {0, 123, 456, 88, 99, priority, 1, 2, &tag, 1, value, 1};
}
const uint8_t sample = 's';
struct Observed { uint64_t sequence; uint8_t priority, value; };
struct Sink {
    WriterQueue* queue = nullptr;
    uint64_t parkAt = 0, failAt = 0;
    bool parkFlush = false, failFlush = false, selfFlush = false;
    Gate gate, selfFinished;
    std::vector<Observed> records;
    std::vector<std::pair<uint64_t, bool>> barriers;
    F selfSync{}, selfAsync{};

    WriterSink callbacks() { return {this, write, flush}; }
    static bool write(void* context, const RecordView& r) {
        auto& sink = *static_cast<Sink*>(context);
        if (r.sequence == sink.parkAt) sink.gate.park();
        if (r.sequence == sink.failAt) return false;
        CHECK(r.wallMillis == 123 && r.elapsedNanos == 456 && r.pid == 88 && r.tid == 99);
        CHECK(r.source == 1 && r.flags == 2 && r.tagSize == 1 && *r.tag == 'T' && r.messageSize == 1);
        sink.records.push_back({r.sequence, r.priority, *r.message});
        if (sink.selfFlush && r.sequence == 1) {
            const size_t occupied = sink.queue->stats().activeControls;
            sink.selfSync = sink.queue->flush(true, deadline());
            CHECK(sink.queue->stats().activeControls == occupied);
            sink.selfAsync = sink.queue->flush(false, deadline());
            sink.selfFinished.park();
        }
        return true;
    }
    static bool flush(void* context, uint64_t n, bool sync) {
        auto& sink = *static_cast<Sink*>(context);
        if (sink.parkFlush) sink.gate.park();
        sink.barriers.emplace_back(n, sync);
        CHECK(n == sink.records.size());
        return !sink.failFlush;
    }
};
constexpr QueueLimits standard{2048, 32768, 8, 256, 1};

void backpressure(QueueLimits limits) {
    Sink sink;
    WriterQueue q;
    sink.parkAt = 1;
    CHECK(q.start(limits, sink.callbacks()));
    CHECK(q.offer(record(4, &sample)) == kAccepted);
    sink.gate.awaitEntry();
    uint8_t value = 'X';
    CHECK(q.offer(record(4, &value)) == kAccepted);
    value = 'Y';
    CHECK(q.offer(record(5, &value)) == kAccepted);
    CHECK(q.offer(record(3, &value)) == kQueueFull);
    CHECK(q.offer(record(6, &value)) == kAccepted);
    CHECK(q.offer(record(5, &value)) == kAccepted);
    CHECK(q.offer(record(7, &value)) == kQueueFull);
    CHECK(q.flush(false, deadline()) == F::Scheduled);
    CHECK(q.flush(false, deadline()) == F::Busy);
    auto s = q.stats();
    CHECK(s.accepted == 5 && s.written == 0 && s.queuedBytes == 8 && s.queuedRecords == 4);
    CHECK(s.activeControls == 1 && s.fullByPriority[3] == 1 && s.fullByPriority[7] == 1);
    CHECK(s.peakRecords == 4 && s.peakBytes == 8);
    sink.gate.resume();
    CHECK(q.close(deadline()) == F::Completed);
    CHECK(q.offer(record(4, &value)) == kClosed);
    CHECK(q.stats().peakRecords == 4 && q.stats().peakBytes == 8);
    const uint8_t levels[] = {4, 4, 5, 6, 5};
    CHECK(sink.records.size() == 5 && sink.records[1].value == 'X');
    for (size_t i = 0; i < 5; ++i) {
        CHECK(sink.records[i].sequence == i + 1 && sink.records[i].priority == levels[i]);
    }
    CHECK(sink.barriers.size() == 2 && sink.barriers[0].first == 5 && !sink.barriers[0].second);
    CHECK(sink.barriers[1].first == 5 && sink.barriers[1].second && q.stats().synced == 5);
}

void interleavings() {
    Sink sink;
    WriterQueue q;
    Gate prepared, published;
    q.hooks.context = &published;
    q.hooks.afterPublish = [](void* p, uint64_t n) { if (n == 1) static_cast<Gate*>(p)->park(); };
    sink.parkAt = 2;
    CHECK(q.start(standard, sink.callbacks()));
    std::thread a([&] {
        auto input = record(4, &sample);
        prepared.park();
        CHECK(q.offer(input) == kAccepted);
    });
    prepared.awaitEntry();
    std::thread b([&] { CHECK(q.offer(record(4, &sample)) == kAccepted); });
    published.awaitEntry();
    CHECK(q.flush(true, deadline()) == F::Completed);
    prepared.resume();
    sink.gate.awaitEntry();
    CHECK(q.stats().synced == 1 && q.stats().accepted == 2);
    published.resume();
    sink.gate.resume();
    a.join();
    b.join();
    CHECK(q.close(deadline()) == F::Completed);

    struct Publication { Gate selected; std::atomic<bool> reject{true}; } publication;
    Sink other;
    WriterQueue second;
    second.hooks.context = &publication;
    second.hooks.beforePublish = [](void* p, uint64_t proposed) {
        auto& hooks = *static_cast<Publication*>(p);
        if (hooks.reject.exchange(false)) return false;
        if (proposed == 1) hooks.selected.park();
        return true;
    };
    CHECK(second.start(standard, other.callbacks()));
    uint64_t sequence = 100;
    CHECK(second.offer(record(4, &sample), &sequence) == kUnavailable && sequence == 100);
    std::thread producer([&] { CHECK(second.offer(record(4, &sample), &sequence) == kAccepted); });
    publication.selected.awaitEntry();
    std::atomic<bool> requested{false};
    std::thread barrier([&] { requested = true; CHECK(second.flush(true, deadline()) == F::Completed); });
    while (!requested.load()) std::this_thread::yield();
    publication.selected.resume();
    producer.join();
    barrier.join();
    CHECK(sequence == 1 && other.barriers.front().first == 1);
    CHECK(second.close(deadline()) == F::Completed);
}

std::atomic<uint64_t> ticks{0};
void timeouts() {
    Sink sink;
    WriterQueue q;
    sink.parkFlush = true;
    q.hooks.clock = []() -> uint64_t { return ++ticks; };
    CHECK(q.start(standard, sink.callbacks()));
    CHECK(q.flush(true, 2) == F::Timeout && q.stats().activeControls == 0);
    // No entry was published. Switching clocks here precedes the first worker callback.
    q.hooks.clock = nullptr;
    CHECK(q.flush(true, monotonicNanos() + 100000000) == F::Timeout);
    sink.gate.awaitEntry();
    CHECK(q.stats().activeControls == 1 && q.flush(false, deadline()) == F::Busy);
    sink.gate.resume();
    while (q.stats().activeControls) std::this_thread::yield();
    CHECK(q.flush(true, deadline()) == F::Completed && sink.barriers.size() == 2);
    CHECK(q.close(deadline()) == F::Completed);
}

void selfCalls(bool occupied) {
    Sink sink;
    WriterQueue q;
    sink.parkAt = 1;
    sink.selfFlush = true;
    sink.queue = &q;
    CHECK(q.start(standard, sink.callbacks()));
    CHECK(q.offer(record(4, &sample)) == kAccepted);
    sink.gate.awaitEntry();
    if (occupied) CHECK(q.flush(false, deadline()) == F::Scheduled);
    sink.gate.resume();
    sink.selfFinished.awaitEntry();
    sink.selfFinished.resume();
    while (q.stats().written == 0 || q.stats().activeControls) std::this_thread::yield();
    CHECK(sink.selfSync == F::Busy && sink.selfAsync == (occupied ? F::Busy : F::Scheduled));
    CHECK(q.flush(true, deadline()) == F::Completed);
    CHECK(q.close(deadline()) == F::Completed);
}

void failures(bool failFlush) {
    Sink sink;
    WriterQueue q;
    sink.parkAt = 1;
    sink.failAt = failFlush ? 0 : 2;
    sink.failFlush = failFlush;
    CHECK(q.start(standard, sink.callbacks()));
    for (int i = 0; i < 3; ++i) CHECK(q.offer(record(4, &sample)) == kAccepted);
    sink.gate.awaitEntry();
    CHECK(q.flush(false, deadline()) == F::Scheduled);
    sink.gate.resume();
    while (q.stats().activeControls) std::this_thread::yield();
    CHECK(q.offer(record(4, &sample)) == kUnavailable);
    CHECK(q.flush(true, deadline()) == F::Failed && q.close(deadline()) == F::Failed);
    const auto s = q.stats();
    CHECK(s.failed && s.written == (failFlush ? 3U : 1U) && s.committed == 0 && s.synced == 0);
}

void periodicAndClose() {
    Sink sink;
    WriterQueue q;
    auto limits = standard;
    limits.flushIntervalMillis = 10;
    CHECK(q.start(limits, sink.callbacks()));
    CHECK(q.offer(record(4, &sample)) == kAccepted);
    while (q.stats().committed == 0) std::this_thread::yield();
    CHECK(q.stats().synced == 0 && q.flush(true, deadline()) == F::Completed);
    CHECK(q.close(deadline()) == F::Completed);

    Sink blocked;
    WriterQueue closing;
    blocked.parkAt = 1;
    CHECK(closing.start(standard, blocked.callbacks()));
    CHECK(closing.offer(record(4, &sample)) == kAccepted);
    blocked.gate.awaitEntry();
    CHECK(closing.close(monotonicNanos()) == F::Timeout);
    CHECK(closing.offer(record(4, &sample)) == kClosed && closing.flush(true, deadline()) == F::Closed);
    std::thread waiter([&] { CHECK(closing.close(deadline()) == F::Completed); });
    blocked.gate.resume();
    waiter.join();
    CHECK(closing.close(deadline()) == F::Completed && closing.stats().synced == 1);
}

void opening(bool succeeds) {
    Sink sink;
    WriterQueue q;
    CHECK(q.start({2, 64, 0, 0, 2}, sink.callbacks(), true));
    uint8_t first = 1, second = 2;
    CHECK(q.offer(record(4, &first)) == kAccepted && q.offer(record(4, &second)) == kAccepted);
    CHECK(q.offer(record(4, &first)) == kQueueFull);
    CHECK(q.stats().accepted == 2 && q.stats().written == 0);
    q.openSink(succeeds);
    CHECK(q.close(deadline()) == (succeeds ? F::Completed : F::Failed));
    CHECK(sink.records.size() == (succeeds ? 2U : 0U));
    if (succeeds) CHECK(sink.records[0].value == 1 && sink.records[1].value == 2 && q.stats().synced == 2);
    else CHECK(q.stats().failed && q.stats().synced == 0);
}

void producers() {
    Sink sink;
    WriterQueue q;
    CHECK(q.start(standard, sink.callbacks()));
    std::vector<std::thread> threads;
    for (int p = 0; p < 4; ++p) threads.emplace_back([&, p] {
        for (size_t i = 0; i < 128; ++i) {
            uint8_t value = static_cast<uint8_t>(p);
            CHECK(q.offer(record(3, &value)) == kAccepted);
        }
    });
    for (auto& t : threads) t.join();
    CHECK(q.close(deadline()) == F::Completed && q.stats().synced == 512);
    size_t counts[4]{};
    for (size_t i = 0; i < sink.records.size(); ++i) {
        const auto& r = sink.records[i];
        CHECK(r.sequence == i + 1 && r.value < 4);
        ++counts[r.value];
    }
    for (size_t n : counts) CHECK(n == 128);
}
}  // namespace

int main() {
    alarm(45);
    backpressure({4, 64, 2, 2, 1});
    backpressure({32, 8, 2, 4, 1});
    backpressure({4, 8, 2, 4, 1});
    interleavings();
    timeouts();
    selfCalls(false);
    selfCalls(true);
    failures(false);
    failures(true);
    periodicAndClose();
    opening(true);
    opening(false);
    producers();
    std::puts("PASS writer queue: quotas x3, publication, barriers, deadlines, self-flush x2, failures x2, 4 producers");
}
