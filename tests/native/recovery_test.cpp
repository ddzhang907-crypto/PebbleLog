#include "segment_store.h"
#include <cerrno>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <fstream>
#include <iterator>
#include <string>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

using namespace pebblelog;
#define CHECK(e) do { if (!(e)) { std::fprintf(stderr, "line %d: %s errno=%d\n", __LINE__, #e, errno); std::abort(); } } while (false)

namespace {
int notice;
char crashName[128];
uint64_t deadline() { return monotonicNanos() + 5000000000ULL; }

void waitForKill() {
    CHECK(write(notice, crashName, sizeof(crashName)) == static_cast<ssize_t>(sizeof(crashName)));
    for (;;) pause();
}

void child(const char* root, bool torn) {
    SegmentStore store;
    CHECK(store.open(root, "recovery", 1024 * 1024));
    snprintf(crashName, sizeof(crashName), "%s", store.name());
    WriterQueue q;
    CHECK(q.start({8,1024 * 1024,0,0,1}, store.sink()));
    const uint8_t tag[] = "tag";
    const uint8_t message[] = "before-kill";
    RecordView r{0,124,456,getpid(),gettid(),4,1,0,tag,3,message,sizeof(message)-1};
    CHECK(q.offer(r) == kAccepted && q.flush(true, deadline()) == FlushResult::Completed);
    if (!torn) waitForKill();
    store.reserve = [](int, off_t, off_t) -> int { waitForKill(); return ENOSPC; };
    std::vector<uint8_t> large(kMaxMessageBytes, 'x');
    r.message = large.data();
    r.messageSize = large.size();
    CHECK(q.offer(r) == kAccepted);
    for (;;) pause();
}

std::vector<uint8_t> load(const std::string& file) {
    std::ifstream stream(file, std::ios::binary);
    CHECK(stream.good());
    return {std::istreambuf_iterator<char>(stream),std::istreambuf_iterator<char>()};
}
void recover(bool torn) {
    char root[] = "/data/local/tmp/pebblelog-recovery-XXXXXX";
    CHECK(mkdtemp(root));
    int pipeFd[2];
    CHECK(pipe(pipeFd) == 0);
    const pid_t pid = fork();
    CHECK(pid >= 0);
    if (!pid) {
        close(pipeFd[0]);
        notice = pipeFd[1];
        child(root, torn);
        _exit(3);
    }
    close(pipeFd[1]);
    char name[128]{};
    CHECK(read(pipeFd[0], name, sizeof(name)) == static_cast<ssize_t>(sizeof(name)));
    close(pipeFd[0]);
    CHECK(kill(pid, SIGKILL) == 0);
    int status;
    CHECK(waitpid(pid, &status, 0) == pid && WIFSIGNALED(status) && WTERMSIG(status) == SIGKILL);
    const std::string dir = std::string(root) + "/pebblelog/p-recovery/";
    const std::string stem = std::string(name).substr(0, strlen(name) - 6);
    const std::string active = dir + stem + ".active";
    const auto original = load(active);
    const std::string foreign = dir + "pb-1-1-00000000000000000000000000000001.active";
    { std::ofstream host(foreign); host << "unknown-format"; }
    const auto foreignBytes = load(foreign);
    std::string current;
    {
        SegmentStore live;
        CHECK(live.open(root, "recovery", 1024 * 1024));
        const std::string sealed = dir + stem + (torn ? ".partial.pblog" : ".pblog");
        { std::ofstream occupied(sealed); occupied << "existing"; }
        const auto occupied = load(sealed);
        CHECK(live.recover().errors == 1 && load(sealed) == occupied && access(active.c_str(), F_OK) == 0);
        CHECK(unlink(sealed.c_str()) == 0);
        const auto report = live.recover();
        CHECK(report.finished && report.errors == 0 && report.unknown == 1 && report.busy == 1);
        CHECK(report.recovered == (torn ? 0U : 1U) && report.partial == (torn ? 1U : 0U));
        CHECK(load(foreign) == foreignBytes && access(active.c_str(), F_OK) != 0);
        const auto restored = load(sealed);
        if (torn) CHECK(restored == original);
        else CHECK(restored.size() < original.size());
        size_t records = 0;
        auto visitor = [](void* context, const RecordView& r) {
            ++*static_cast<size_t*>(context);
            CHECK(r.sequence == 1 && r.messageSize == 11 && !memcmp(r.message, "before-kill", 11));
            return true;
        };
        CHECK(!strcmp(readSealedSegment(sealed.c_str(), visitor, &records), torn ? "truncated" : "complete"));
        CHECK(records == 1);
        const uint8_t value = 'x';
        WriterQueue next;
        CHECK(next.start({8,1024,0,0,1}, live.sink()));
        CHECK(next.offer({0,1,2,getpid(),gettid(),4,1,0,&value,1,&value,1}) == kAccepted);
        CHECK(next.close(deadline()) == FlushResult::Completed && next.stats().synced == 1);
        current = dir + live.name();
        CHECK(unlink(sealed.c_str()) == 0);
    }
    CHECK(!strcmp(readSealedSegment(current.c_str(), nullptr, nullptr), "complete"));
    CHECK(unlink(current.c_str()) == 0 && unlink(foreign.c_str()) == 0);
    CHECK(unlink((dir + kSegmentLockName).c_str()) == 0 && rmdir(dir.c_str()) == 0);
    CHECK(unlink((std::string(root) + "/" + kRetentionLockName).c_str()) == 0 || errno == ENOENT);
    CHECK(unlink((std::string(root) + "/.pebblelog-budget.lock").c_str()) == 0 || errno == ENOENT);
    CHECK(rmdir((std::string(root) + "/pebblelog").c_str()) == 0 && rmdir(root) == 0);
}
}  // namespace

int main() {
    alarm(45);
    recover(false);
    recover(true);
    std::puts("PASS recovery: actual SIGKILL at idle and mid-frame, locked and foreign files, raw corrupt tail, restart");
}
