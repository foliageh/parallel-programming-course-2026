# Generates data/schedule.bin (and queries.txt, airlines.conf) from the seed, then prints its sha256.
#   .\gen.ps1 [--seed 2026]
$ErrorActionPreference = "Stop"
$expectedHash = "c0523277c3f260f3482c2947cd3e08f882904186cc79d3a20e6194a5d2e0da7d"
Push-Location $PSScriptRoot
try {
    & java tools/Gen.java --seed 2026 --out data @args
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    # Normalize generated text files to LF so git status stays clean on Windows.
    foreach ($f in @("data/queries.txt", "data/airlines.conf")) {
        if (Test-Path $f) {
            $p = (Resolve-Path $f).Path
            $text = [System.IO.File]::ReadAllText($p) -replace "`r`n", "`n"
            [System.IO.File]::WriteAllText($p, $text, [System.Text.UTF8Encoding]::new($false))
        }
    }
    $hash = (Get-FileHash -Algorithm SHA256 data/schedule.bin).Hash.ToLowerInvariant()
    Write-Host "$hash  data/schedule.bin"
    if ($args.Count -eq 0) {
        if ($hash -eq $expectedHash) {
            Write-Host "SHA-256 OK"
        } else {
            Write-Error "SHA-256 mismatch! Expected: $expectedHash"
            exit 1
        }
    }
} finally {
    Pop-Location
}
