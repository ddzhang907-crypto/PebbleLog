#include "segment_store.h"
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <fstream>
#include <iterator>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

using namespace pebblelog;
#define CHECK(expr) do { if (!(expr)) { std::fprintf(stderr, "line %d: %s, errno=%d\n", __LINE__, #expr, errno); std::abort(); } } while (false)

namespace {
pid_t producer;
bool denyExtension;
int extensions;
int reserve(int fd, off_t pos, off_t length) {
    CHECK(gettid() != producer && pos > 0);
    ++extensions;
    return denyExtension ? ENOSPC : posix_fallocate(fd, pos, length);
}
size_t openDescriptors() {
    DIR* dir = opendir("/proc/self/fd");
    CHECK(dir);
    size_t n = 0;
    while (readdir(dir)) ++n;
    closedir(dir);
    return n;
}
uint64_t deadline() { return monotonicNanos() + 5000000000ULL; }
void one(bool fail) {
    char root[] = "/data/local/tmp/pebblelog-store-XXXXXX";
    CHECK(mkdtemp(root));
    const std::string dir = std::string(root) + "/pebblelog/p-host%3aaux/";
    std::string name;
    const size_t descriptors = openDescriptors();
    const uint8_t tag[] = "test";
    std::vector<uint8_t> large(kMaxMessageBytes, 'x');
    const RecordView small{0,12000,5000,getpid(),gettid(),4,1,0,tag,4,tag,4};
    RecordView big = small;
    big.message = large.data();
    big.messageSize = large.size();
    {
        SegmentStore store;
        CHECK(store.open(root, "host:aux", 1024 * 1024));
        store.reserve = reserve;
        producer = gettid();
        denyExtension = fail;
        extensions = 0;
        WriterQueue queue;
        CHECK(queue.start({10,1024 * 1024,1,16,2}, store.sink()));
        CHECK(queue.offer(small) == kAccepted);
        CHECK(queue.flush(true, deadline()) == FlushResult::Completed);
        name = store.name();
        CHECK(queue.stats().synced == 1);
        CHECK(queue.offer(big) == kAccepted);
        CHECK(queue.close(deadline()) == (fail ? FlushResult::Failed : FlushResult::Completed));
        CHECK(extensions > 0 && queue.stats().synced == (fail ? 1U : 2U));
    }
    CHECK(openDescriptors() == descriptors);
    if (fail) name.replace(name.size() - 6, 6, ".active");
    const auto path = dir + name;
    struct stat st{};
    CHECK(stat(path.c_str(), &st) == 0 && (st.st_mode & 0777) == 0600);
    std::ifstream stream(path, std::ios::binary);
    CHECK(stream.good());
    std::vector<uint8_t> bytes{std::istreambuf_iterator<char>(stream),std::istreambuf_iterator<char>()};
    stream.close();
    format::Cursor cursor{};
    size_t count = 0;
    auto visit = [](void* ctx, const RecordView& r) {
        auto& seen = *static_cast<size_t*>(ctx);
        CHECK(r.sequence == ++seen && r.pid == getpid() && r.tid == gettid());
        CHECK(r.wallMillis == 12000 && r.elapsedNanos == 5000 && r.priority == 4 && r.source == 1);
        CHECK(r.tagSize == 4 && !memcmp(r.tag, "test", 4));
        if (seen == 1) CHECK(r.messageSize == 4 && !memcmp(r.message, "test", 4));
        else {
            CHECK(r.messageSize == kMaxMessageBytes);
            for (size_t i = 0; i < r.messageSize; ++i) CHECK(r.message[i] == 'x');
        }
        return true;
    };
    const auto result = format::scan(bytes.data(), bytes.size(), cursor, SIZE_MAX, visit, &count);
    CHECK(result == (fail ? format::ScanResult::Truncated : format::ScanResult::Complete));
    CHECK(count == (fail ? 1U : 2U));
    CHECK(fail ? cursor.offset < bytes.size() : cursor.offset == bytes.size());
    CHECK(unlink(path.c_str()) == 0 && unlink((dir + kSegmentLockName).c_str()) == 0 && rmdir(dir.c_str()) == 0);
    CHECK(unlink((std::string(root) + "/" + kRetentionLockName).c_str()) == 0 || errno == ENOENT);
    CHECK(unlink((std::string(root) + "/.pebblelog-budget.lock").c_str()) == 0 || errno == ENOENT);
    CHECK(rmdir((std::string(root) + "/pebblelog").c_str()) == 0 && rmdir(root) == 0);
}
void writeInterchange(const char* root) {
    SegmentStore store;
    CHECK(store.open(root, "roundtrip", 350 * 1024));
    WriterQueue queue;
    CHECK(queue.start({8,1024 * 1024,0,0,1}, store.sink()));
    const uint8_t tag[] = "page";
    const uint8_t small[] = {'A', 0, 'B'};
    std::vector<uint8_t> large(200 * 1024, 'x');
    for (int i = 1; i <= 4; ++i) {
        const bool big = i == 2 || i == 3;
        const RecordView r{0, sysconf(_SC_PAGESIZE), static_cast<uint64_t>(9000 + i),
            getpid(), gettid(), 4, 2, 0, tag, 4, big ? large.data() : small, big ? large.size() : sizeof(small)};
        CHECK(queue.offer(r) == kAccepted);
    }
    CHECK(queue.flush(true, deadline()) == FlushResult::Completed && queue.stats().synced == 4);
    CHECK(queue.close(deadline()) == FlushResult::Completed);
}

struct Interchange { long sourcePage; unsigned seen = 0; };
bool compare(void* context, const RecordView& r) {
    auto& check = *static_cast<Interchange*>(context);
    CHECK(r.sequence >= 1 && r.sequence <= 4 && r.wallMillis == check.sourcePage);
    const unsigned bit = 1U << (r.sequence - 1);
    CHECK(!(check.seen & bit) && r.elapsedNanos == 9000 + r.sequence);
    check.seen |= bit;
    CHECK(r.pid > 0 && r.tid > 0 && r.tagSize == 4 && !memcmp(r.tag, "page", 4));
    CHECK(r.priority == 4 && r.source == 2 && !r.flags);
    if (r.sequence == 2 || r.sequence == 3) {
        CHECK(r.messageSize == 200 * 1024);
        for (size_t i = 0; i < r.messageSize; ++i) CHECK(r.message[i] == 'x');
    } else CHECK(r.messageSize == 3 && !memcmp(r.message, "A\0B", 3));
    return true;
}
}  // namespace

int main(int argc, char** argv) {
    alarm(40);
    if (argc == 3 && !strcmp(argv[1], "--write-pages")) {
        writeInterchange(argv[2]);
        return 0;
    }
    if (argc == 5 && !strcmp(argv[1], "--read-pages")) {
        Interchange state{atol(argv[2])};
        for (int i = 3; i < argc; ++i) {
            ReadRange range;
            CHECK(!strcmp(readSealedSegment(argv[i], compare, &state, &range), "complete"));
            CHECK(range.length == range.verified && range.length > 200 * 1024);
        }
        CHECK(state.seen == 15);
        std::printf("PASS source_page=%ld reader_page=%ld files=2 records=4\n", state.sourcePage, sysconf(_SC_PAGESIZE));
        return 0;
    }
    CHECK(argc == 1);
    one(false);
    one(true);
    std::puts("PASS mmap: app-private mode, worker-only growth, across windows, reopen, ENOSPC prefix, descriptor balance");
}
