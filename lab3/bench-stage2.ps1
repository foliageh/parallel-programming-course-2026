# Runs official Stage 2 sweeps (--seconds 20 --warmup 5) and writes results/stage2/sweep.csv.
# Requires mock server running on 127.0.0.1:7700 (.\run-mock.ps1).
param(
    [int]$Seconds = 20,
    [int]$Warmup = 5,
    [int]$Port = 7700
)
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    $outDir = "results/stage2"
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $csvPath = Join-Path $outDir "sweep.csv"
    "label,impl,pool,rate,n,p50ms,p99ms,maxms,late_pct,partial_pct,answered_pct,wrong,orphans,limit_err,req_per_srch,threads,status" |
        Set-Content -Path $csvPath -Encoding UTF8

    function Invoke-Sweep([string]$Label, [string]$Impl, [string]$PoolLabel, [string]$Rates, [string[]]$ExtraArgs) {
        Write-Host "`n=== $Label (rates=$Rates, seconds=$Seconds, warmup=$Warmup) ==="
        $cmdArgs = @("--impl", $Impl, "--port", "$Port", "--sweep", $Rates, "--seconds", "$Seconds", "--warmup", "$Warmup") + $ExtraArgs
        $lines = & (Join-Path $PSScriptRoot "run.ps1") @cmdArgs
        foreach ($line in $lines) {
            Write-Host $line
            if ($line -match '^\s*(\d+)\s+(\d+)\s+([\d.\-]+)\s+([\d.\-]+)\s+([\d.\-]+)\s+([\d.\-]+)\s+([\d.\-]+)\s+([\d.\-]+)\s+(\d+)\s+(\d+)\s+(\d+)\s+([\d.\-]+)\s+(\d+)\s+([-\d]+)\s+(HOLDS|fails)\s*$') {
                $row = "$Label,$Impl,$PoolLabel,$($Matches[1]),$($Matches[2]),$($Matches[3]),$($Matches[4]),$($Matches[5]),$($Matches[6]),$($Matches[7]),$($Matches[8]),$($Matches[9]),$($Matches[10]),$($Matches[11]),$($Matches[12]),$($Matches[13]),$($Matches[15])"
                Add-Content -Path $csvPath -Value $row -Encoding UTF8
            }
        }
    }

    Invoke-Sweep "blocking_pool200" "lab3.stage2.BlockingAggregator" "200" "25,40,55,65,70,80" @("--opt", "pool=200")
    Invoke-Sweep "blocking_pool400" "lab3.stage2.BlockingAggregator" "400" "25,60,100,130,145,160" @("--opt", "pool=400")
    Invoke-Sweep "async" "lab3.stage2.AsyncAggregator" "0" "25,100,200,275,300,325,350" @()

    # Query mock STATS right after async sweep (captures saturated airlines)
    try {
        $tc = New-Object System.Net.Sockets.TcpClient("127.0.0.1", $Port)
        $stream = $tc.GetStream()
        $writer = New-Object System.IO.StreamWriter($stream)
        $reader = New-Object System.IO.StreamReader($stream)
        $writer.WriteLine("STATS")
        $writer.Flush()
        $statsJson = $reader.ReadLine()
        $tc.Close()
        $statsJson | Set-Content -Path (Join-Path $outDir "async_mock_stats.json") -Encoding UTF8
        Write-Host "`nSaved mock STATS to results/stage2/async_mock_stats.json"
    } catch {
        Write-Warning "Failed to fetch mock STATS: $_"
    }

    Write-Host "`nSaved Stage 2 sweep CSV to $(Resolve-Path $csvPath)"
} finally {
    Pop-Location
}
