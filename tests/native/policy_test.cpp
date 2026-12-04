#include "engine.h"
#include "policy.h"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

using namespace pebblelog;
#define CHECK(e) do { if (!(e)) { std::fprintf(stderr, "line %d: %s\n", __LINE__, #e); std::abort(); } } while (false)

namespace {
std::vector<std::string> chunks;
bool fail;
int emit(int, const char* tag, const char* text) {
    CHECK(inLogcatMirror() && strlen(tag) <= 23 && strlen(text) <= 3000);
    chunks.emplace_back(text);
    return fail ? -1 : 1;
}
uint64_t deadline() { return monotonicNanos() + 5000000000ULL; }
}

int main() {
    alarm(30);
    emitLogcat = emit;
    IngressPolicy p{};
    p.minimum = 5;
    p.count = 2;
    memcpy(p.rules[0].text, "sdk", 3);
    p.rules[0].size = 3; p.rules[0].minimum = 2; p.rules[0].prefix = true;
    memcpy(p.rules[1].text, "sdk.off", 7);
    p.rules[1].size = 7; p.rules[1].minimum = 8;
    CHECK(installPolicy(p));
    prepareEngine();
    char root[] = "/data/local/tmp/pebblelog-policy-XXXXXX";
    CHECK(mkdtemp(root) && startEngine(root, 1024 * 1024, 4 * 1024 * 1024, 7));
    while (!engineStats().recovery.finished) std::this_thread::yield();
    const auto* tag = reinterpret_cast<const uint8_t*>("sdk.one");
    const auto* off = reinterpret_cast<const uint8_t*>("sdk.off");
    std::string text(2999,'a');
    text += "\xf0\x9f\xaa\xa8";
    text.push_back(0);
    text.append("tail");
    auto* bytes = reinterpret_cast<const uint8_t*>(text.data());
    CHECK(writeEngine(3,2,0,off,7,bytes,text.size()) == kFiltered && chunks.empty());
    CHECK(writeEngine(3,2,0,tag,7,bytes,text.size()) == kAccepted);
    CHECK(chunks.size() == 2 && chunks[0].size() == 2999 && chunks[1] == "\xf0\x9f\xaa\xa8\\0tail");
    fail = true;
    CHECK(writeEngine(3,2,0,tag,7,bytes,text.size()) == kAccepted && mirrorFailures() == 1);
    CHECK(closeEngine(deadline()) == FlushResult::Completed && engineStats().queue.synced == 2);
    p.storage = false;
    CHECK(installPolicy(p));
    prepareEngine();
    CHECK(writeEngine(4,2,0,tag,7,bytes,text.size()) == kUnavailable);
    fail = false;
    CHECK(writeEngine(4,2,0,tag,7,bytes,text.size()) == kLogcatOnly);
    CHECK(closeEngine(deadline()) == FlushResult::Completed);
    CHECK(writeEngine(4,2,0,tag,7,bytes,text.size()) == kClosed);
    const std::string base = std::string(root) + "/pebblelog";
    DIR* dirs = opendir(base.c_str());
    CHECK(dirs);
    while (auto* entry = readdir(dirs)) {
        if (strncmp(entry->d_name, "p-", 2)) continue;
        const std::string sub = base + "/" + entry->d_name;
        DIR* files = opendir(sub.c_str());
        CHECK(files);
        while (auto* file = readdir(files)) {
            if (!strncmp(file->d_name, "pb-", 3)) CHECK(unlink((sub + "/" + file->d_name).c_str()) == 0);
        }
        closedir(files);
        CHECK(unlink((sub + "/" + kSegmentLockName).c_str()) == 0 && rmdir(sub.c_str()) == 0);
    }
    closedir(dirs);
    CHECK(unlink((std::string(root) + "/" + kRetentionLockName).c_str()) == 0 || errno == ENOENT);
    CHECK(unlink((std::string(root) + "/.pebblelog-budget.lock").c_str()) == 0 || errno == ENOENT);
    CHECK(rmdir(base.c_str()) == 0 && rmdir(root) == 0);
    std::puts("PASS ingress policy: native source, precedence, UTF-8 chunking, logcat failure with durable data, fallback");
}
