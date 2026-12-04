#include "segment_store.h"
#include "retention.h"
#include <algorithm>
#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include "fixture_file.h"
#include <iterator>
#include <string>
#include <sys/stat.h>
#include <sys/wait.h>
#include <thread>
#include <unistd.h>
#include <vector>

using namespace pebblelog;
#define CHECK(e) do { if (!(e)) { std::fprintf(stderr, "line %d: %s errno=%d\n", __LINE__, #e, errno); std::abort(); } } while (false)

namespace {
constexpr size_t segment = 350 * 1024;
bool rejectOld;
unsigned oldSync, newSync;
int syncFile(int fd, bool old) {
    if (old) {
        ++oldSync;
        if (rejectOld) { errno = EIO; return -1; }
    } else ++newSync;
    return fdatasync(fd);
}
uint64_t deadline() { return monotonicNanos() + 5000000000ULL; }
std::string directory(const char* root, const char* process) {
    return std::string(root) + "/pebblelog/p-" + process;
}
std::vector<std::string> names(const std::string& dir, const std::string& suffix) {
    DIR* d = opendir(dir.c_str());
    CHECK(d);
    std::vector<std::string> result;
    while (dirent* e = readdir(d)) {
        std::string n(e->d_name);
        if (n == "." || n == ".." || n.size() < suffix.size()) continue;
        if (!n.compare(n.size() - suffix.size(), suffix.size(), suffix)) result.push_back(dir + "/" + n);
    }
    closedir(d);
    std::sort(result.begin(), result.end());
    return result;
}
void removeFixture(const std::string& dir) {
    for (const auto& n : names(dir, "")) CHECK(unlink(n.c_str()) == 0);
    CHECK(rmdir(dir.c_str()) == 0);
}

void rotating(const char* root, const char* process, bool fail) {
    std::vector<uint8_t> data(200 * 1024, 'b');
    const uint8_t tag = 't';
    const RecordView big{0,1,2,getpid(),gettid(),4,1,0,&tag,1,data.data(),data.size()};
    auto small = big;
    small.messageSize = 1;
    const auto dir = directory(root, process);
    std::vector<std::string> before;
    if (access(dir.c_str(), F_OK) == 0) before = names(dir, ".pblog");
    {
        SegmentStore store;
        CHECK(store.open(root, process, segment));
        store.syncFile = syncFile;
        oldSync = newSync = 0;
        rejectOld = fail;
        WriterQueue q;
        CHECK(q.start({16,1024 * 1024,1,4,2}, store.sink()));
        CHECK(q.offer(big) == kAccepted && q.offer(big) == kAccepted && q.offer(small) == kAccepted);
        while (q.stats().committed < 2) std::this_thread::yield();
        CHECK(q.stats().synced == 0 && oldSync == 0);
        if (before.empty()) {
            const int fd = open(dir.c_str(), O_RDONLY | O_DIRECTORY);
            CHECK(fd >= 0);
            CHECK(pruneSegments(fd, process, 1, 1, INT64_MAX / 2).removed == 0);
            close(fd);
        }
        CHECK(q.flush(true, deadline()) == (fail ? FlushResult::Failed : FlushResult::Completed));
        CHECK(oldSync == 1 && newSync == (fail ? 0U : 1U));
        CHECK(q.close(deadline()) == (fail ? FlushResult::Failed : FlushResult::Completed));
        CHECK(q.stats().synced == (fail ? 0U : 3U));
    }
    auto all = names(dir, ".pblog");
    std::vector<std::string> created;
    std::set_difference(all.begin(), all.end(), before.begin(), before.end(), std::back_inserter(created));
    CHECK(created.size() == (fail ? 1U : 2U));
    std::vector<uint64_t> seq;
    for (const auto& path : created) {
        auto visit = [](void* ctx, const RecordView& r) {
            CHECK(r.pid == getpid() && r.messageSize == (r.sequence == 3 ? 1U : 200U * 1024));
            static_cast<std::vector<uint64_t>*>(ctx)->push_back(r.sequence);
            return true;
        };
        CHECK(!strcmp(readSealedSegment(path.c_str(), visit, &seq), "complete"));
    }
    std::sort(seq.begin(), seq.end());
    CHECK(seq == (fail ? std::vector<uint64_t>{1} : std::vector<uint64_t>{1,2,3}));
}

void quotas(const char* root) {
    const char* process = "quota";
    for (int session = 0; session < 3; ++session) {
        SegmentStore store;
        CHECK(store.open(root, process, segment));
        WriterQueue q;
        CHECK(q.start({4,4096,0,0,1}, store.sink()));
        const uint8_t x = 'x';
        CHECK(q.offer({0,1,2,getpid(),gettid(),4,1,0,&x,1,&x,1}) == kAccepted);
        CHECK(q.close(deadline()) == FlushResult::Completed);
    }
    const auto dir = directory(root, process);
    auto sealed = names(dir, ".pblog");
    CHECK(sealed.size() == 3);
    const int fd = open(dir.c_str(), O_RDONLY | O_DIRECTORY);
    CHECK(fd >= 0);
    struct stat st{};
    CHECK(stat(sealed.back().c_str(), &st) == 0);
    const auto host = dir + "/pb-1-1-00000000000000000000000000000000.pblog";
    const auto duplicate = fixture::read(sealed.back().c_str());
    fixture::write(host.c_str(), duplicate.data(), duplicate.size());
    const auto quota = pruneSegments(fd, process, st.st_size, 7, 0);
    CHECK(quota.removed == 2 && quota.errors == 0 && access(sealed.back().c_str(), F_OK) == 0);
    CHECK(access(host.c_str(), F_OK) == 0);
    const auto old = pruneSegments(fd, process, UINT64_MAX, 7, INT64_MAX / 2);
    CHECK(old.removed == 1 && old.errors == 0 && access(host.c_str(), F_OK) == 0);
    close(fd);
    removeFixture(dir);
}
}  // namespace

int main() {
    alarm(60);
    char root[] = "/data/local/tmp/pebblelog-rotate-XXXXXX";
    CHECK(mkdtemp(root));
    pid_t children[2];
    const char* processes[] = {"one","two"};
    for (unsigned i = 0; i < 2; ++i) {
        children[i] = fork();
        CHECK(children[i] >= 0);
        if (!children[i]) { rotating(root, processes[i], false); _exit(0); }
    }
    for (auto child : children) {
        int status;
        CHECK(waitpid(child, &status, 0) == child && WIFEXITED(status) && WEXITSTATUS(status) == 0);
    }
    rotating(root, "failed", true);
    quotas(root);
    CHECK(names(directory(root, "one"), ".pblog").size() == 2);
    CHECK(names(directory(root, "two"), ".pblog").size() == 2);
    for (const char* p : {"one","two","failed"}) removeFixture(directory(root,p));
    CHECK(unlink((std::string(root) + "/" + kRetentionLockName).c_str()) == 0 || errno == ENOENT);
    CHECK(unlink((std::string(root) + "/.pebblelog-budget.lock").c_str()) == 0 || errno == ENOENT);
    CHECK(rmdir((std::string(root) + "/pebblelog").c_str()) == 0 && rmdir(root) == 0);
    std::puts("PASS rotation: two real processes, whole frames, pending fd durability, old fd failure, quota, expiry, identity");
}
