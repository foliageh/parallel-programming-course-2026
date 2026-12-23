# Runs harness.py with the compiled Java worker.
# Examples:
#   .\run.ps1 --level 0
#   .\run.ps1 --level 1 --map-workers 4 --partitions 4
#   .\run.ps1
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    $outDir = Join-Path $PWD "out"
    if (-not (Test-Path $outDir)) {
        Write-Error "Directory '$outDir' not found. Run .\build.ps1 first."
        exit 1
    }

    $forwarded = @(foreach ($arg in $args) {
        if ($arg -is [System.Array]) { $arg -join ',' } else { [string]$arg }
    })

    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & python harness.py @forwarded --cmd java -cp $outDir Main
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevEap
    }
    exit $exitCode
} finally {
    Pop-Location
}
