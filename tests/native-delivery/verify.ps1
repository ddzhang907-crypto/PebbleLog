[CmdletBinding()]
param([Parameter(Mandatory)][string]$Serial)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
if (-not $env:ANDROID_HOME) { throw 'Set ANDROID_HOME to the project SDK first.' }
$sdk = $env:ANDROID_HOME
$adb = Join-Path $sdk 'platform-tools/adb.exe'
$readelf = Join-Path $sdk 'ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe'
$zipalign = Join-Path $sdk 'build-tools/36.0.0/zipalign.exe'
$gradle = Join-Path $root 'gradlew.bat'
$run = Join-Path $root ('artifacts/test-runs/V01-02-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$null = New-Item -ItemType Directory -Path $run
$abis = @('arm64-v8a', 'armeabi-v7a', 'x86_64')

function Invoke-Logged([string]$Command, [string[]]$Arguments, [string]$Log) {
    $ErrorActionPreference = 'Continue'
    & $Command @Arguments 2>&1 | Out-File -Encoding utf8 -FilePath $Log
    if ($LASTEXITCODE -ne 0) {
        throw ("Command failed: {0} {1}{2}{3}" -f $Command, ($Arguments -join ' '),
            [Environment]::NewLine, ((Get-Content -Tail 35 -LiteralPath $Log) -join [Environment]::NewLine))
    }
}

function Build-Fixture([string]$Task, [string[]]$Properties, [string]$Log) {
    Invoke-Logged $gradle (@('--console=plain','-p',$root,'-PpebblelogDeliveryEvaluation',$Task) + $Properties) $Log
}

function Read-Library([string]$File, [string]$Log) {
    Invoke-Logged $readelf @('--wide','--program-headers','--dynamic','--dyn-syms',$File) $Log
    $lines = Get-Content -LiteralPath $Log
    $loads = @($lines | Where-Object { $_ -match '^\s*LOAD\s' })
    if (-not $loads.Count) { throw "Missing LOAD segments: $File" }
    $aligned = $true
    foreach ($load in $loads) {
        $fields = $load.Trim() -split '\s+'
        $offset = [Convert]::ToInt64($fields[1].Substring(2),16)
        $address = [Convert]::ToInt64($fields[2].Substring(2),16)
        $alignment = [Convert]::ToInt64($fields[-1].Substring(2),16)
        if ($alignment -lt 16384 -or (($address - $offset) % 16384) -ne 0) { $aligned = $false }
    }
    $needed = @($lines | ForEach-Object { if ($_ -match '\(NEEDED\).*\[(.*?)\]') { $Matches[1] } })
    $exports = @($lines | ForEach-Object {
        if ($_ -match '\s(?:GLOBAL|WEAK)\s+DEFAULT\s+\d+\s+(\S+)') { $Matches[1] }
    })
    [pscustomobject]@{ aligned16k=$aligned; needed=$needed; exports=$exports }
}

function Test-Host([string]$Label, [string]$Mode, [string]$HostStl, [string[]]$Extra) {
    $dir = Join-Path $run $Label
    $null = New-Item -ItemType Directory -Path $dir
    $properties = @("-PdeliveryMode=$Mode","-PdeliveryHostRuntime=$HostStl") + $Extra
    Build-Fixture ':evaluation:host:assembleRelease' $properties (Join-Path $dir 'build.log')
    $apk = Join-Path $dir 'host.apk'
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'host/build/outputs/apk/release/host-release.apk') -Destination $apk
    Invoke-Logged $zipalign @('-c','-P','16','-v','4',$apk) (Join-Path $dir 'zipalign.log')
    $archive = [IO.Compression.ZipFile]::OpenRead($apk)
    $libraries = [ordered]@{}
    try {
        foreach ($entry in $archive.Entries) {
            if ($entry.FullName -notmatch '^lib/([^/]+)/([^/]+\.so)$') { continue }
            $abi = $Matches[1]
            $soname = $Matches[2]
            $key = "$abi/$soname"
            if ($libraries.Contains($key)) { throw "Duplicate library $key" }
            $path = Join-Path $dir "$abi-$soname"
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,$path)
            $libraries[$key] = Read-Library $path "$path.elf.log"
        }
    } finally { $archive.Dispose() }
    foreach ($abi in $abis) {
        if (-not $libraries.Contains("$abi/libhostprobe.so")) { throw "Missing host SDK library on $abi" }
        if ($Mode -ne 'baseline') {
            $candidate = $libraries["$abi/libpebblelog.so"]
            if (-not $candidate -or 'pb_delivery_probe' -notin $candidate.exports -or
                'JNI_OnLoad' -notin $candidate.exports -or
                'libpebblelog.so' -notin $libraries["$abi/libhostprobe.so"].needed) {
                throw "Binary C consumer contract failed on $abi"
            }
        }
    }
    Invoke-Logged $adb @('-s',$Serial,'install','-r','-t',$apk) (Join-Path $dir 'install.log')
    $deviceLog = Join-Path $dir 'device.log'
    Invoke-Logged $adb @('-s',$Serial,'shell','am','instrument','-w','dev.pebblelog.delivery/.DeliveryRunner') $deviceLog
    if (-not (Select-String -Quiet -LiteralPath $deviceLog -Pattern 'delivery=PASS') -or
        -not (Select-String -Quiet -LiteralPath $deviceLog -Pattern 'INSTRUMENTATION_CODE: -1')) {
        throw "Mixed host call failed. See $deviceLog"
    }
    $misaligned = @($libraries.Keys | Where-Object { -not $libraries[$_].aligned16k })
    $bytes = (Get-Item -LiteralPath $apk).Length
    Write-Host "$Label device=PASS apk=$bytes misaligned=$($misaligned -join ',')"
    [pscustomobject]@{ label=$Label; bytes=$bytes; device='PASS'; zip16k=$true; misaligned=$misaligned; libraries=$libraries }
}

