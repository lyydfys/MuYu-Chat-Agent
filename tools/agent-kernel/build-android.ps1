<#
.SYNOPSIS
    Controlled Android NDK build for libmca_agent_kernel.so (R01).
.DESCRIPTION
    Cross-compiles crates/android-jni for the requested ABIs using the repo-pinned NDK LLVM clang
    wrapper, verifies ELF architecture, LOAD alignment (16 KB), and emits SHA-256 provenance.
    Does not mutate system PATH or write into source jniLibs.
#>
[CmdletBinding()]
param(
    [string[]] $Abis = @('arm64-v8a', 'x86_64'),
    [int] $MinSdk = 26,
    [string] $NdkDir = $env:ANDROID_NDK,
    [string] $OutputDir = (Join-Path $PSScriptRoot '..\..\app\build\generated\agentKernelJniLibs\default'),
    [switch] $Release = $true
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$workspace = Join-Path $repoRoot 'native\agent-kernel'
if (-not $NdkDir -and $env:ANDROID_HOME) {
    $NdkDir = Join-Path $env:ANDROID_HOME 'ndk/29.0.13113456'
}
if (-not $NdkDir) { throw 'Pass -NdkDir or set ANDROID_NDK or ANDROID_HOME.' }
$llvmBin = Join-Path $NdkDir 'toolchains\llvm\prebuilt\windows-x86_64\bin'
if (-not (Test-Path $llvmBin)) {
    throw "NDK LLVM bin directory not found: $llvmBin"
}

$readelf = Join-Path $llvmBin 'llvm-readelf.exe'
$cargoTargetMap = @{
    'arm64-v8a' = @{ Triple = 'aarch64-linux-android'; Clang = "aarch64-linux-android$MinSdk-clang.cmd"; EnvKey = 'CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER'; ExpectedMachine = 'AArch64' }
    'x86_64'    = @{ Triple = 'x86_64-linux-android';  Clang = "x86_64-linux-android$MinSdk-clang.cmd";  EnvKey = 'CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER';  ExpectedMachine = 'Advanced Micro Devices X86-64' }
}

New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null
$manifest = @()

$normalizedAbis = @()
foreach ($entry in $Abis) {
    foreach ($part in ($entry -split ',')) {
        $trimmed = $part.Trim()
        if ($trimmed) { $normalizedAbis += $trimmed }
    }
}
$Abis = $normalizedAbis

Push-Location $workspace
try {
    foreach ($abi in $Abis) {
        if (-not $cargoTargetMap.ContainsKey($abi)) {
            throw "Unsupported ABI for mca_agent_kernel: $abi"
        }
        $spec = $cargoTargetMap[$abi]
        $linker = Join-Path $llvmBin $spec.Clang
        if (-not (Test-Path $linker)) {
            throw "NDK clang wrapper missing: $linker"
        }
        $triple = $spec.Triple
        Write-Host "== Building libmca_agent_kernel.so for $abi ($triple, API $MinSdk) ==" -ForegroundColor Cyan

        Set-Item -Path "Env:$($spec.EnvKey)" -Value $linker
        # Enforce 16 KB page alignment on Android LOAD segments (Google Play / Android 15+ requirement)
        $envKeyFlags = "CARGO_TARGET_$($triple.ToUpper().Replace('-','_'))_RUSTFLAGS"
        Set-Item -Path "Env:$envKeyFlags" -Value "-C link-arg=-Wl,-z,max-page-size=16384"

        $args = @('build', '--locked', '-p', 'mca-agent-jni', '--target', $triple)
        if ($Release) { $args += '--release' }
        & cargo @args
        if ($LASTEXITCODE -ne 0) {
            throw "cargo build failed for $triple (exit $LASTEXITCODE)"
        }

        $profileDir = if ($Release) { 'release' } else { 'debug' }
        $builtSo = Join-Path $workspace "target\$triple\$profileDir\libmca_agent_kernel.so"
        if (-not (Test-Path $builtSo)) {
            throw "Expected native artifact missing: $builtSo"
        }

        $abiOutDir = Join-Path $OutputDir $abi
        New-Item -ItemType Directory -Force -Path $abiOutDir | Out-Null
        $destSo = Join-Path $abiOutDir 'libmca_agent_kernel.so'
        Copy-Item -LiteralPath $builtSo -Destination $destSo -Force

        $sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $destSo).Hash.ToLowerInvariant()
        $size = (Get-Item -LiteralPath $destSo).Length

        $elfHeader = & $readelf -h $destSo 2>&1 | Out-String
        if ($elfHeader -notmatch [regex]::Escape($spec.ExpectedMachine)) {
            throw "ELF machine mismatch for $destSo. Expected '$($spec.ExpectedMachine)'."
        }
        $elfProg = & $readelf -l $destSo 2>&1 | Out-String
        $needed = & $readelf -d $destSo 2>&1 | Select-String 'NEEDED' | ForEach-Object { $_.Line.Trim() }
        $syms = & $readelf -Ws $destSo 2>&1 | Select-String 'Java_com_muyuchat_mca_agent_kernel_NativeKernelBridge' | ForEach-Object { $_.Line.Trim() }
        $loadAlignOk = $elfProg -match 'LOAD.*0x4000|LOAD.*0x10000'
        if (-not $loadAlignOk) {
            Write-Warning "LOAD segment alignment 0x4000/0x10000 not found in readelf -l for $destSo"
        }
        if ($syms.Count -lt 3) {
            throw "Expected 3 JNI symbols (apiVersion, compute, computeBuffer) in $destSo, found $($syms.Count)"
        }

        $manifest += [ordered]@{
            abi = $abi
            triple = $triple
            minSdk = $MinSdk
            release = [bool]$Release
            sizeBytes = $size
            sha256 = $sha256
            loadAlign16k = [bool]$loadAlignOk
            needed = @($needed)
            jniSymbols = @($syms)
        }
        Write-Host "   OK: $destSo ($size bytes, sha256=$sha256, 16KB=$loadAlignOk)" -ForegroundColor Green
    }

    $manifestPath = Join-Path $OutputDir 'agent-kernel-manifest.json'
    ($manifest | ConvertTo-Json -Depth 5) | Set-Content -Encoding UTF8 -Path $manifestPath
    Write-Host "Manifest written: $manifestPath" -ForegroundColor Cyan
} finally {
    Pop-Location
}
