param([Parameter(Mandatory)][string]$FourKb, [Parameter(Mandatory)][string]$SixteenKb)
$ErrorActionPreference = 'Stop'
if ($FourKb -eq $SixteenKb -or ($FourKb,$SixteenKb -match '[^A-Za-z0-9_.:-]')) { throw 'Select two distinct test devices.' }
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
$run = 'cross-pages-' + [Guid]::NewGuid().ToString('N').Substring(0,12)
$evidence = New-Item -ItemType Directory -Path (Join-Path $root "artifacts/test-runs/$run")
$remote = "/data/local/tmp/$run"
$reader = '/data/local/tmp/pebblelog-segment_store_test'
function Device([string]$Serial, [string[]]$Arguments) {
    $ErrorActionPreference = 'Continue'
    $result = & $adb -s $Serial @Arguments
    if ($LASTEXITCODE) { throw "$Serial adb $($Arguments[0]) failed" }
    $result
}
$pages = @{}
$sets = @{}
foreach ($s in @($FourKb,$SixteenKb)) {
    $pages[$s] = & (Join-Path $root 'scripts/get-device-page-size.ps1') -Adb $adb -Serial $s
    $expected = if ($s -eq $FourKb) { 4096 } else { 16384 }
    if ($pages[$s] -ne $expected) { throw "Expected page size $expected on $s" }
    $abi = ((Device $s @('shell','getprop','ro.product.cpu.abi')) -join '').Trim()
    $binary = Join-Path $root "artifacts/native-build/$abi/segment_store_test"
    if (!(Test-Path $binary)) { throw 'Build native tests first using run-android.ps1.' }
    Device $s @('push',$binary,$reader)
    Device $s @('shell','chmod','700',$reader)
    Device $s @('shell','mkdir',$remote)
    Device $s @('shell',$reader,'--write-pages',$remote)
    $folder = New-Item -ItemType Directory -Path (Join-Path $evidence.FullName "$expected")
    $names = @(Device $s @('shell','ls',"$remote/pebblelog/p-roundtrip") | ForEach-Object { $_.Trim() } | Where-Object { $_ })
    if ($names.Count -ne 2 -or @($names | Where-Object { $_ -notmatch '^pb-[0-9]+-[0-9]+-[0-9a-f]{32}\.pblog$' }).Count) {
        throw 'Expected two sealed product files'
    }
    $sets[$s] = @($names | ForEach-Object {
        $local = Join-Path $folder.FullName $_
        $null = Device $s @('pull',"$remote/pebblelog/p-roundtrip/$_",$local)
        $local
    })
}
foreach ($src in @($FourKb,$SixteenKb)) {
    $dst = if ($src -eq $FourKb) { $SixteenKb } else { $FourKb }
    $files = @()
    foreach ($local in $sets[$src]) {
        $name = Split-Path -Leaf $local
        $files += "$remote/$name"
        Device $dst @('push',$local,"$remote/$name")
    }
    $ok = Device $dst (@('shell',$reader,'--read-pages',[string]$pages[$src]) + $files)
    if ($ok -notmatch '^PASS source_page=') { throw 'Cross-reader did not confirm all records' }
    $ok | Tee-Object -FilePath (Join-Path $evidence.FullName "$($pages[$src])-to-$($pages[$dst]).txt")
    foreach ($file in $files) { Device $dst @('shell','rm',$file) }
}
foreach ($s in @($FourKb,$SixteenKb)) {
    foreach ($local in $sets[$s]) {
        Device $s @('shell','rm',"$remote/pebblelog/p-roundtrip/$(Split-Path -Leaf $local)")
    }
    Device $s @('shell','rm',"$remote/pebblelog/p-roundtrip/.pebblelog.lock",
        "$remote/.pebblelog-budget.lock","$remote/.pebblelog-retention.lock")
    Device $s @('shell','rmdir',"$remote/pebblelog/p-roundtrip","$remote/pebblelog",$remote)
}
Write-Output "Evidence $($evidence.FullName)"
