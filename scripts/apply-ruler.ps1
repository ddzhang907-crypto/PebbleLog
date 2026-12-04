[CmdletBinding()]
param(
    [switch]$Apply
)

$ErrorActionPreference = "Stop"

$RulerVersion = "0.3.46"
$RepoRoot = Split-Path -Parent $PSScriptRoot

Push-Location $RepoRoot
try {
    $nodeCommand = Get-Command "node" -ErrorAction SilentlyContinue
    if (-not $nodeCommand) {
        throw "Node.js was not found. Install a Ruler-supported Node.js version first."
    }

    $nodeVersionText = (& node --version).Trim()
    if ($LASTEXITCODE -ne 0) {
        throw "Unable to read Node.js version."
    }

    $match = [regex]::Match($nodeVersionText, '^v(?<major>\d+)\.(?<minor>\d+)\.(?<patch>\d+)')
    if (-not $match.Success) {
        throw "Unrecognized Node.js version: $nodeVersionText"
    }

    $major = [int]$match.Groups["major"].Value
    $minor = [int]$match.Groups["minor"].Value

    $supported = (
        ($major -eq 20 -and $minor -ge 19) -or
        ($major -eq 22 -and $minor -ge 12) -or
        ($major -ge 23)
    )

    if (-not $supported) {
        throw "Unsupported Node.js version $nodeVersionText. Ruler requires ^20.19.0, ^22.12.0 or >=23."
    }

    $npxCommand = Get-Command "npx.cmd" -ErrorAction SilentlyContinue
    if (-not $npxCommand) {
        $npxCommand = Get-Command "npx" -ErrorAction SilentlyContinue
    }
    if (-not $npxCommand) {
        throw "npx was not found. Reinstall/repair Node.js so npm and npx are available."
    }

    $arguments = @(
        "--yes",
        "@intellectronica/ruler@$RulerVersion",
        "apply",
        "--agents", "codex",
        "--no-mcp",
        "--no-gitignore"
    )

    if (-not $Apply) {
        $arguments += "--dry-run"
        Write-Host "Ruler dry-run only. No generated files will be intentionally written." -ForegroundColor Cyan
    }
    else {
        Write-Host "Applying Ruler $RulerVersion for Codex..." -ForegroundColor Cyan
    }

    & $npxCommand.Source @arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Ruler exited with code $LASTEXITCODE."
    }

    if ($Apply) {
        $missing = @()

        if (-not (Test-Path (Join-Path $RepoRoot "AGENTS.md"))) {
            $missing += "AGENTS.md"
        }

        $skillNames = @(
            "implement-slice",
            "verify-android",
            "architecture-sync",
            "prepare-commit"
        )

        foreach ($skillName in $skillNames) {
            $skillPath = Join-Path $RepoRoot ".agents\skills\$skillName\SKILL.md"
            if (-not (Test-Path $skillPath)) {
                $missing += ".agents/skills/$skillName/SKILL.md"
            }
        }

        if ($missing.Count -gt 0) {
            throw ("Ruler completed but expected generated files are missing:`n - " + ($missing -join "`n - "))
        }

        Write-Host ""
        Write-Host "Ruler generation completed." -ForegroundColor Green
        Write-Host "Generated AGENTS.md and all four Codex Skills were found."
        Write-Host "Review the generated files and run git status before committing."
    }
    else {
        Write-Host ""
        Write-Host "Preview completed. To write generated files, run:" -ForegroundColor Yellow
        Write-Host ".\scripts\apply-ruler.ps1 -Apply"
    }
}
finally {
    Pop-Location
}
