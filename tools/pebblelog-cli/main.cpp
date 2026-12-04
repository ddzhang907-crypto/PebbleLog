#include "format.h"
#include "mapped_file.h"
#include <iostream>
#include <string>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#endif

namespace {
using namespace pebblelog;
enum class Mode { Json, Text, Check };
constexpr char hex[] = "0123456789abcdef";

std::string quote(const uint8_t* bytes, size_t size) {
    std::string s(1, '"');
    for (size_t i = 0; i < size; ++i) {
        const uint8_t b = bytes[i];
        switch (b) {
            case '"': s += "\\\""; break;
            case '\\': s += "\\\\"; break;
            case '\r': s += "\\r"; break;
            case '\n': s += "\\n"; break;
            case '\t': s += "\\t"; break;
            case '\b': s += "\\b"; break;
            case '\f': s += "\\f"; break;
            default:
                if (b < 0x20) { s += "\\u00"; s += hex[b >> 4]; s += hex[b & 15]; }
                else s += static_cast<char>(b);
        }
    }
    s += '"';
    return s;
}

struct Output { Mode mode; std::string process, id; uint64_t records = 0; };

bool emit(void* context, const RecordView& r) {
    auto& out = *static_cast<Output*>(context);
    ++out.records;
    if (out.mode == Mode::Check) return true;
    const auto tag = quote(r.tag, r.tagSize), message = quote(r.message, r.messageSize);
    if (out.mode == Mode::Text) {
        std::cout << r.wallMillis << ' ' << out.process << ' ' << r.pid << '/' << r.tid
                  << " #" << r.sequence << " level=" << unsigned(r.priority) << " source=" << unsigned(r.source)
                  << " flags=" << r.flags << ' ' << tag << ' ' << message << '\n';
    } else {
        std::cout << "{\"process\":" << out.process << ",\"fileId\":\"" << out.id
                  << "\",\"sequence\":" << r.sequence << ",\"wallMillis\":" << r.wallMillis
                  << ",\"elapsedNanos\":" << r.elapsedNanos << ",\"pid\":" << r.pid << ",\"tid\":" << r.tid
                  << ",\"level\":" << unsigned(r.priority) << ",\"source\":" << unsigned(r.source)
                  << ",\"flags\":" << r.flags << ",\"tag\":" << tag << ",\"message\":" << message << "}\n";
    }
    return std::cout.good();
}

int decode(Mode mode, const std::filesystem::path& path) {
    MappedFile file;
    if (const char* problem = file.open(path)) {
        std::cerr << "diagnostic=" << problem << '\n';
        return 1;
    }
    format::FileInfo header{};
    size_t headerBytes = 0;
    Output output{mode};
    const bool known = format::decodeHeader(file.data(), file.size(), header, headerBytes) == format::ScanResult::Complete;
    if (known) {
        output.process = quote(header.process, header.processSize);
        for (const auto b : header.id) { output.id += hex[b >> 4]; output.id += hex[b & 15]; }
    }
    format::Cursor cursor{};
    const auto result = format::scan(file.data(), file.size(), cursor, SIZE_MAX, emit, &output);
    std::cout.flush();
    std::cerr << "diagnostic=" << format::label(result) << " version=" << (known ? (header.features ? "2" : "1") : "unknown")
              << " verified=" << cursor.offset << " size=" << file.size() << " records=" << output.records << '\n';
    if (!std::cout || result == format::ScanResult::VisitorFailed) return 1;
    return result == format::ScanResult::Complete ? 0 : 2;
}

template<class Char> int run(int argc, Char** argv) {
    Mode mode = Mode::Json;
    if (argc == 3) {
        const std::filesystem::path option(argv[1]);
        if (option == "--text") mode = Mode::Text;
        else if (option == "--check") mode = Mode::Check;
        else if (option != "--jsonl") argc = 0;
    }
    if (argc != 2 && argc != 3) {
        std::cerr << "usage: pebblelog-cli [--jsonl|--text|--check] FILE\n";
        return 1;
    }
    return decode(mode, argv[argc - 1]);
}
}  // namespace

#ifdef _WIN32
int wmain(int argc, wchar_t** argv) {
    _setmode(_fileno(stdout), _O_BINARY);
#else
int main(int argc, char** argv) {
#endif
    try { return run(argc, argv); }
    catch (const std::exception&) { std::cerr << "diagnostic=resource_error\n"; return 1; }
}
