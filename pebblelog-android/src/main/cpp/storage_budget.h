#pragma once
#include <stdint.h>

namespace pebblelog {
enum class DiskClass : int { Log, Diagnostic, Export, Damaged, Unknown, Count };
enum class DiskReason : int { Available, TotalLimit, DiagnosticLimit, ExportLimit, DamagedLimit, IoError, NoSpace };

struct DiskLimits {
    uint64_t total = 128ULL << 20, diagnostic = 16ULL << 20, exports = 32ULL << 20, damaged = 8ULL << 20;
};
struct DiskUsage {
    uint64_t bytes[static_cast<int>(DiskClass::Count)]{};
    uint64_t total = 0, exportFiles = 0;
};
constexpr char kBudgetLockName[] = ".pebblelog-budget.lock";
bool setDiskLimits(int root, const DiskLimits& limits);
bool diskUsage(int root, int cache, DiskUsage& usage, DiskLimits* limits = nullptr);
void expireExportCache(int root, int cache);
// Caller keeps the returned lock until the actual file length reflects the growth.
int reserveDisk(int root, int cache, DiskClass kind, uint64_t growth, const DiskLimits& limits = {}, DiskReason* denied = nullptr, bool newExport = false);
DiskReason lastDiskReason();
void reportDiskError(int error);
}  // namespace pebblelog