$results = @()
Write-Host "Evidence: $run"
foreach ($stl in @('c++_static','c++_shared')) {
    $results += Test-Host "baseline-$stl" 'baseline' $stl @()
}
foreach ($runtime in @('none','c++_static','c++_shared')) {
    Build-Fixture ':evaluation:pebblelog:assembleRelease' @("-PdeliveryRuntime=$runtime") (Join-Path $run "candidate-$runtime.log")
    $aar = Join-Path $run "candidate-$runtime.aar"
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'candidate/build/outputs/aar/pebblelog-release.aar') -Destination $aar
    $extracted = Join-Path $run "aar-$runtime"
    [IO.Compression.ZipFile]::ExtractToDirectory($aar,$extracted)
    $hostRuntime = if ($runtime -eq 'c++_shared') { $runtime } else { 'c++_static' }
    foreach ($mode in @('prefab','explicit')) {
        $extra = @("-PdeliveryAar=$aar","-PdeliveryExtracted=$($extracted.Replace('\','/'))")
        $label = "$runtime-$mode"
        try {
            $results += Test-Host $label $mode $hostRuntime $extra
        } catch {
            $buildLog = Join-Path $run "$label/build.log"
            if ($runtime -eq 'c++_static' -and $mode -eq 'prefab' -and
                (Select-String -Quiet -LiteralPath $buildLog -SimpleMatch 'statically linked STL and cannot be used')) {
                Write-Host "$label rejected by Prefab's STL compatibility check"
                $results += [pscustomobject]@{ label=$label; build='REJECTED_STATIC_STL'; device='SKIPPED' }
            } else { throw }
        }
    }
}
$results | ConvertTo-Json -Depth 8 | Out-File -Encoding utf8 (Join-Path $run 'matrix.json')
foreach ($result in $results) {
    if ($result.build -eq 'REJECTED_STATIC_STL') { continue }
    $unexpected = @($result.misaligned | Where-Object {
        $_ -ne 'armeabi-v7a/libc++_shared.so' -or $result.label -notmatch 'shared'
    })
    if ($unexpected.Count) { throw "Unexpected misalignment in $($result.label): $unexpected" }
}
