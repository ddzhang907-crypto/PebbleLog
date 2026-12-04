#include "storage_budget.h"
#include "recovery.h"
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <string>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

using namespace pebblelog;
#define CHECK(x) do { if (!(x)) { fprintf(stderr, "FAIL %d %s errno=%d\n", __LINE__, #x, errno); abort(); } } while (0)

static void create(const std::string& path, size_t length) {
    int fd = open(path.c_str(), O_CREAT | O_EXCL | O_WRONLY, 0600);
    CHECK(fd >= 0 && ftruncate(fd, length) == 0 && close(fd) == 0);
}

int main() {
    char path[] = "/data/local/tmp/pebblelog-budget-XXXXXX";
    CHECK(mkdtemp(path));
    std::string root(path), logs = root + "/pebblelog", process = logs + "/p-test";
    std::string cache = root + "/cache", exports = cache + "/pebblelog-exports";
    for (const auto& dir : {logs, process, cache, exports}) CHECK(mkdir(dir.c_str(), 0700) == 0);
    const int r = open(path, O_RDONLY | O_DIRECTORY), c = open(cache.c_str(), O_RDONLY | O_DIRECTORY);
    CHECK(r >= 0 && c >= 0);
    const DiskLimits caps{1024, 300, 600, 200};
    const auto unknown = process + "/host-data";
    const auto damage = process + "/pb-0-1-00000000000000000000000000000000.partial.pblog";
    create(unknown, 220);
    create(damage, 80);
    const auto export1 = exports + "/pb-export-11111111-1111-1111-1111-111111111111.jsonl";
    const auto export2 = exports + "/pb-export-22222222-2222-2222-2222-222222222222.jsonl";
    create(export1, 0);
    create(export2, 0);
    int pipefd[2];
    CHECK(pipe(pipefd) == 0);
    pid_t child = fork();
    CHECK(child >= 0);
    if (!child) {
        close(pipefd[1]);
        char tick;
        CHECK(read(pipefd[0], &tick, 1) == 1);
        int guard = reserveDisk(r, c, DiskClass::Export, 400, caps);
        if (guard < 0) _exit(lastDiskReason() == DiskReason::ExportLimit ? 2 : 3);
        CHECK(truncate(export2.c_str(), 400) == 0);
        close(guard);
        _exit(0);
    }
    close(pipefd[0]);
    CHECK(write(pipefd[1], "x", 1) == 1);
    close(pipefd[1]);
    int guard = reserveDisk(r, c, DiskClass::Export, 400, caps);
    if (guard >= 0) { CHECK(truncate(export1.c_str(), 400) == 0); close(guard); }
    int status;
    CHECK(waitpid(child, &status, 0) == child && WIFEXITED(status));
    CHECK(guard >= 0 ? WEXITSTATUS(status) == 2 : WEXITSTATUS(status) == 0);
    DiskUsage u;
    CHECK(diskUsage(r, c, u) && u.total == 700 && u.bytes[2] == 400 && u.bytes[3] == 80 && u.bytes[4] == 220);
    int lease = lockRetention(r, false);
    CHECK(lease >= 0 && reserveDisk(r, c, DiskClass::Log, 325, caps) < 0 && lastDiskReason() == DiskReason::TotalLimit);
    CHECK(reserveDisk(r, c, DiskClass::Diagnostic, 301, caps) < 0 && lastDiskReason() == DiskReason::DiagnosticLimit);
    close(lease);
    CHECK(truncate(damage.c_str(), 201) == 0);
    CHECK(reserveDisk(r, c, DiskClass::Log, 1, caps) < 0 && lastDiskReason() == DiskReason::DamagedLimit);
    CHECK(access(unknown.c_str(), F_OK) == 0 && access(damage.c_str(), F_OK) == 0);
    for (const auto& file : {unknown,damage,export1,export2,process+"/"+kSegmentLockName,root+"/"+kBudgetLockName,root+"/"+kRetentionLockName})
        CHECK(unlink(file.c_str()) == 0);
    close(c); close(r);
    for (const auto& dir : {exports,cache,process,logs,root}) CHECK(rmdir(dir.c_str()) == 0);
    puts("PASS disk budget: competing processes, shared total, class caps, protected and unclassified evidence");
}
