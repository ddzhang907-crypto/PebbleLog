#pragma once
#include <cstdint>
#include <filesystem>
#ifdef _WIN32
#define NOMINMAX
#include <windows.h>
#else
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

class MappedFile {
public:
    MappedFile() = default;
    MappedFile(const MappedFile&) = delete;
    MappedFile& operator=(const MappedFile&) = delete;
    const uint8_t* data() const { return data_; }
    size_t size() const { return size_; }

    const char* open(const std::filesystem::path& path) {
#ifdef _WIN32
        file_ = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_DELETE, nullptr,
                            OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
        if (file_ == INVALID_HANDLE_VALUE) return "open_failed";
        LARGE_INTEGER length{};
        if (!GetFileSizeEx(file_, &length) || length.QuadPart < 0 || length.QuadPart > INT32_MAX)
            return "invalid_size";
        size_ = static_cast<size_t>(length.QuadPart);
        if (size_) {
            mapping_ = CreateFileMappingW(file_, nullptr, PAGE_READONLY, 0, 0, nullptr);
            if (mapping_) data_ = static_cast<const uint8_t*>(MapViewOfFile(mapping_, FILE_MAP_READ, 0, 0, size_));
        }
#else
        file_ = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NONBLOCK);
        if (file_ < 0) return "open_failed";
        struct stat info{};
        if (fstat(file_, &info) != 0 || !S_ISREG(info.st_mode) || info.st_size < 0 || info.st_size > INT32_MAX)
            return "invalid_size";
        size_ = static_cast<size_t>(info.st_size);
        if (size_) {
            void* p = mmap(nullptr, size_, PROT_READ, MAP_PRIVATE, file_, 0);
            if (p != MAP_FAILED) data_ = static_cast<const uint8_t*>(p);
        }
#endif
        return size_ && !data_ ? "map_failed" : nullptr;
    }

    ~MappedFile() {
#ifdef _WIN32
        if (data_) UnmapViewOfFile(data_);
        if (mapping_) CloseHandle(mapping_);
        if (file_ != INVALID_HANDLE_VALUE) CloseHandle(file_);
#else
        if (data_) munmap(const_cast<uint8_t*>(data_), size_);
        if (file_ >= 0) ::close(file_);
#endif
    }
private:
    const uint8_t* data_ = nullptr;
    size_t size_ = 0;
#ifdef _WIN32
    HANDLE file_ = INVALID_HANDLE_VALUE, mapping_ = nullptr;
#else
    int file_ = -1;
#endif
};
