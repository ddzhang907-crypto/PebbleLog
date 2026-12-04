#include "engine.h"
#include "policy.h"
#include "segment_store.h"
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

namespace pebblelog {
namespace {

struct Session {
    unsigned references = 1;
    bool stopRecovery = false, storageReady = false;
    RecoveryReport recovery;
    SegmentStore store;
    WriterQueue queue;
    EngineStats stats() {
        return {queue.stats(), recovery, store.cleanupErrors(), store.compressionNanos(), store.encryptionNanos()};
    }
    static void* operator new(size_t, void* storage) noexcept { return storage; }
};
pthread_mutex_t registry = PTHREAD_MUTEX_INITIALIZER;
pthread_mutex_t starting = PTHREAD_MUTEX_INITIALIZER;
Session* current = nullptr;
int missing = kNotReady;
bool configured = false;
EngineStats last{};

class Guard {
public:
    explicit Guard(pthread_mutex_t& m, bool nonblocking = false) :
        locked(nonblocking ? pthread_mutex_trylock(&m) == 0 : pthread_mutex_lock(&m) == 0), mutex_(m) {}
    ~Guard() { if (locked) pthread_mutex_unlock(&mutex_); }
    const bool locked;
private:
    pthread_mutex_t& mutex_;
};

void release(Session* s) {
    if (s && __atomic_sub_fetch(&s->references, 1U, __ATOMIC_ACQ_REL) == 0) {
        s->~Session();
        free(s);
    }
}
struct Lease {
    Session* session = nullptr;
    int absent = kQueueFull;
    bool prepared = false;
    explicit Lease(bool nonblocking = false) {
        Guard lock(registry, nonblocking);
        if (!lock.locked) return;
        session = current;
        absent = missing;
        prepared = configured;
        if (session) __atomic_add_fetch(&session->references, 1U, __ATOMIC_RELAXED);
    }
    ~Lease() { release(session); }
};

int enqueue(Session& session, int priority, int source, uint16_t flags, const uint8_t* tag, size_t tagSize,
            const uint8_t* message, size_t messageSize, bool nonblocking) {
    timespec ts{};
    if (clock_gettime(CLOCK_REALTIME, &ts) != 0) return kUnavailable;
    const int64_t millis = static_cast<int64_t>(ts.tv_sec) * 1000 + ts.tv_nsec / 1000000;
    RecordView record{0, millis, monotonicNanos(), getpid(), gettid(), static_cast<uint8_t>(priority),
        static_cast<uint8_t>(source), flags, tag, tagSize, message, messageSize};
    return session.queue.offer(record, nullptr, nonblocking);
}

void* runRecovery(void* context) {
    auto* s = static_cast<Session*>(context);
    const auto report = s->store.recover([](void* p) {
        return __atomic_load_n(&static_cast<Session*>(p)->stopRecovery, __ATOMIC_ACQUIRE);
    }, s);
    {
        Guard lock(registry);
        s->recovery = report;
    }
    release(s);
    return nullptr;
}

void launchRecovery(Session* s) {
    pthread_attr_t attr;
    bool running = false;
    if (pthread_attr_init(&attr) == 0) {
        pthread_t worker;
        running = pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED) == 0 &&
                  pthread_create(&worker, &attr, runRecovery, s) == 0;
        pthread_attr_destroy(&attr);
    }
    if (!running) {
        {
            Guard lock(registry);
            ++s->recovery.errors;
        }
        release(s);
    }
}

bool processName(char (&name)[NAME_MAX + 1]) {
    const int fd = open("/proc/self/cmdline", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    const ssize_t n = read(fd, name, sizeof(name));
    close(fd);
    return n > 1 && name[0] && memchr(name, 0, static_cast<size_t>(n));
}
}  // namespace

void prepareEngine() {
    Guard lock(registry);
    if (!current) { missing = kNotReady; configured = true; last = {}; }
}

EngineStats engineStats() {
    Guard lock(registry);
    if (!current) return last;
    return current->stats();
}

namespace {
bool prepareIngress() {
    {
        Lease active;
        if (active.session) return !active.session->queue.stats().closing;
    }
    void* storage = malloc(sizeof(Session));
    auto* session = storage ? new(storage) Session() : nullptr;
    uint32_t records, bytes, interval;
    queueSettings(records, bytes, interval);
    const QueueLimits limits{records, bytes, records / 16 < 256 ? records / 16 : 256,
        bytes / 16 < 256 * 1024 ? bytes / 16 : 256 * 1024, 8, interval};
    if (!session || !session->queue.start(limits, session->store.sink(), true)) {
        release(session);
        Guard lock(registry);
        missing = kUnavailable;
        return false;
    }
    Guard lock(registry);
    current = session;
    return true;
}

void abortOpening(Session* session) {
    if (!session || __atomic_load_n(&session->storageReady, __ATOMIC_ACQUIRE)) return;
    session->queue.openSink(false);
    session->queue.close(monotonicNanos() + 5000000000ULL);
    Session* detached = nullptr;
    {
        Guard lock(registry);
        if (current == session) {
            last = session->stats();
            missing = kUnavailable;
            detached = current;
            current = nullptr;
        }
    }
    release(detached);
}
}  // namespace

bool startIngress() {
    Guard lock(starting);
    return prepareIngress();
}

void cancelStorageOpen() {
    Guard lock(starting);
    Lease active;
    abortOpening(active.session);
}

bool startEngine(const char* root, size_t maxFileBytes, uint64_t maxStorageBytes, uint32_t retentionDays, uint32_t features, const uint8_t* descriptor, const char* cachePath) {
    Guard lock(starting);
    if (!prepareIngress()) return false;
    Lease active;
    Session* session = active.session;
    if (!session) return false;
    if (__atomic_load_n(&session->storageReady, __ATOMIC_ACQUIRE)) return true;
    char process[NAME_MAX + 1]{};
    if (!processName(process) || !session->store.open(root, process, maxFileBytes, maxStorageBytes,
            retentionDays, features, descriptor, cachePath)) {
        abortOpening(session);
        return false;
    }
    __atomic_store_n(&session->storageReady, true, __ATOMIC_RELEASE);
    session->queue.openSink(true);
    __atomic_add_fetch(&session->references, 1U, __ATOMIC_RELAXED);
    launchRecovery(session);
    return true;
}

int admissionEngine(int priority, const uint8_t* tag, size_t tagSize) {
    Lease active;
    if (!active.session && (active.absent == kClosed || !active.prepared)) return active.absent;
    const auto out = outputsFor(priority, tag, tagSize);
    if (!out.allowed) return kFiltered;
    if (!out.storage) return out.mirror ? kAccepted : kUnavailable;
    if (!active.session) return active.absent == kUnavailable && out.mirror ? kAccepted : active.absent;
    return kAccepted;
}

int writeEngine(int priority, int source, uint16_t flags, const uint8_t* tag, size_t tagSize,
                const uint8_t* message, size_t messageSize) {
    if (priority < 2 || priority > 7 || source < 1 || source > 6 || !tag || !tagSize ||
        tagSize > kMaxTagBytes || (messageSize && !message)) return kInvalidArgument;
    Lease active;
    if (!active.session && (active.absent == kClosed || !active.prepared)) return active.absent;
    const auto outputs = outputsFor(priority, tag, tagSize);
    if (!outputs.allowed) return kFiltered;
    if (!outputs.storage || !active.session) {
        if (outputs.mirror && (!outputs.storage || active.absent == kUnavailable))
            return mirrorLog(priority, tag, tagSize, message, messageSize) ? kLogcatOnly : kUnavailable;
        return outputs.storage ? active.absent : kUnavailable;
    }
    const int result = enqueue(*active.session, priority, source, flags, tag, tagSize, message, messageSize, false);
    if (outputs.mirror && (result == kAccepted || result == kUnavailable)) {
        const bool sent = mirrorLog(priority, tag, tagSize, message, messageSize);
        if (result == kUnavailable && sent) return kLogcatOnly;
    }
    return result;
}

int writeCaptured(int priority, int source, uint16_t flags, const uint8_t* tag, size_t tagSize,
                  const uint8_t* message, size_t messageSize) {
    Lease active(true);
    if (!active.session) return active.absent;
    Outputs outputs{};
    if (!tryOutputsFor(priority, tag, tagSize, outputs)) return kQueueFull;
    if (!outputs.allowed) return kFiltered;
    if (!outputs.storage) return kUnavailable;
    return enqueue(*active.session, priority, source, flags, tag, tagSize, message, messageSize, true);
}

bool visitEngineSnapshot(SnapshotVisit visit, void* context) {
    Lease active;
    return active.session && __atomic_load_n(&active.session->storageReady, __ATOMIC_ACQUIRE) &&
           active.session->store.snapshot(visit, context);
}

FlushResult flushEngine(bool synchronous, uint64_t deadline) {
    Lease active;
    if (active.session) return active.session->queue.flush(synchronous, deadline);
    return active.absent == kClosed ? FlushResult::Closed : FlushResult::Failed;
}

FlushResult closeEngine(uint64_t deadline) {
    Lease active;
    if (!active.session) {
        Guard lock(registry);
        if (current || !configured || missing == kClosed) return FlushResult::Closed;
        missing = kClosed;
        return FlushResult::Completed;
    }
    __atomic_store_n(&active.session->stopRecovery, true, __ATOMIC_RELEASE);
    const auto result = active.session->queue.close(deadline);
    if (result == FlushResult::Completed || result == FlushResult::Failed) {
        Session* detached = nullptr;
        {
            Guard lock(registry);
            if (current == active.session) {
                detached = current;
                last = current->stats();
                current = nullptr;
                missing = kClosed;
            }
        }
        release(detached);
    }
    return result;
}
}  // namespace pebblelog
