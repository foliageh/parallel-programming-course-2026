# Compiles the kit and your code into out/. Java 21.
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    if (Test-Path out) { Remove-Item -Recurse -Force out }
    New-Item -ItemType Directory -Path out | Out-Null
    $files = Get-ChildItem -Path src -Filter "*.java" -Recurse | ForEach-Object { $_.FullName }
    & javac --release 21 -encoding UTF-8 -d out @files
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    Write-Host "built into $(Join-Path $PWD 'out')"
} finally {
    Pop-Location
}
