# Checks your stage 1 output against data/expected-stage1.txt (ms= is ignored).
#   .\check.ps1 my-output.txt
param(
    [Parameter(Mandatory = $true, Position = 0)]
    [string]$OutputFile
)
$ErrorActionPreference = "Stop"
$resolved = (Resolve-Path $OutputFile).Path
Push-Location $PSScriptRoot
try {
    & java tools/Stage1Check.java $resolved data/expected-stage1.txt
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
