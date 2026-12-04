#include "format.h"
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <vector>

using namespace pebblelog;
using namespace pebblelog::format;
using Bytes = std::vector<uint8_t>;
using R = ScanResult;
#define CHECK(expr) do { if (!(expr)) { std::fprintf(stderr, "line %d: %s\n", __LINE__, #expr); std::abort(); } } while (false)

namespace {
constexpr size_t header = 75, firstEnd = 240;
const uint8_t one[] = {'O','n','e'}, stone[] = {0xe7,0x9f,0xb3}, three[] = {'T','h','r','e','e'};
const uint8_t binary[] = {'A',0,'B'}, emoji[] = {0xf0,0x9f,0xaa,0xa8}, endText[] = {'e','n','d'};
const RecordView known[] = {
    {1,1001,50001,77,78,4,1,0,one,3,binary,3},
    {2,1002,50002,77,78,5,2,2,stone,3,emoji,4},
    {3,1003,50003,77,78,6,1,1,three,5,endText,3}
};

bool append(void* context, const uint8_t* bytes, size_t n) {
    auto& data = *static_cast<Bytes*>(context);
    data.insert(data.end(), bytes, bytes + n);
    return true;
}
bool verify(void* context, const RecordView& r) {
    size_t& i = *static_cast<size_t*>(context);
    CHECK(i < 3);
    const auto& e = known[i++];
    CHECK(r.sequence == e.sequence && r.wallMillis == e.wallMillis && r.elapsedNanos == e.elapsedNanos);
    CHECK(r.pid == e.pid && r.tid == e.tid && r.priority == e.priority && r.source == e.source && r.flags == e.flags);
    CHECK(r.tagSize == e.tagSize && r.messageSize == e.messageSize);
    CHECK(!memcmp(r.tag, e.tag, e.tagSize) && !memcmp(r.message, e.message, e.messageSize));
    return true;
}
void expect(const Bytes& bytes, size_t size, R expected, size_t offset, size_t count) {
    Cursor c{};
    size_t n = 0;
    CHECK(scan(bytes.data(), size, c, SIZE_MAX, verify, &n) == expected);
    CHECK(c.offset == offset && n == count);
}
void patch32(Bytes& data, size_t offset, uint32_t value) {
    for (size_t i = 0; i < 4; ++i) data[offset + i] = static_cast<uint8_t>(value >> (8 * i));
}
void repairFirstCrc(Bytes& data) {
    patch32(data, firstEnd - 8, crc32c(data.data() + header, firstEnd - header - 8));
}
void golden(const Bytes& bytes) {
    CHECK(bytes.size() == 348 && crc32c(reinterpret_cast<const uint8_t*>("123456789"), 9) == 0xe3069283);
    size_t length = 0;
    FileInfo f{};
    CHECK(decodeHeader(bytes.data(), bytes.size(), f, length) == R::Complete && length == header);
    CHECK(f.pid == 77 && f.createdMillis == 1700000000123LL && f.firstSequence == 1 && f.firstFrame == 1);
    CHECK(f.processSize == 7 && !memcmp(f.process, "fixture", 7));
    for (size_t i = 0; i < 16; ++i) CHECK(f.id[i] == i);
    Bytes produced(header);
    CHECK(encodeHeader(f, produced.data(), header - 1) == 0);
    CHECK(encodeHeader(f, produced.data(), header) == header);
    FrameBatch encoder;
    CHECK(encoder.add(known[0], append, &produced) && encoder.add(known[1], append, &produced));
    CHECK(encoder.seal(append, &produced) && encoder.add(known[2], append, &produced));
    CHECK(encoder.seal(append, &produced) && produced == bytes);
    expect(bytes, bytes.size(), R::Complete, bytes.size(), 3);
    for (size_t i = 0; i < bytes.size(); ++i) {
        const size_t offset = i >= firstEnd ? firstEnd : (i >= header ? header : 0);
        const auto status = (i == header || i == firstEnd) ? R::Complete : R::Truncated;
        expect(bytes, i, status, offset, i >= firstEnd ? 2 : 0);
    }
}
void corrupt(const Bytes& original) {
    auto data = original;
    data[4] = 2;
    expect(data, data.size(), R::UnknownVersion, 0, 0);
    data = original; data[16] ^= 1;
    expect(data, data.size(), R::BadChecksum, 0, 0);
    data = original; data[6] = data[7] = 255;
    expect(data, data.size(), R::InvalidHeader, 0, 0);
    data = original; data[header + 4] = 2;
    expect(data, data.size(), R::UnknownVersion, header, 0);
    data = original; patch32(data, header + 32, UINT32_MAX);
    expect(data, data.size(), R::InvalidFrame, header, 0);
    data = original; data[header + 8] = 7;
    repairFirstCrc(data);
    expect(data, data.size(), R::BadSequence, header, 0);
    data = original; data[firstEnd - 1] ^= 1;
    expect(data, data.size(), R::BadCommit, header, 0);
    data = original; data[header + kFrameHeader + 9] ^= 1;
    expect(data, data.size(), R::BadChecksum, header, 0);
    constexpr size_t second = header + kFrameHeader + kRecordHeader + 6;
    data = original; data[second] = 8;
    repairFirstCrc(data);
    expect(data, data.size(), R::UnknownVersion, header, 0);
    data = original; patch32(data, second + 4, UINT32_MAX);
    repairFirstCrc(data);
    expect(data, data.size(), R::InvalidRecord, header, 0);
    data = original; data[second + 8] = 1;
    repairFirstCrc(data);
    expect(data, data.size(), R::BadSequence, header, 0);
    data = original; data[firstEnd - 9] = 0xff;
    repairFirstCrc(data);
    expect(data, data.size(), R::InvalidRecord, header, 0);
    data = original; data.back() ^= 1;
    expect(data, data.size(), R::BadCommit, firstEnd, 2);
}
void budgets(const Bytes& original) {
    auto data = original;
    data.resize(data.size() + 19, 0);
    Cursor c{};
    size_t seen = 0;
    CHECK(scan(data.data(), data.size(), c, 0, verify, &seen) == R::Pending && c.offset == 0);
    CHECK(scan(data.data(), data.size(), c, 1, verify, &seen) == R::Pending && c.offset == header);
    CHECK(scan(data.data(), data.size(), c, 1, verify, &seen) == R::Pending && c.offset == firstEnd);
    CHECK(scan(data.data(), data.size(), c, 1, verify, &seen) == R::Pending && c.offset == original.size());
    CHECK(seen == 3 && scan(data.data(), data.size(), c, 7) == R::Pending && c.verifiedZeros == 7);
    CHECK(scan(data.data(), data.size(), c, 12) == R::EmptyTail && c.verifiedZeros == 19);
    data.back() = 1;
    expect(data, data.size(), R::InvalidFrame, original.size(), 3);
}

struct Large {
    Bytes bytes;
    std::vector<size_t> frames, lengths;
    size_t seen = 0;
};
bool largeFrame(void* ctx, const uint8_t* frame, size_t n) {
    auto& state = *static_cast<Large*>(ctx);
    state.frames.push_back(n);
    return append(&state.bytes, frame, n);
}
bool checkLarge(void* ctx, const RecordView& r) {
    auto& s = *static_cast<Large*>(ctx);
    const size_t i = s.seen++;
    CHECK(i < s.lengths.size() && r.sequence == i + 1 && r.messageSize == s.lengths[i]);
    CHECK(r.flags == (i >= 5 ? kTruncated : 0));
    for (size_t j = 0; j < r.messageSize; ++j) CHECK(r.message[j] == 'x');
    return true;
}
void sizes(const Bytes& goldenBytes) {
    Large s;
    s.bytes.assign(goldenBytes.begin(), goldenBytes.begin() + header);
    FrameBatch batch;
    const size_t sizes[] = {kBatchTarget - 1, kBatchTarget, kBatchTarget + 1,
                            128 * 1024, kMaxMessageBytes, kMaxMessageBytes + 1, kMaxMessageBytes + 2};
    for (size_t i = 0; i < 7; ++i) {
        Bytes message(sizes[i], 'x');
        if (i == 6) memcpy(message.data() + kMaxMessageBytes - 2, emoji, 4);
        auto r = known[0];
        r.sequence = i + 1;
        r.message = message.data();
        r.messageSize = message.size();
        s.lengths.push_back(i == 6 ? kMaxMessageBytes - 2 : (i == 5 ? kMaxMessageBytes : sizes[i]));
        CHECK(batch.add(r, largeFrame, &s));
    }
    CHECK(batch.seal(largeFrame, &s));
    CHECK(s.frames.size() == 7);
    for (size_t i = 0; i < 7; ++i)
        CHECK(s.frames[i] == kFrameHeader + kRecordHeader + known[0].tagSize + s.lengths[i] + kFrameTail);
    Cursor cursor{};
    CHECK(scan(s.bytes.data(), s.bytes.size(), cursor, SIZE_MAX, checkLarge, &s) == R::Complete);
    CHECK(s.seen == 7 && cursor.offset == s.bytes.size());

    FileInfo info{};
    size_t headerLength = 0;
    CHECK(decodeHeader(s.bytes.data(), s.bytes.size(), info, headerLength) == R::Complete);
    info.features = kLz4;
    Bytes v2(headerLength);
    CHECK(encodeHeader(info, v2.data(), v2.size()) == headerLength);
    size_t position = headerLength, firstBlock = 0;
    Block block;
    for (size_t n : s.frames) {
        CHECK(encodeBlock(s.bytes.data() + position, n, kLz4, block));
        CHECK(block.data[24] == kLz4 && block.size < n / 4);
        if (!firstBlock) firstBlock = block.size;
        v2.insert(v2.end(), block.data, block.data + block.size);
        position += n;
    }
    cursor = {}; s.seen = 0;
    CHECK(scan(v2.data(), v2.size(), cursor, SIZE_MAX, checkLarge, &s) == R::Complete);
    CHECK(s.seen == 7 && cursor.offset == v2.size());
    auto broken = v2;
    patch32(broken, headerLength + 28, UINT32_MAX);
    cursor = {};
    CHECK(scan(broken.data(), broken.size(), cursor, SIZE_MAX) == R::InvalidFrame && cursor.offset == headerLength);
    broken = v2;
    memset(broken.data() + headerLength + kBlockHeader, 0xff, firstBlock - kBlockOverhead);
    patch32(broken, headerLength + firstBlock - 8, crc32c(broken.data()+headerLength, firstBlock-8));
    cursor = {};
    CHECK(scan(broken.data(), broken.size(), cursor, SIZE_MAX) == R::DecompressionFailed && cursor.offset == headerLength);
    cursor = {};
    CHECK(scan(v2.data(), v2.size()-1, cursor, SIZE_MAX) == R::Truncated && cursor.offset > headerLength);

    CHECK(encodeBlock(goldenBytes.data()+header, firstEnd-header, kLz4, block));
    CHECK(block.data[24] == 0 && block.size == firstEnd-header+kBlockOverhead);
    Bytes random(128*1024);
    uint32_t state = 7124863;
    for (auto& c : random) {
        state ^= state << 13; state ^= state >> 17; state ^= state << 5;
        c = static_cast<uint8_t>(32 + state % 95);
    }
    FrameBatch noisy;
    Bytes raw;
    auto r = known[0];
    r.message = random.data(); r.messageSize = random.size();
    CHECK(noisy.add(r, append, &raw) && noisy.seal(append, &raw));
    CHECK(encodeBlock(raw.data(), raw.size(), kLz4, block) && block.data[24] == 0);
    auto invalid = known[0];
    invalid.tagSize = kMaxTagBytes + 1;
    CHECK(!batch.add(invalid, largeFrame, &s));
}
}  // namespace

int main(int argc, char** argv) {
    CHECK(argc == 2);
    std::ifstream input(argv[1], std::ios::binary);
    CHECK(input.is_open());
    Bytes bytes{std::istreambuf_iterator<char>(input), std::istreambuf_iterator<char>()};
    golden(bytes);
    corrupt(bytes);
    budgets(bytes);
    sizes(bytes);
    std::puts("PASS format v1: 348 golden bytes, 3 records, all truncations, corrupt frames, scan budgets, 7 message limits");
}
