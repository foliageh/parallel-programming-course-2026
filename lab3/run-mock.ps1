# Airline mock (Java) on 127.0.0.1:7700. Leave it running in a separate terminal.
#   .\run-mock.ps1 [--port 7700] [--airlines data/airlines.conf]
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    $outDir = "mock/out"
    $srcFiles = @(Get-ChildItem -Path "mock/src" -Filter "*.java" -Recurse | ForEach-Object { $_.FullName })
    $srcFiles += @(
        (Resolve-Path "src/lab3/Pricing.java").Path,
        (Resolve-Path "src/lab3/Schedule.java").Path,
        (Resolve-Path "src/lab3/Flight.java").Path,
        (Resolve-Path "src/lab3/PriceKey.java").Path
    )

    $needsBuild = -not (Test-Path $outDir)
    if (-not $needsBuild) {
        $outFiles = Get-ChildItem -Path $outDir -Filter "*.class" -Recurse -ErrorAction SilentlyContinue
        if (-not $outFiles) {
            $needsBuild = $true
        } else {
            $oldestBuild = ($outFiles | Measure-Object LastWriteTime -Minimum).Minimum
            $newestSrc = ($srcFiles | ForEach-Object { (Get-Item $_).LastWriteTime } | Measure-Object -Maximum).Maximum
            if ($newestSrc -gt $oldestBuild) { $needsBuild = $true }
        }
    }

    if ($needsBuild) {
        if (Test-Path $outDir) { Remove-Item -Recurse -Force $outDir }
        New-Item -ItemType Directory -Path $outDir | Out-Null
        & javac --release 21 -encoding UTF-8 -d $outDir @srcFiles
        if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    }

    & java -Xmx3g -XX:+UseZGC -cp $outDir lab3mock.Mock --schedule data/schedule.bin --airlines data/airlines.conf @args
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
