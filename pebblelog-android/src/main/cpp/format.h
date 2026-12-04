#pragma once
#include "record.h"

namespace pebblelog::format {

constexpr size_t kBatchTarget = 65536;
constexpr size_t kDescriptorBytes = 76, kPlainMaxHeader = 68 + UINT8_MAX;
constexpr size_t kMaxHeader = kPlainMaxHeader + kDescriptorBytes;
constexpr size_t kFrameHeader = 40, kFrameTail = 8, kRecordHeader = 52;
constexpr size_t kMaxPayload = kRecordHeader + kMaxTagBytes + kMaxMessageBytes;
constexpr uint32_t kLz4 = 1, kAesGcm = 2, kFeatures = kLz4 | kAesGcm;
constexpr size_t kNonceBytes = 12, kAuthBytes = 16;
constexpr size_t kBlockHeader = 40, kBlockOverhead = kBlockHeader + kFrameTail;
constexpr size_t kMaxInnerFrame = kFrameHeader + kMaxPayload + kFrameTail;

struct FileInfo {
    uint8_t id[16];
    int32_t pid;
    int64_t createdMillis;
    uint64_t firstSequence, firstFrame;
    const uint8_t* process;
    size_t processSize;
    uint32_t features = 0;
    const uint8_t* descriptor = nullptr;
};

enum class ScanResult {
    Complete, EmptyTail, Pending, Truncated, UnknownVersion, InvalidHeader,
    InvalidFrame, InvalidRecord, BadChecksum, BadCommit, BadSequence, VisitorFailed,
    DecompressionFailed, OutOfMemory, KeyRequired, KeyMissing, KeyRejected, KeyUnavailable, AuthenticationFailed
};
using Transform = ScanResult (*)(bool encrypt, const uint8_t* file, size_t fileSize,
    const uint8_t* envelope, size_t envelopeSize, const uint8_t* input, size_t inputSize,
    uint8_t* output, size_t outputSize);
// Installed at JNI library load. Standalone readers report key_required.
void installTransform(Transform transform);
const char* label(ScanResult result);
uint32_t crc32c(const uint8_t* bytes, size_t size);
bool validUtf8(const uint8_t* bytes, size_t size);
size_t utf8Prefix(const uint8_t* bytes, size_t size, size_t limit);
size_t encodeHeader(const FileInfo& file, uint8_t* output, size_t capacity);
ScanResult decodeHeader(const uint8_t* data, size_t size, FileInfo& file, size_t& length);

// Owns the encoded outer block until the next call or destruction.
struct Block {
    uint8_t* data = nullptr;
    size_t size = 0;
    uint64_t compressionNanos = 0;
    Block() = default;
    ~Block();
    Block(const Block&) = delete;
    Block& operator=(const Block&) = delete;
};
bool encodeBlock(const uint8_t* frame, size_t length, uint32_t features, Block& out, uint64_t (*clock)() = nullptr);
bool encryptBlock(Block& block, const uint8_t* file, size_t fileSize);

using AcceptFrame = bool (*)(void*, const uint8_t*, size_t);
using VisitRecord = bool (*)(void*, const RecordView&);
class FrameBatch {
public:
    FrameBatch() = default;
    uint64_t frameNumber() const { return frame_; }
    uint64_t firstInBatch() const { return first_; }
    uint64_t lastSealed() const { return sealed_; }
    ~FrameBatch();
    FrameBatch(const FrameBatch&) = delete;
    FrameBatch& operator=(const FrameBatch&) = delete;
    bool add(const RecordView& input, AcceptFrame accept, void* context);
    bool seal(AcceptFrame accept, void* context);
private:
    uint8_t* bytes_ = nullptr;
    size_t capacity_ = 0, payload_ = 0;
    uint32_t count_ = 0;
    uint64_t frame_ = 1, first_ = 0, last_ = 0, sealed_ = 0;
};

// Reuse only with the same immutable byte range. Offset always ends at a verified boundary.
struct Cursor {
    size_t offset = 0, verifiedZeros = 0;
    uint64_t nextSequence = 0, nextFrame = 0;
    uint32_t features = 0;
    size_t headerSize = 0;
};
ScanResult scan(const uint8_t* data, size_t size, Cursor& cursor, size_t byteBudget,
                VisitRecord visit = nullptr, void* context = nullptr);

}  // namespace pebblelog::format
