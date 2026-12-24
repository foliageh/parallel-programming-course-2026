# Runs Lab 4 scalability & traffic benchmarks and generates report plots.
# Examples:
#   .\bench.ps1
#   .\bench.ps1 --partitions 1,2,4,8,12 --runs 5 --warmup 1
#   .\bench.ps1 --plot-only
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    if (-not (Test-Path out)) {
        & .\build.ps1
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    $forwarded = @(foreach ($arg in $args) {
        if ($arg -is [System.Array]) { $arg -join ',' } else { [string]$arg }
    })
    & python tools\bench_and_plot.py @forwarded
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
