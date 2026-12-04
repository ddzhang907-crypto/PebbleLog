param([Parameter(Mandatory)][string]$RunDir)

$ErrorActionPreference = 'Stop'
$run = (Resolve-Path -LiteralPath $RunDir).Path
$report = Get-Content -Raw -Encoding UTF8 -LiteralPath (Join-Path $run 'run.json') | ConvertFrom-Json
$entries = @(Get-ChildItem -LiteralPath $run -File -Recurse | Where-Object {
    $_.Name -notin @('summary.md','summary.json')
} | Sort-Object FullName | ForEach-Object { $_.FullName.Substring($run.Length + 1).Replace('\','/') })
$report | Add-Member -NotePropertyName evidence -NotePropertyValue $entries -Force
$report | ConvertTo-Json -Depth 8 | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $run 'summary.json')
$summary = @("# PebbleLog verification $($report.id)", '',
    "$($report.status) / $($report.level) / $($report.utc) / Git $($report.commit)", '',
    '| Check | Result | Detail |', '|---|---|---|')
foreach ($step in $report.steps) {
    $detail = ([string]$step.detail).Replace('|','/').Replace([char]13,' ').Replace([char]10,' ')
    $summary += "| $($step.name) | $($step.status) | $detail |"
}
$summary += @('', '## Evidence', '')
$summary += @($entries | ForEach-Object { '- [' + $_ + '](' + $_ + ')' })
$summary | Set-Content -Encoding UTF8 -LiteralPath (Join-Path $run 'summary.md')
Write-Output "$($report.status) $run"
