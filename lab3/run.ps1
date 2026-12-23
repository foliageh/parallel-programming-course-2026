# Stage 2 harness. The mock must be running (.\run-mock.ps1).
#   .\run.ps1 --impl lab3.StudentAggregator --rate 100
#   .\run.ps1 --impl lab3.StudentAggregator --sweep 50,100,200,500 --seconds 10
# Extra classpath (e.g. your own build dir): $env:CP="path"; .\run.ps1 ...
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    $cp = if ($env:CP) { "out;$($env:CP)" } else { "out" }
    # PowerShell parses unquoted comma-separated values (e.g. --sweep 50,100,200) as arrays; rejoin them.
    $forwarded = @(foreach ($a in $args) {
        if ($a -is [System.Array]) { $a -join ',' } else { [string]$a }
    })
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & java -Xmx2g -XX:+UseZGC -cp $cp lab3.Harness --data data @forwarded
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevEap
    }
    exit $code
} finally {
    Pop-Location
}
