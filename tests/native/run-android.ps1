param([Parameter(Mandatory)][string[]]$Serial, [string]$EvidenceDir)

$ErrorActionPreference = 'Stop'
if (-not $env:ANDROID_HOME) { throw 'Set ANDROID_HOME to the Android SDK.' }
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$cmakeBin = Join-Path $env:ANDROID_HOME 'cmake/3.22.1/bin'
$cmake = Join-Path $cmakeBin 'cmake.exe'
$toolchain = Join-Path $env:ANDROID_HOME 'ndk/29.0.14206865/build/cmake/android.toolchain.cmake'
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
if (-not $EvidenceDir) {
    $EvidenceDir = Join-Path $root ('artifacts/test-runs/native-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
}
$null = New-Item -ItemType Directory -Force -Path $EvidenceDir
$targets = @('writer_queue_test', 'format_test', 'segment_store_test', 'recovery_test', 'rotation_test', 'policy_test', 'storage_budget_test')

function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    $ErrorActionPreference = 'Continue'
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with $LASTEXITCODE" }
}

foreach ($device in $Serial) {
    $deviceFile = $device -replace '[^a-zA-Z0-9_.-]', '_'
    $abi = ((Invoke-Checked $adb @('-s', $device, 'shell', 'getprop', 'ro.product.cpu.abi')) -join '').Trim()
    if ($abi -notin @('arm64-v8a', 'armeabi-v7a', 'x86_64')) { throw "Unsupported ABI $abi" }
    $page = & (Join-Path $root 'scripts/get-device-page-size.ps1') -Adb $adb -Serial $device
    $build = Join-Path $root "artifacts/native-build/$abi"
    $configure = @('-S', $PSScriptRoot, '-B', $build, '-G', 'Ninja',
        "-DCMAKE_MAKE_PROGRAM=$cmakeBin/ninja.exe", "-DCMAKE_TOOLCHAIN_FILE=$toolchain",
        "-DANDROID_ABI=$abi", '-DANDROID_PLATFORM=android-23', '-DANDROID_STL=c++_static')
    Invoke-Checked $cmake $configure
    Invoke-Checked $cmake (@('--build', $build, '--target') + $targets)
    foreach ($target in $targets) {
        $remote = "/data/local/tmp/pebblelog-$target"
        Invoke-Checked $adb @('-s', $device, 'push', (Join-Path $build $target), $remote)
        Invoke-Checked $adb @('-s', $device, 'shell', 'chmod', '700', $remote)
        $testCommand = $remote
        if ($target -eq 'format_test') {
            $fixture = '/data/local/tmp/pebblelog-v1.pblog'
            Invoke-Checked $adb @('-s', $device, 'push', (Join-Path $root 'tests/fixtures/v1.pblog'), $fixture)
            $testCommand += " $fixture"
        }
        $testCommand += '; code=$?; echo PEBBLELOG_TEST_EXIT=$code'
        $lines = @(Invoke-Checked $adb @('-s',$device,'shell',$testCommand))
        $lines | Tee-Object -FilePath (Join-Path $EvidenceDir "$deviceFile-$abi-$page-$target.log")
        if (!($lines -match '^PEBBLELOG_TEST_EXIT=0\s*$') -or !($lines -match '^PASS\b')) {
            throw "$target failed on $device"
        }
    }
}
Write-Output ("Evidence " + (Split-Path -Leaf $EvidenceDir))
