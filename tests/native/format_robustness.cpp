#include "format.h"
#include <cstdio>
#include <cstdlib>
#include "fixture_file.h"
#include <iterator>
#include <random>
#include <vector>

using namespace pebblelog;
using namespace pebblelog::format;
using Bytes = std::vector<uint8_t>;
#define EXPECT(x) do { if (!(x)) { std::fprintf(stderr, "invariant line %d\n", __LINE__); std::abort(); } } while (false)

namespace {
bool appendBlock(void* ctx, const uint8_t* data, size_t n) {
    auto& bytes = *static_cast<Bytes*>(ctx);
    Block block;
    if (!encodeBlock(data, n, kLz4, block)) return false;
    bytes.insert(bytes.end(), block.data, block.data + block.size);
    return true;
}

Bytes compressedSample(const Bytes& golden) {
    FileInfo info{};
    size_t n = 0;
    EXPECT(decodeHeader(golden.data(), golden.size(), info, n) == ScanResult::Complete);
    info.features = kLz4;
    Bytes bytes(kMaxHeader);
    n = encodeHeader(info, bytes.data(), bytes.size());
    EXPECT(n > 0);
    bytes.resize(n);
    const uint8_t tag[] = {'t'};
    Bytes msg(3126, 'q');
    FrameBatch batch;
    RecordView row{1,100,101,77,77,4,1,0,tag,1,msg.data(),msg.size()};
    for (int i = 0; i != 3; ++i) {
        row.sequence = i + 1;
        EXPECT(batch.add(row, appendBlock, &bytes) && batch.seal(appendBlock, &bytes));
    }
    Cursor cursor{};
    EXPECT(scan(bytes.data(), bytes.size(), cursor, SIZE_MAX) == ScanResult::Complete);
    return bytes;
}

bool record(void* ctx, const RecordView& row) {
    auto& seen = *static_cast<std::vector<uint64_t>*>(ctx);
    EXPECT(row.messageSize <= kMaxMessageBytes && row.tagSize <= kMaxTagBytes);
    EXPECT(seen.empty() || row.sequence == seen.back()+1);
    seen.push_back(row.sequence);
    return true;
}

void compare(const Bytes& input, size_t step) {
    Cursor full{}, resumed{};
    std::vector<uint64_t> first, second;
    const auto expected = scan(input.data(), input.size(), full, SIZE_MAX, record, &first);
    ScanResult actual;
    unsigned attempts = 0;
    do {
        const size_t offset = resumed.offset;
        actual = scan(input.data(), input.size(), resumed, step, record, &second);
        EXPECT(resumed.offset >= offset && resumed.offset <= input.size());
        EXPECT(resumed.verifiedZeros <= input.size()-resumed.offset && ++attempts <= input.size()+2);
    } while (actual == ScanResult::Pending);
    EXPECT(actual == expected && full.offset == resumed.offset && first == second);
}
}

int main(int argc, char** argv) {
    EXPECT(argc == 2);
    const Bytes golden = fixture::read(argv[1]);
    const Bytes v2 = compressedSample(golden);
    std::mt19937 rng(0x50424c47);
    for (unsigned i = 0; i < 24000; ++i) {
        Bytes bytes = (i & 1) ? golden : v2;
        const size_t offset = rng() % bytes.size();
        switch ((i / 2) % 6) {
            case 0: bytes.resize(offset); break;
            case 1: bytes[offset] ^= static_cast<uint8_t>(1u << (rng() % 8)); break;
            case 2: bytes.resize(bytes.size() + rng()%300, 0); break;
            case 3: bytes.erase(bytes.begin()+offset, bytes.begin()+offset+rng()%(bytes.size()-offset+1)); break;
            case 4:
                bytes.resize(rng()%512);
                for (auto& b : bytes) b = static_cast<uint8_t>(rng());
                break;
            default: break;
        }
        compare(bytes, 1+rng()%200);
    }
    std::puts("PASS 24000 bounded v1/v2 corpus variations, whole and incremental cursor equivalence");
}
