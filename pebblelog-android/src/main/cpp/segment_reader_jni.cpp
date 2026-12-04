#include "ingress.h"
#include "segment_store.h"
#include "storage_budget.h"
#include <limits.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <string.h>

namespace pebblelog {

bool readPath(JNIEnv* env, jstring input, char (&result)[PATH_MAX]) {
    if (!input) return false;
    Utf8Text text;
    if (!encodeUtf8(env, input, PATH_MAX - 1, text) || text.replaced || text.truncated ||
        !text.size || memchr(text.data, 0, text.size)) return false;
    memcpy(result, text.data, text.size);
    result[text.size] = 0;
    return true;
}

namespace {
struct Visitor {
    JNIEnv* env;
    jobject java;
    jmethodID method;
};

bool visit(void* context, const RecordView& r) {
    auto& v = *static_cast<Visitor*>(context);
    JNIEnv* env = v.env;
    if (env->PushLocalFrame(2) < 0) return false;
    jbyteArray tag = env->NewByteArray(static_cast<jsize>(r.tagSize));
    jbyteArray message = tag ? env->NewByteArray(static_cast<jsize>(r.messageSize)) : nullptr;
    jboolean ok = JNI_FALSE;
    if (tag && message) {
        env->SetByteArrayRegion(tag, 0, static_cast<jsize>(r.tagSize), reinterpret_cast<const jbyte*>(r.tag));
        if (!env->ExceptionCheck() && r.messageSize) env->SetByteArrayRegion(message, 0,
            static_cast<jsize>(r.messageSize), reinterpret_cast<const jbyte*>(r.message));
        if (!env->ExceptionCheck()) ok = env->CallBooleanMethod(v.java, v.method,
            static_cast<jlong>(r.sequence), static_cast<jlong>(r.wallMillis), static_cast<jlong>(r.elapsedNanos),
            r.pid, r.tid, static_cast<jint>(r.priority), static_cast<jint>(r.source), static_cast<jint>(r.flags), tag, message);
    }
    env->PopLocalFrame(nullptr);
    return ok && !env->ExceptionCheck();
}
bool snapshotVisit(void* context, const char* dir, const char* name, int fd, size_t length) {
    auto& v = *static_cast<Visitor*>(context);
    JNIEnv* env = v.env;
    jstring directory = env->NewStringUTF(dir);
    jstring filename = directory ? env->NewStringUTF(name) : nullptr;
    return filename && env->CallBooleanMethod(v.java, v.method, directory, filename, fd,
                                               static_cast<jlong>(length)) && !env->ExceptionCheck();
}

jmethodID member(JNIEnv* env, jobject object, const char* name, const char* signature) {
    jclass type = env->GetObjectClass(object);
    if (!type) return nullptr;
    jmethodID method = env->GetMethodID(type, name, signature);
    env->DeleteLocalRef(type);
    return method;
}
}  // namespace

namespace {
struct BudgetRoots {
    int root = -1, cache = -1;
    ~BudgetRoots() { if (root >= 0) close(root); if (cache >= 0) close(cache); }
    bool openBoth(JNIEnv* env, jstring privatePath, jstring cachePath) {
        char path[PATH_MAX];
        constexpr int flags = O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW;
        if (!readPath(env, privatePath, path) || (root = open(path, flags)) < 0) return false;
        return readPath(env, cachePath, path) && (cache = open(path, flags)) >= 0;
    }
};
}  // namespace

void expireStorageCache(JNIEnv* env, jclass, jstring root, jstring cache) {
    BudgetRoots dirs;
    if (dirs.openBoth(env, root, cache)) expireExportCache(dirs.root, dirs.cache);
}

jboolean setStorageLimits(JNIEnv* env, jclass, jstring root, jlongArray values) {
    char path[PATH_MAX];
    if (!values || env->GetArrayLength(values) != 4 || !readPath(env, root, path)) return false;
    jlong v[4];
    env->GetLongArrayRegion(values, 0, 4, v);
    if (env->ExceptionCheck() || v[0] <= 0 || v[1] <= 0 || v[2] <= 0 || v[3] <= 0) return false;
    const int fd = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    const bool ok = setDiskLimits(fd, {static_cast<uint64_t>(v[0]), static_cast<uint64_t>(v[1]),
        static_cast<uint64_t>(v[2]), static_cast<uint64_t>(v[3])});
    close(fd);
    return ok;
}

jint reserveStorage(JNIEnv* env, jclass, jstring root, jstring cache, jint kind, jlong growth) {
    BudgetRoots dirs;
    constexpr int newExportFile = 3;
    if (growth < 0 || (kind != static_cast<int>(DiskClass::Diagnostic) && kind != static_cast<int>(DiskClass::Export) && kind != newExportFile) ||
        !dirs.openBoth(env, root, cache)) return -static_cast<int>(DiskReason::IoError);
    DiskReason reason;
    const bool create = kind == newExportFile;
    const int fd = reserveDisk(dirs.root, dirs.cache, create ? DiskClass::Export : static_cast<DiskClass>(kind),
                               static_cast<uint64_t>(growth), {}, &reason, create);
    return fd >= 0 ? fd : -static_cast<int>(reason);
}

jlongArray storageUsage(JNIEnv* env, jclass, jstring root, jstring cache) {
    BudgetRoots dirs;
    DiskUsage usage;
    DiskLimits limits;
    if (!dirs.openBoth(env, root, cache) || !diskUsage(dirs.root, dirs.cache, usage, &limits)) return nullptr;
    jlong values[11]{};
    values[0] = static_cast<jlong>(usage.total);
    for (int i = 0; i < static_cast<int>(DiskClass::Count); ++i) values[i + 1] = static_cast<jlong>(usage.bytes[i]);
    values[6] = static_cast<jlong>(lastDiskReason());
    values[7] = limits.total; values[8] = limits.diagnostic; values[9] = limits.exports; values[10] = limits.damaged;
    const auto result = env->NewLongArray(11);
    if (result) env->SetLongArrayRegion(result, 0, 11, values);
    return result;
}

jint lockStorage(JNIEnv* env, jclass, jstring directory, jint kind) {
    char path[PATH_MAX];
    if (!readPath(env, directory, path) || kind < 0 || kind > 2) return -1;
    const int dir = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (dir < 0) return -1;
    const int fd = kind == 2 ? lockSegmentNames(dir, false) : lockRetention(dir, kind == 1);
    close(dir);
    return fd;
}

jboolean snapshotStorage(JNIEnv* env, jclass, jobject collector) {
    if (!collector) return false;
    Visitor v{env, collector, member(env, collector, "onSnapshot", "(Ljava/lang/String;Ljava/lang/String;IJ)Z")};
    return v.method && visitEngineSnapshot(snapshotVisit, &v);
}

jstring inspectSegment(JNIEnv* env, jclass, jstring path, jint fd, jlong limit, jstring stem,
                       jstring process, jobject visitor, jlongArray range) {
    char nativePath[PATH_MAX], nativeStem[PATH_MAX], nativeProc[PATH_MAX];
    if (!visitor || !range || env->GetArrayLength(range) != 2 ||
        !readPath(env, stem, nativeStem) || !readPath(env, process, nativeProc) ||
        (fd < 0 && !readPath(env, path, nativePath))) return env->NewStringUTF("invalid_argument");
    Visitor v{env, visitor, member(env, visitor, "onRecord", "(JJJIIIII[B[B)Z")};
    if (!v.method) return nullptr;
    ReadRange details;
    const char* result = fd < 0 ? readSealedSegment(nativePath, visit, &v, &details, nativeStem, nativeProc) :
        readSegmentRange(fd, limit, visit, &v, details, nativeStem, nativeProc);
    if (env->ExceptionCheck()) return nullptr;
    const jlong values[2]{details.length, details.verified};
    env->SetLongArrayRegion(range, 0, 2, values);
    return env->ExceptionCheck() ? nullptr : env->NewStringUTF(result);
}

namespace {
const char* copyOriginal(int fd, int target, const char* stem, const char* process) {
    struct stat stat{};
    if (fstat(fd, &stat) || !S_ISREG(stat.st_mode) || stat.st_size <= 0 || stat.st_size > INT32_MAX)
        return "invalid_size";
    uint8_t bytes[32768];
    ssize_t got;
    do { got = pread(fd, bytes, format::kMaxHeader, 0); } while (got < 0 && errno == EINTR);
    if (got <= 0) return "read_failed";
    format::FileInfo header{};
    size_t headSize = 0;
    const auto parsed = format::decodeHeader(bytes, static_cast<size_t>(got), header, headSize);
    if (parsed != format::ScanResult::Complete) return format::label(parsed);
    if (!matchesSegment(header, stem, process)) return "identity_mismatch";
    if (!(header.features & format::kAesGcm)) return "not_encrypted";
    off_t left = stat.st_size;
    while (left > 0) {
        const size_t limit = left > static_cast<off_t>(sizeof(bytes)) ? sizeof(bytes) : static_cast<size_t>(left);
        do { got = read(fd, bytes, limit); } while (got < 0 && errno == EINTR);
        if (got <= 0) return "read_failed";
        for (ssize_t off = 0; off < got;) {
            const ssize_t written = write(target, bytes + off, static_cast<size_t>(got - off));
            if (written < 0 && errno == EINTR) continue;
            if (written <= 0) return "copy_failed";
            off += written;
        }
        left -= got;
    }
    return "copied_encrypted";
}
}  // namespace

jstring copyEncrypted(JNIEnv* env, jclass, jstring path, jstring stem, jstring process, jint target) {
    char source[PATH_MAX], name[PATH_MAX], proc[PATH_MAX];
    if (target < 0 || !readPath(env, path, source) || !readPath(env, stem, name) || !readPath(env, process, proc))
        return env->NewStringUTF("invalid_argument");
    const int fd = open(source, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return env->NewStringUTF(errno == ENOENT ? "vanished" : "open_failed");
    const char* result = copyOriginal(fd, target, name, proc);
    close(fd);
    return env->NewStringUTF(result);
}

jstring readSegment(JNIEnv* env, jclass, jstring path, jobject visitor) {
    char nativePath[PATH_MAX];
    if (!visitor || !readPath(env, path, nativePath)) return env->NewStringUTF("invalid_argument");
    jmethodID method = member(env, visitor, "onRecord", "(JJJIIIII[B[B)Z");
    if (!method) return nullptr;
    Visitor v{env, visitor, method};
    const char* result = readSealedSegment(nativePath, visit, &v);
    return env->ExceptionCheck() ? nullptr : env->NewStringUTF(result);
}
}  // namespace pebblelog
