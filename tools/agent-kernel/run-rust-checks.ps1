<#
.SYNOPSIS
    Runs the full Rust verification gate defined in docs/proposals/agent-2.0/06-rust-gates.md.
#>
[CmdletBinding()]
param(
    [switch] $IncludeAndroidBuild,
    [string] $OutputDir = (Join-Path $PSScriptRoot '..\..\app\build\generated\agentKernelJniLibs\default')
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$workspace = Join-Path $repoRoot 'native\agent-kernel'

Push-Location $workspace
try {
    Write-Host '== cargo fmt --check ==' -ForegroundColor Cyan
    cargo fmt --all -- --check
    if ($LASTEXITCODE -ne 0) { throw "fmt failed ($LASTEXITCODE)" }

    Write-Host '== cargo clippy --locked -D warnings ==' -ForegroundColor Cyan
    cargo clippy --workspace --all-targets --locked -- -D warnings
    if ($LASTEXITCODE -ne 0) { throw "clippy failed ($LASTEXITCODE)" }

    Write-Host '== cargo test (debug, locked) ==' -ForegroundColor Cyan
    cargo test --workspace --locked
    if ($LASTEXITCODE -ne 0) { throw "debug tests failed ($LASTEXITCODE)" }

    Write-Host '== cargo test (release, locked) ==' -ForegroundColor Cyan
    cargo test --workspace --release --locked
    if ($LASTEXITCODE -ne 0) { throw "release tests failed ($LASTEXITCODE)" }

    Write-Host '== cargo tree --locked ==' -ForegroundColor Cyan
    cargo tree --locked
    if ($LASTEXITCODE -ne 0) { throw "cargo tree failed ($LASTEXITCODE)" }
} finally {
    Pop-Location
}

if ($IncludeAndroidBuild) {
    & (Join-Path $PSScriptRoot 'build-android.ps1') -Abis @('arm64-v8a', 'x86_64') -MinSdk 26 -OutputDir $OutputDir
}
Write-Host 'RUST VERIFICATION OK' -ForegroundColor Green
