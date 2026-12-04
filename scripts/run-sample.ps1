param(
    [Parameter(Mandatory)][string]$Serial,
    [ValidateSet('Debug','Release')][string]$Variant = 'Debug',
    [string]$Apk,
    [string]$EvidenceDir
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $env:ANDROID_HOME) { throw 'Set ANDROID_HOME first.' }
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
if (-not $EvidenceDir) {
    $EvidenceDir = Join-Path $root ('artifacts/test-runs/sample-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + $Variant)
}
$null = New-Item -ItemType Directory -Force -Path $EvidenceDir
function Device([string[]]$Arguments) {
    & $adb -s $Serial @Arguments
    if ($LASTEXITCODE -ne 0) { throw ("ADB failed: " + ($Arguments -join ' ')) }
}

if (-not $Apk) {
    & (Join-Path $root 'gradlew.bat') -p $root --console=plain ":pebblelog-sample:assemble$Variant" |
        Tee-Object (Join-Path $EvidenceDir 'build.log')
    if ($LASTEXITCODE -ne 0) { throw 'Sample build failed' }
    $variantDir = $Variant.ToLowerInvariant()
    $Apk = Join-Path $root "pebblelog-sample/build/outputs/apk/$variantDir/pebblelog-sample-$variantDir.apk"
}
$apkFile = (Resolve-Path -LiteralPath $Apk).Path
Get-FileHash -Algorithm SHA256 -LiteralPath $apkFile | Select-Object -ExpandProperty Hash |
    Set-Content (Join-Path $EvidenceDir 'apk.sha256')
if ((Device @('get-state')) -ne 'device') { throw 'Target is unavailable' }
$page = & (Join-Path $PSScriptRoot 'get-device-page-size.ps1') -Adb $adb -Serial $Serial
Device @('install', '-r', $apkFile) | Tee-Object (Join-Path $EvidenceDir 'install.log')
$activity = 'dev.pebblelog.sample/.MainActivity'
Device @('shell','am','start','-W','-S','-n',$activity) | Tee-Object (Join-Path $EvidenceDir 'launch.log')

$expires = [DateTime]::UtcNow.AddSeconds(20)
do {
    $processes = @(Device @('shell','ps'))
    $header = @($processes[0].Trim() -split '\s+')
    $pidColumn = [array]::IndexOf($header, 'PID')
    $targetProcess = $processes | Where-Object { $_ -match '\sdev\.pebblelog\.sample\s*$' } | Select-Object -First 1
    if ($targetProcess -and $pidColumn -ge 0) {
        $appPid = ($targetProcess.Trim() -split '\s+')[$pidColumn]
        $lines = @(Device @('logcat','-d','-v','threadtime','-s','PebbleLogSmoke:I','PebbleLogIngress:I','*:S') |
            Where-Object { $_ -match ("^\S+\s+\S+\s+" + $appPid + '\s+') })
        $lines | Set-Content -Encoding UTF8 (Join-Path $EvidenceDir 'sample.log')
        if ($lines -match 'PebbleLogSmoke\s*:\s*FAIL') { throw 'JNI Smoke reported failure' }
        $ingress = $lines -match 'PebbleLogIngress\s*:\s*pre=-1 init=READY kotlin=1 java=1 invalid=-3 flush=COMPLETED'
        if ($ingress -and $lines -match ('PebbleLogSmoke\s*:\s*PASS build=C\+\+17/\S+ pageSize=' + $page + ' kotlin=-5 java=2147483648\b')) {
            Write-Output "PASS $Variant JNI Smoke and storage flush, page size $page. Evidence $EvidenceDir"
            return
        }
    }
    Start-Sleep -Milliseconds 200
} while ([DateTime]::UtcNow -lt $expires)
throw 'No matching JNI and storage results from the launched Sample process'
