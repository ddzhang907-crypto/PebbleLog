param([Parameter(Mandatory)][string]$Log)

$lines = Get-Content -LiteralPath $Log
$loads = @($lines | Where-Object { $_ -match '^\s*LOAD\s' })
if (-not $loads.Count) { throw "Missing LOAD segments in $Log" }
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
