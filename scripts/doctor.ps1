param([string[]]$Serial)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$problems = [Collections.Generic.List[string]]::new()
function Report([string]$Name, [bool]$Valid, [string]$Detail) {
    if ($Valid) { Write-Output "PASS $Name $Detail" }
    else { Write-Output "BLOCKED $Name $Detail"; $problems.Add($Name) }
}

$jdkReady = $env:JAVA_HOME -and (Test-Path -LiteralPath "$env:JAVA_HOME/bin/javac.exe")
Report 'JDK' ([bool]$jdkReady) 'JAVA_HOME must contain a JDK with javac'
if ($jdkReady) {
    $javac = & "$env:JAVA_HOME/bin/javac.exe" -version
    Report 'javac' ($LASTEXITCODE -eq 0 -and ($javac -join ' ') -match '^javac 23(?:\.|$)') "$javac"
    $gradle = & (Join-Path $root 'gradlew.bat') --version
    $gradleCode = $LASTEXITCODE
    Report 'Wrapper' ($gradleCode -eq 0 -and ($gradle -match '^Gradle 9\.6\.0$').Count -gt 0) 'Gradle 9.6.0'
    Report 'Launcher JVM' (($gradle -match '^Launcher JVM:\s+23\b').Count -gt 0) 'JDK 23'
}
$agp = Get-Content -LiteralPath (Join-Path $root 'settings.gradle') -Raw
Report 'AGP' ($agp -match "agpVersion\s*=\s*'9\.4\.1'") '9.4.1'
$sdk = $env:ANDROID_HOME
$properties = Join-Path $root 'local.properties'
if (Test-Path -LiteralPath $properties) {
    $property = Get-Content -LiteralPath $properties | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -Last 1
    if ($property) { $sdk = (($property -split '=', 2)[1].Trim() -replace '\\([\\: =])', '$1') }
}
if (-not $sdk -or -not (Test-Path -LiteralPath $sdk -PathType Container)) {
    Report 'SDK' $false 'Configure sdk.dir or ANDROID_HOME'
} else {
    foreach ($file in @('platforms/android-37.0/android.jar', 'build-tools/36.0.0/aapt2.exe',
        'build-tools/36.0.0/zipalign.exe', 'cmake/3.22.1/bin/cmake.exe', 'cmake/3.22.1/bin/ninja.exe',
        'ndk/29.0.14206865/build/cmake/android.toolchain.cmake', 'platform-tools/adb.exe')) {
        Report $file (Test-Path -LiteralPath (Join-Path $sdk $file) -PathType Leaf) ''
    }
    $revision = Join-Path $sdk 'ndk/29.0.14206865/source.properties'
    Report 'NDK revision' ((Test-Path -LiteralPath $revision) -and
        ((Get-Content -Raw -LiteralPath $revision) -match '(?m)^Pkg.Revision\s*=\s*29\.0\.14206865\s*$')) 'r29'
    $adb = Join-Path $sdk 'platform-tools/adb.exe'
    if (Test-Path -LiteralPath $adb) {
        $devices = @(& $adb devices)
        Report 'ADB server' ($LASTEXITCODE -eq 0) ''
        if (-not $Serial) {
            $Serial = @($devices | ForEach-Object {
                if ($_ -match '^(emulator-\d+)\s+device\s*$') { $Matches[1] }
            })
        }
        if (-not $Serial) { Report 'device' $false 'Start an emulator or pass -Serial' }
        foreach ($device in $Serial) {
            $online = @($devices -match ('^' + [regex]::Escape($device) + '\s+device\s*$')).Count -gt 0
            Report "ADB $device" $online 'target online'
            if ($online) {
                try {
                    $page = & (Join-Path $PSScriptRoot 'get-device-page-size.ps1') -Adb $adb -Serial $device
                    Report "page $device" ($page -in @(4096,16384)) ([string]$page)
                } catch { Report "page $device" $false 'measurement unavailable' }
            }
        }
    }
}
if ($problems.Count) { throw ('Missing or unusable: ' + ($problems -join ', ')) }
