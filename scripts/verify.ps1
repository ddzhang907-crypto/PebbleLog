param(
    [ValidateSet('fast','device','full')][string]$Level = 'fast',
    [string[]]$Serial,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$id = 'verify-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + $Level
$run = Join-Path $root "artifacts/test-runs/$id"
$null = New-Item -ItemType Directory -Path $run
$steps = [Collections.Generic.List[object]]::new()
$gradle = Join-Path $root 'gradlew.bat'
$base = @('-p', $root, '--console=plain')
if ($Offline) { $base += '--offline' }
$commit = (git -C $root rev-parse HEAD)
$gitState = @(git -C $root status --short)
$status = 'PASS'
function Result($Name, $State, $Detail) {
    $steps.Add([pscustomobject]@{name=$Name; status=$State; detail=$Detail})
}
function Checked([string]$Tool, [string[]]$Arguments, [string]$Log) {
    "$Tool $($Arguments -join ' ')" | Add-Content (Join-Path $run 'commands.log')
    $ErrorActionPreference = 'Continue'
    & $Tool @Arguments 2>&1 | Out-File -Encoding UTF8 -LiteralPath (Join-Path $run $Log)
    if ($LASTEXITCODE -ne 0) { throw "$Log (exit $LASTEXITCODE)" }
}
function Step([string]$Name, [scriptblock]$Action) {
    try {
        & $Action
        Result $Name 'PASS' ''
    } catch {
        $state = if ($_.Exception.Message -like 'BLOCKED *') { 'BLOCKED' } else { 'FAIL' }
        Result $Name $state $_.Exception.Message
        throw
    }
}
function GradleTasks([string[]]$Tasks, [string]$Label, [string[]]$Properties) {
    $prefix = $base + @($Properties | Where-Object { $_ })
    Checked $gradle ($prefix + @('tasks','--all')) "$Label-tasks.log"
    $catalog = Get-Content -LiteralPath (Join-Path $run "$Label-tasks.log")
    foreach ($task in $Tasks) {
        if (-not ($catalog -match ('^' + [regex]::Escape($task.TrimStart(':')) + '(\s|$)'))) {
            throw "BLOCKED Gradle task unavailable: $task"
        }
    }
    Checked $gradle ($prefix + $Tasks) "$Label.log"
}
function Instrument([string]$Target, [string]$Variant, [string]$DeviceDir) {
    $name = "pebblelog-sample-$Variant"
    $apkDir = Join-Path $root 'pebblelog-sample/build/outputs/apk'
    Checked $adb @('-s',$Target,'install','-r',"$apkDir/$Variant/$name.apk") "$DeviceDir/$Variant-install.log"
    Checked $adb @('-s',$Target,'install','-r',"$apkDir/androidTest/$Variant/$name-androidTest.apk") "$DeviceDir/$Variant-tests-install.log"
    $path = "$DeviceDir/$Variant-instrumentation.log"
    Checked $adb @('-s',$Target,'shell','am','instrument','-w',
        'dev.pebblelog.sample.test/androidx.test.runner.AndroidJUnitRunner') $path
    $testOutput = Get-Content -Raw -LiteralPath (Join-Path $run $path)
    if ($testOutput -notmatch '(?m)^OK \([1-9]\d* tests?\)' -or $testOutput -match 'FAILURES!!!|INSTRUMENTATION_FAILED') {
        throw "Instrumentation did not pass: $path"
    }
}
try {
    Step 'Android build' {
        if (-not $env:ANDROID_HOME -or -not $env:JAVA_HOME) { throw 'BLOCKED Set ANDROID_HOME and JAVA_HOME' }
        GradleTasks @(':pebblelog-android:assembleDebug',':pebblelog-sample:assembleDebug',':pebblelog-system:assembleDebug',':pebblelog-support:assembleDebug') 'debug' @()
    }
    $unitTasks = @(foreach ($module in Get-ChildItem -Directory -Path "$root/pebblelog-*") {
        $source = Join-Path $module.FullName 'src/test'
        if ((Test-Path -LiteralPath $source) -and (Get-ChildItem -Path $source -Include *.kt,*.java -Recurse -File)) {
            ":$($module.Name):testDebugUnitTest"
        }
    })
    if ($unitTasks) {
        Step 'JVM tests' { GradleTasks $unitTasks 'jvm' @() }
    } else { Result 'JVM tests' 'SKIPPED' 'No JVM test sources in the current modules' }
    Step 'Desktop portable format' {
        $cmakeBin = Join-Path $env:ANDROID_HOME 'cmake/3.22.1/bin'
        $build = Join-Path $root 'artifacts/native-build/windows'
        $generator = if ($env:CMAKE_GENERATOR) { $env:CMAKE_GENERATOR } else { 'Visual Studio 17 2022' }
        Checked "$cmakeBin/cmake.exe" @('-S',"$root/tests/native",'-B',$build,'-G',$generator) 'desktop-configure.log'
        Checked "$cmakeBin/cmake.exe" @('--build',$build,'--config','Release','--target','format_test') 'desktop-build.log'
        Checked "$cmakeBin/ctest.exe" @('--test-dir',$build,'-C','Release','--output-on-failure','--no-tests=error') 'desktop-tests.log'
    }
    if ($Level -eq 'fast') { Result 'Device checks' 'SKIPPED' 'fast level' }
    else {
        $adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
        Step 'Device selection' {
            if (-not $Serial) { throw 'BLOCKED Pass -Serial with each intended target' }
            $online = @(& $adb devices)
            foreach ($s in $Serial) {
                if (-not ($online -match ('^' + [regex]::Escape($s) + '\s+device\s*$'))) { throw "BLOCKED Unavailable device $s" }
            }
        }
        Step 'Instrumentation build' { GradleTasks @(':pebblelog-sample:assembleDebugAndroidTest') 'instrument' @() }
        if ($Level -eq 'full') {
            Step 'Release build' { GradleTasks @(':pebblelog-android:assembleRelease',':pebblelog-sample:assembleRelease',':pebblelog-system:assembleRelease',':pebblelog-support:assembleRelease',':support-cli:installDist') 'release' @() }
            Step 'Contract build' {
                GradleTasks @(':pebblelog-sample:assembleContract',':pebblelog-sample:assembleContractAndroidTest') 'contract' @('-PpebblelogContractTests')
            }
            Step 'Release AAR ELF alignment' {
                Add-Type -AssemblyName System.IO.Compression.FileSystem
                $elf = Join-Path $env:ANDROID_HOME 'ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe'
                $aar = [IO.Compression.ZipFile]::OpenRead("$root/pebblelog-android/build/outputs/aar/pebblelog-android-release.aar")
                try {
                    $entries = @($aar.Entries | Where-Object { $_.FullName -match '^jni/[\w-]+/[\w.+-]+\.so$' })
                    foreach ($abi in @('arm64-v8a','armeabi-v7a','x86_64')) {
                        if (-not $aar.GetEntry("jni/$abi/libpebblelog.so")) { throw "Missing product library for $abi" }
                    }
                    foreach ($entry in $entries) {
                        $name = $entry.FullName.Replace('/','-')
                        $library = Join-Path $run $name
                        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $library)
                        Checked $elf @('--wide','--program-headers','--dynamic','--dyn-syms',$library) "$name.log"
                        $report = & (Join-Path $PSScriptRoot 'read-elf-report.ps1') -Log "$run/$name.log"
                        if (-not $report.aligned16k) { throw "Unaligned LOAD segment in $name" }
                    }
                } finally { $aar.Dispose() }
            }
            Step 'Release AAR permission manifests' {
                foreach ($module in @('pebblelog-android','pebblelog-system','pebblelog-support')) {
                    $archive = [IO.Compression.ZipFile]::OpenRead("$root/$module/build/outputs/aar/$module-release.aar")
                    try {
                        $reader = [IO.StreamReader]::new($archive.GetEntry('AndroidManifest.xml').Open())
                        try { [xml]$manifest = $reader.ReadToEnd() } finally { $reader.Dispose() }
                        foreach ($node in $manifest.SelectNodes('//*[starts-with(local-name(),"uses-permission")]')) {
                            if ($node.GetAttribute('name','http://schemas.android.com/apk/res/android') -eq 'android.permission.READ_LOGS') {
                                throw "Unexpected default READ_LOGS declaration in $module"
                            }
                        }
                    } finally { $archive.Dispose() }
                }
            }
            Step 'APK zip alignment' {
                $zipalign = Join-Path $env:ANDROID_HOME 'build-tools/36.0.0/zipalign.exe'
                foreach ($v in @('debug','release')) {
                    Checked $zipalign @('-c','-P','16','-v','4',"$root/pebblelog-sample/build/outputs/apk/$v/pebblelog-sample-$v.apk") "zipalign-$v.log"
                }
            }
        }
        foreach ($s in $Serial) {
            $folder = $s -replace '[^a-zA-Z0-9_.-]', '_'
            $dir = Join-Path $run $folder
            $null = New-Item -ItemType Directory -Force -Path $dir
            Step "$s runtime" {
                foreach ($property in @('ro.product.cpu.abi','ro.build.version.sdk')) {
                    Checked $adb @('-s',$s,'shell','getprop',$property) "$folder/$property.log"
                }
                & (Join-Path $PSScriptRoot 'get-device-page-size.ps1') -Adb $adb -Serial $s |
                    Set-Content -Encoding utf8 (Join-Path $dir 'page.log')
                & (Join-Path $PSScriptRoot 'run-sample.ps1') -Serial $s -Apk "$root/pebblelog-sample/build/outputs/apk/debug/pebblelog-sample-debug.apk" -EvidenceDir "$dir/debug"
                Instrument $s 'debug' $folder
                & (Join-Path $root 'tests/native/run-android.ps1') -Serial $s -EvidenceDir "$dir/native" *> "$dir/native.log"
            }
            if ($Level -eq 'full') {
                Step "$s R8 and contract" {
                    & (Join-Path $PSScriptRoot 'run-sample.ps1') -Serial $s -Variant Release -Apk "$root/pebblelog-sample/build/outputs/apk/release/pebblelog-sample-release.apk" -EvidenceDir "$dir/release"
                    Instrument $s 'contract' $folder
                }
            }
        }
    }
} catch {
    $status = if ($_.Exception.Message -like 'BLOCKED *') { 'BLOCKED' } else { 'FAIL' }
    Write-Output $_.Exception.Message
} finally {
    [ordered]@{id=$id; utc=[DateTime]::UtcNow.ToString('o'); level=$Level; status=$status;
        commit=$commit; gitState=$gitState; devices=@($Serial); steps=$steps.ToArray()} |
        ConvertTo-Json -Depth 6 | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $run 'run.json')
    & (Join-Path $PSScriptRoot 'collect-evidence.ps1') -RunDir $run
}
if ($status -ne 'PASS') { throw "Verification $status. See $run" }
