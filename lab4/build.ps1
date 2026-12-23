# Compiles the broker client and student worker into out/. JDK 17+.
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    if (Test-Path out) { Remove-Item -Recurse -Force out }
    New-Item -ItemType Directory -Path out | Out-Null
    $sourceFiles = Get-ChildItem -Path src -Filter "*.java" -Recurse | ForEach-Object { $_.FullName }
    & javac --release 17 -encoding UTF-8 -d out @sourceFiles
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    Write-Host "Built into $(Join-Path $PWD 'out')"
} finally {
    Pop-Location
}
