#include "format.h"
#include "lz4.h"
#include <stdlib.h>
#include <string.h>

namespace pebblelog::format {
namespace {

constexpr uint16_t kVersion = 1;
constexpr size_t kHeaderPrefix = 64;
struct CrcTable {
    uint32_t values[256]{};
    constexpr CrcTable() {
        for (unsigned i = 0; i < 256; ++i) {
            uint32_t v = i;
            for (unsigned bit = 0; bit < 8; ++bit) v = (v >> 1) ^ ((v & 1) ? 0x82f63b78U : 0U);
            values[i] = v;
        }
    }
};
constexpr CrcTable kCrc{};

uint16_t u16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
uint32_t u32(const uint8_t* p) { return u16(p) | (static_cast<uint32_t>(u16(p + 2)) << 16); }
uint64_t u64(const uint8_t* p) { return u32(p) | (static_cast<uint64_t>(u32(p + 4)) << 32); }
int64_t i64(const uint8_t* p) {
    const uint64_t bits = u64(p);
    int64_t result;
    memcpy(&result, &bits, sizeof(result));
    return result;
}
void put16(uint8_t* p, uint16_t v) { p[0] = static_cast<uint8_t>(v); p[1] = static_cast<uint8_t>(v >> 8); }
void put32(uint8_t* p, uint32_t v) { put16(p, static_cast<uint16_t>(v)); put16(p + 2, static_cast<uint16_t>(v >> 16)); }
void put64(uint8_t* p, uint64_t v) { put32(p, static_cast<uint32_t>(v)); put32(p + 4, static_cast<uint32_t>(v >> 32)); }
bool continuation(uint8_t byte) { return (byte & 0xc0) == 0x80; }
bool sequence(uint64_t v) { return v > 0 && v <= INT64_MAX; }

bool validFile(const FileInfo& f) {
    static const uint8_t nil[16]{};
    return memcmp(f.id, nil, 16) != 0 && f.pid > 0 && sequence(f.firstSequence) &&
           sequence(f.firstFrame) && f.process && f.processSize && f.processSize <= UINT8_MAX &&
           !memchr(f.process, 0, f.processSize) && validUtf8(f.process, f.processSize);
}

bool validRecord(const RecordView& r) {
    return sequence(r.sequence) && r.pid > 0 && r.tid > 0 &&
           r.priority >= 2 && r.priority <= 7 && r.source >= 1 && r.source <= 6 &&
           (r.flags & ~(kTruncated | kReplaced)) == 0 && r.tag && r.tagSize &&
           r.tagSize <= kMaxTagBytes && r.messageSize <= kMaxMessageBytes &&
           validUtf8(r.tag, r.tagSize) && validUtf8(r.message, r.messageSize);
}

void encodeRecord(uint8_t* p, const RecordView& r, size_t length) {
    put16(p, kVersion);
    put16(p + 2, r.flags);
    put32(p + 4, static_cast<uint32_t>(length));
    put64(p + 8, r.sequence);
    put64(p + 16, static_cast<uint64_t>(r.wallMillis));
    put64(p + 24, r.elapsedNanos);
    put32(p + 32, static_cast<uint32_t>(r.pid));
    put32(p + 36, static_cast<uint32_t>(r.tid));
    p[40] = r.priority;
    p[41] = r.source;
    put16(p + 42, static_cast<uint16_t>(r.tagSize));
    put32(p + 44, static_cast<uint32_t>(r.messageSize));
    put16(p + 48, kRecordHeader);
    put16(p + 50, 0);
    memcpy(p + kRecordHeader, r.tag, r.tagSize);
    if (r.messageSize) memcpy(p + kRecordHeader + r.tagSize, r.message, r.messageSize);
}

RecordView readRecord(const uint8_t* p) {
    const auto* tag = p + kRecordHeader;
    const size_t tagSize = u16(p + 42);
    return {u64(p + 8), i64(p + 16), u64(p + 24), static_cast<int32_t>(u32(p + 32)),
            static_cast<int32_t>(u32(p + 36)), p[40], p[41], u16(p + 2),
            tag, tagSize, tag + tagSize, u32(p + 44)};
}

ScanResult scanRecords(const uint8_t* payload, size_t size, uint32_t count, uint64_t first,
                       VisitRecord visit, void* context) {
    size_t pos = 0;
    for (uint32_t i = 0; i < count; ++i) {
        const uint8_t* p = payload + pos;
        if (size - pos < kRecordHeader) return ScanResult::InvalidRecord;
        if (u16(p) != kVersion) return ScanResult::UnknownVersion;
        const size_t length = u32(p + 4), tagSize = u16(p + 42), messageSize = u32(p + 44);
        if (length < kRecordHeader || length > size - pos || u16(p + 48) != kRecordHeader ||
            u16(p + 50) || tagSize > length - kRecordHeader ||
            messageSize != length - kRecordHeader - tagSize) return ScanResult::InvalidRecord;
        const RecordView r = readRecord(p);
        if (r.sequence != first + i) return ScanResult::BadSequence;
        if (!validRecord(r)) return ScanResult::InvalidRecord;
        pos += length;
    }
    if (pos != size) return ScanResult::InvalidRecord;
    if (visit) {
        pos = 0;
        for (uint32_t i = 0; i < count; ++i) {
            if (!visit(context, readRecord(payload + pos))) return ScanResult::VisitorFailed;
            pos += u32(payload + pos + 4);
        }
    }
    return ScanResult::Complete;
}

ScanResult scanFrame(const uint8_t* p, size_t available, Cursor& cursor, VisitRecord visit, void* context) {
    if (available < kFrameHeader) return ScanResult::Truncated;
    if (memcmp(p, "PFRM", 4)) return ScanResult::InvalidFrame;
    if (u16(p + 4) != kVersion) return ScanResult::UnknownVersion;
    if (u16(p + 6) != kFrameHeader || u32(p + 36)) return ScanResult::InvalidFrame;
    const size_t length = u32(p + 32);
    const uint32_t count = u32(p + 24);
    if (length != u32(p + 28) || length > kMaxPayload || !count ||
        count > length / (kRecordHeader + 1) || (count > 1 && length > kBatchTarget)) return ScanResult::InvalidFrame;
    if (length + kFrameHeader + kFrameTail > available) return ScanResult::Truncated;
    const uint8_t* tail = p + kFrameHeader + length;
    if (memcmp(tail + 4, "CMIT", 4)) return ScanResult::BadCommit;
    if (u32(tail) != crc32c(p, kFrameHeader + length)) return ScanResult::BadChecksum;
    if (u64(p + 8) != cursor.nextFrame || u64(p + 16) != cursor.nextSequence ||
        !sequence(cursor.nextSequence) || count - 1 > static_cast<uint64_t>(INT64_MAX) - cursor.nextSequence)
        return ScanResult::BadSequence;
    const auto result = scanRecords(p + kFrameHeader, length, count, cursor.nextSequence, visit, context);
    if (result == ScanResult::Complete) {
        cursor.offset += kFrameHeader + length + kFrameTail;
        ++cursor.nextFrame;
        cursor.nextSequence += count;
    }
    return result;
}
ScanResult scanBlock(const uint8_t* p, size_t available, Cursor& cursor, VisitRecord visit, void* context) {
    if (available < kBlockHeader) return ScanResult::Truncated;
    if (memcmp(p, "PBL2", 4)) return ScanResult::InvalidFrame;
    if (u16(p + 4) != 2) return ScanResult::UnknownVersion;
    if (u16(p + 6) != kBlockHeader || u32(p + 36)) return ScanResult::InvalidFrame;
    const uint32_t codec = u32(p + 24), raw = u32(p + 28), stored = u32(p + 32);
    if (codec & ~cursor.features) return ScanResult::UnknownVersion;
    if (raw < kFrameHeader + kFrameTail || raw > kMaxInnerFrame || !stored ||
        (codec ? stored >= raw : stored != raw)) return ScanResult::InvalidFrame;
    const size_t total = kBlockOverhead + stored;
    if (total > available) return ScanResult::Truncated;
    const uint8_t* payload = p + kBlockHeader;
    if (memcmp(payload + stored + 4, "CMIT", 4)) return ScanResult::BadCommit;
    if (u32(payload + stored) != crc32c(p, kBlockHeader + stored)) return ScanResult::BadChecksum;
    if (u64(p + 8) != cursor.nextFrame || u64(p + 16) != cursor.nextSequence) return ScanResult::BadSequence;
    uint8_t* expanded = nullptr;
    if (codec == kLz4) {
        expanded = static_cast<uint8_t*>(malloc(raw));
        if (!expanded) return ScanResult::OutOfMemory;
        if (LZ4_decompress_safe(reinterpret_cast<const char*>(payload), reinterpret_cast<char*>(expanded),
                                static_cast<int>(stored), static_cast<int>(raw)) != static_cast<int>(raw)) {
            free(expanded);
            return ScanResult::DecompressionFailed;
        }
        payload = expanded;
    }
    Cursor inner = cursor;
    inner.offset = 0;
    const auto result = u32(payload + 32) == raw - kFrameHeader - kFrameTail ?
        scanFrame(payload, raw, inner, visit, context) : ScanResult::InvalidFrame;
    free(expanded);
    if (result == ScanResult::Complete) {
        cursor.offset += total;
        cursor.nextSequence = inner.nextSequence;
        cursor.nextFrame = inner.nextFrame;
    }
    return result;
}
}  // namespace

Block::~Block() { free(data); }

bool encodeBlock(const uint8_t* frame, size_t length, uint32_t features, Block& out) {
    if (!frame || length < kFrameHeader + kFrameTail || length > kMaxInnerFrame || features != kLz4) return false;
    auto* p = static_cast<uint8_t*>(realloc(out.data, length + kBlockOverhead));
    if (!p) return false;
    out.data = p;
    int compressed = 0;
    if (length >= 1024) compressed = LZ4_compress_default(reinterpret_cast<const char*>(frame),
        reinterpret_cast<char*>(p + kBlockHeader), static_cast<int>(length), static_cast<int>(length - 1));
    const size_t stored = compressed > 0 ? static_cast<size_t>(compressed) : length;
    if (!compressed) memcpy(p + kBlockHeader, frame, length);
    memcpy(p, "PBL2", 4);
    put16(p + 4, 2);
    put16(p + 6, kBlockHeader);
    memcpy(p + 8, frame + 8, 16);
    put32(p + 24, compressed ? kLz4 : 0);
    put32(p + 28, static_cast<uint32_t>(length));
    put32(p + 32, static_cast<uint32_t>(stored));
    put32(p + 36, 0);
    put32(p + kBlockHeader + stored, crc32c(p, kBlockHeader + stored));
    memcpy(p + kBlockHeader + stored + 4, "CMIT", 4);
    out.size = stored + kBlockOverhead;
    return true;
}

uint32_t crc32c(const uint8_t* data, size_t size) {
    uint32_t crc = UINT32_MAX;
    for (size_t i = 0; i < size; ++i) crc = kCrc.values[(crc ^ data[i]) & 255] ^ (crc >> 8);
    return ~crc;
}

bool validUtf8(const uint8_t* data, size_t size) {
    if (!data) return size == 0;
    for (size_t i = 0; i < size;) {
        const uint8_t lead = data[i++];
        if (lead < 0x80) continue;
        if (lead < 0xc2 || lead > 0xf4) return false;
        const size_t extra = lead < 0xe0 ? 1 : (lead < 0xf0 ? 2 : 3);
        if (extra > size - i) return false;
        const uint8_t second = data[i];
        if ((lead == 0xe0 && second < 0xa0) || (lead == 0xed && second >= 0xa0) ||
            (lead == 0xf0 && second < 0x90) || (lead == 0xf4 && second >= 0x90)) return false;
        for (size_t j = 0; j < extra; ++j) if (!continuation(data[i++])) return false;
    }
    return true;
}

size_t utf8Prefix(const uint8_t* data, size_t size, size_t limit) {
    if (size <= limit) return size;
    size_t end = limit;
    while (end && continuation(data[end])) --end;
    return end;
}

size_t encodeHeader(const FileInfo& f, uint8_t* p, size_t capacity) {
    if (!p || !validFile(f) || (f.features & ~kLz4)) return 0;
    const size_t n = kHeaderPrefix + f.processSize + 4;
    if (capacity < n) return 0;
    memcpy(p, "PBLG", 4);
    put16(p + 4, f.features ? 2 : kVersion);
    put16(p + 6, static_cast<uint16_t>(n));
    put32(p + 8, 0x01020304);
    put32(p + 12, f.features);
    memcpy(p + 16, f.id, sizeof(f.id));
    put32(p + 32, static_cast<uint32_t>(f.pid));
    put64(p + 36, static_cast<uint64_t>(f.createdMillis));
    put64(p + 44, f.firstSequence);
    put64(p + 52, f.firstFrame);
    put16(p + 60, static_cast<uint16_t>(f.processSize));
    put16(p + 62, 0);
    memcpy(p + kHeaderPrefix, f.process, f.processSize);
    put32(p + n - 4, crc32c(p, n - 4));
    return n;
}

ScanResult decodeHeader(const uint8_t* p, size_t size, FileInfo& f, size_t& length) {
    length = 0;
    if (!p || size < 8) return ScanResult::Truncated;
    if (memcmp(p, "PBLG", 4)) return ScanResult::InvalidHeader;
    const auto version = u16(p + 4);
    if (version != kVersion && version != 2) return ScanResult::UnknownVersion;
    const size_t n = u16(p + 6);
    if (n <= kHeaderPrefix + 4 || n > kMaxHeader) return ScanResult::InvalidHeader;
    if (size < n) return ScanResult::Truncated;
    f.features = u32(p + 12);
    if (version == 2 && (!f.features || (f.features & ~kLz4))) return ScanResult::UnknownVersion;
    if (u32(p + n - 4) != crc32c(p, n - 4)) return ScanResult::BadChecksum;
    if (u32(p + 8) != 0x01020304 || (version == kVersion && f.features) || u16(p + 62) ||
        u16(p + 60) != n - kHeaderPrefix - 4) return ScanResult::InvalidHeader;
    memcpy(f.id, p + 16, sizeof(f.id));
    f.pid = static_cast<int32_t>(u32(p + 32));
    f.createdMillis = i64(p + 36);
    f.firstSequence = u64(p + 44);
    f.firstFrame = u64(p + 52);
    f.process = p + kHeaderPrefix;
    f.processSize = u16(p + 60);
    if (!validFile(f)) return ScanResult::InvalidHeader;
    length = n;
    return ScanResult::Complete;
}

FrameBatch::~FrameBatch() { free(bytes_); }

bool FrameBatch::add(const RecordView& input, AcceptFrame accept, void* context) {
    RecordView r = input;
    if (!accept || (!r.message && r.messageSize)) return false;
    if (r.messageSize > kMaxMessageBytes) {
        r.messageSize = utf8Prefix(r.message, r.messageSize, kMaxMessageBytes);
        r.flags |= kTruncated;
    }
    if (!validRecord(r) || (last_ && r.sequence != last_ + 1)) return false;
    const size_t length = kRecordHeader + r.tagSize + r.messageSize;
    if (count_ && (payload_ >= kBatchTarget || length > kBatchTarget - payload_) &&
        !seal(accept, context)) return false;
    const size_t needed = kFrameHeader + payload_ + length + kFrameTail;
    if (needed > capacity_) {
        const size_t ordinary = kFrameHeader + kBatchTarget + kFrameTail;
        const size_t capacity = needed < ordinary ? ordinary : needed;
        auto* buffer = static_cast<uint8_t*>(realloc(bytes_, capacity));
        if (!buffer) return false;
        bytes_ = buffer;
        capacity_ = capacity;
    }
    encodeRecord(bytes_ + kFrameHeader + payload_, r, length);
    if (!count_) first_ = r.sequence;
    ++count_;
    last_ = r.sequence;
    payload_ += length;
    return payload_ < kBatchTarget || seal(accept, context);
}

bool FrameBatch::seal(AcceptFrame accept, void* context) {
    if (!count_) return true;
    if (!accept) return false;
    uint8_t* p = bytes_;
    memcpy(p, "PFRM", 4);
    put16(p + 4, kVersion);
    put16(p + 6, kFrameHeader);
    put64(p + 8, frame_);
    put64(p + 16, first_);
    put32(p + 24, count_);
    put32(p + 28, static_cast<uint32_t>(payload_));
    put32(p + 32, static_cast<uint32_t>(payload_));
    put32(p + 36, 0);
    uint8_t* tail = p + kFrameHeader + payload_;
    put32(tail, crc32c(p, kFrameHeader + payload_));
    memcpy(tail + 4, "CMIT", 4);
    if (!accept(context, p, kFrameHeader + payload_ + kFrameTail)) return false;
    sealed_ = last_;
    payload_ = count_ = 0;
    ++frame_;
    return true;
}

ScanResult scan(const uint8_t* p, size_t size, Cursor& cursor, size_t budget, VisitRecord visit, void* context) {
    if ((!p && size) || cursor.offset > size || cursor.verifiedZeros > size - cursor.offset)
        return ScanResult::InvalidHeader;
    if (!budget) return ScanResult::Pending;
    const size_t begin = cursor.offset;
    if (!cursor.offset) {
        FileInfo f{};
        const auto result = decodeHeader(p, size, f, cursor.offset);
        if (result != ScanResult::Complete) return result;
        cursor.nextSequence = f.firstSequence;
        cursor.nextFrame = f.firstFrame;
        cursor.features = f.features;
    }
    while (cursor.offset < size) {
        const size_t consumed = cursor.offset - begin;
        if (consumed >= budget) return ScanResult::Pending;
        if (!p[cursor.offset]) {
            const size_t start = cursor.offset + cursor.verifiedZeros;
            const size_t left = size - start;
            const size_t n = left < budget - consumed ? left : budget - consumed;
            for (size_t i = 0; i < n; ++i) if (p[start + i]) return ScanResult::InvalidFrame;
            cursor.verifiedZeros += n;
            return n == left ? ScanResult::EmptyTail : ScanResult::Pending;
        }
        const auto result = cursor.features ? scanBlock(p + cursor.offset, size - cursor.offset, cursor, visit, context) :
            scanFrame(p + cursor.offset, size - cursor.offset, cursor, visit, context);
        if (result != ScanResult::Complete) return result;
    }
    return ScanResult::Complete;
}

const char* label(ScanResult result) {
    switch (result) {
        case ScanResult::Complete: return "complete";
        case ScanResult::EmptyTail: return "empty_tail";
        case ScanResult::Pending: return "pending";
        case ScanResult::Truncated: return "truncated";
        case ScanResult::UnknownVersion: return "unknown_version";
        case ScanResult::InvalidHeader: return "invalid_header";
        case ScanResult::InvalidFrame: return "invalid_frame";
        case ScanResult::InvalidRecord: return "invalid_record";
        case ScanResult::BadChecksum: return "bad_checksum";
        case ScanResult::BadCommit: return "bad_commit";
        case ScanResult::BadSequence: return "bad_sequence";
        case ScanResult::VisitorFailed: return "visitor_failed";
        case ScanResult::DecompressionFailed: return "decompression_failed";
        case ScanResult::OutOfMemory: return "out_of_memory";
    }
    return "unknown";
}
}  // namespace pebblelog::format
