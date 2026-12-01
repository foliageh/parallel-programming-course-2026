# Stage 1 route search runner & benchmark.
#   .\stage1.ps1 --mode seq --out out-seq.txt
#   .\stage1.ps1 --mode forkjoin --threads 12 --threshold 4096 --out out-fj.txt
#   .\stage1.ps1 --bench --warmup 2 --runs 7
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    if (-not (Test-Path out)) {
        & (Join-Path $PSScriptRoot "build.ps1")
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }
    $forwarded = @(foreach ($a in $args) {
        if ($a -is [System.Array]) { $a -join ',' } else { [string]$a }
    })
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & java -Xmx2g -cp out lab3.stage1.Stage1Main --data data @forwarded
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevEap
    }
    exit $code
} finally {
    Pop-Location
}
