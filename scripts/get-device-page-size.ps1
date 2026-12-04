param([Parameter(Mandatory)][string]$Adb,[Parameter(Mandatory)][string]$Serial)
$ErrorActionPreference = 'Continue'
$getconf = ((& $Adb -s $Serial shell getconf PAGE_SIZE 2>$null) -join '').Trim()
if ($LASTEXITCODE -eq 0 -and $getconf -match '^[1-9][0-9]*$') { return [int]$getconf }

# Some API 23 images have no getconf. Inspect the querying process's own kernel mappings.
$pages = @(& $Adb -s $Serial shell cat /proc/self/smaps 2>$null | ForEach-Object {
    if ($_ -match '^KernelPageSize:\s+([0-9]+)\s+kB\s*$') { [int]$Matches[1] * 1024 }
})
if ($LASTEXITCODE -ne 0 -or !$pages.Count) { throw "Unable to measure page size on $Serial" }
return [int](($pages | Measure-Object -Minimum).Minimum)
