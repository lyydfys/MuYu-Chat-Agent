param(
    [string]$RunRoot = '.verify/qwen4-mobile/exp14-v3-20tps-20261219-145745'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../../../..')).Path
$dir = (Resolve-Path $PSScriptRoot).Path
if ($dir -notlike "$root*") { throw "wrong checkout: $dir" }
if (-not [System.IO.Path]::IsPathRooted($RunRoot)) { $RunRoot = Join-Path $root $RunRoot }
$RunRoot = [System.IO.Path]::GetFullPath($RunRoot)
$outDir = Join-Path $RunRoot 'native'
$objDir = Join-Path $outDir 'obj'
New-Item -ItemType Directory -Force -Path $outDir, $objDir | Out-Null

$sources = @{
    header  = Join-Path $dir 'mobile_reference.hpp'
    parity  = Join-Path $dir 'mobile_parity.cpp'
    old     = Join-Path $dir 'check_prefix.cpp'
    legacy  = Join-Path $dir 'prefix_reference.hpp'
    renewal = Join-Path $dir 'renewal_reference_wide.hpp'
    script  = $PSCommandPath
}
foreach ($key in $sources.Keys) {
    if (-not (Test-Path -LiteralPath $sources[$key])) { throw "missing source ${key}: $($sources[$key])" }
    if ($sources[$key] -notlike "$root*") { throw "source outside checkout: $($sources[$key])" }
}

# Locate the existing MSVC BuildTools and enter its x64 developer shell.
$cl = Get-Command cl.exe -ErrorAction SilentlyContinue
if (-not $cl) {
    $candidates = @(
        'C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools',
        'C:\Program Files\Microsoft Visual Studio\2022\Community',
        'C:\Program Files\Microsoft Visual Studio\2022\Professional',
        'C:\Program Files\Microsoft Visual Studio\2022\Enterprise'
    )
    $vs = $candidates | Where-Object { Test-Path -LiteralPath (Join-Path $_ 'Common7\Tools\Microsoft.VisualStudio.DevShell.dll') } | Select-Object -First 1
    if (-not $vs) { throw 'MSVC BuildTools not found; install VS 2022 BuildTools or run from a developer prompt' }
    # The harness process environment carries both upper- and lower-case proxy
    # variables; DevShell's environment import treats those as duplicate keys.
    # Drop them only in this short-lived compiler process before importing.
    foreach ($name in 'NO_PROXY', 'no_proxy', 'HTTP_PROXY', 'http_proxy', 'HTTPS_PROXY', 'https_proxy', 'ALL_PROXY', 'all_proxy') {
        [Environment]::SetEnvironmentVariable($name, $null, 'Process')
    }
    Import-Module (Join-Path $vs 'Common7\Tools\Microsoft.VisualStudio.DevShell.dll')
    Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64' | Out-Null
    $cl = Get-Command cl.exe -ErrorAction SilentlyContinue
    if (-not $cl) { throw 'cl.exe unavailable after entering the MSVC developer shell' }
}
$previousPreference = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
$compiler = (& cl.exe 2>&1 | Select-Object -First 1 | ForEach-Object { "$_" }).Trim()
$ErrorActionPreference = $previousPreference

$baseFlags = @('/nologo', '/MD', '/O2', '/EHsc', '/utf-8', '/std:c++17', '/DNDEBUG', "/I$dir")
$outputs = @{}
function Invoke-Compile {
    param([string]$Name, [string]$Source, [string[]]$Flags)
    $exe = Join-Path $outDir "$Name.exe"
    $obj = Join-Path $objDir "$Name.obj"
    Write-Host "[compile_mobile] cl $Name"
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & cl.exe @Flags "/Fo$obj" $Source "/Fe$exe" 2>&1 | ForEach-Object { Write-Host "$_" }
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previousPreference
    if ($code -ne 0) { throw "compile failed for $Name (exit $code)" }
    if (-not (Test-Path -LiteralPath $exe)) { throw "missing build output $exe" }
    $script:outputs[$Name] = $exe
}

# Host reference + AVX2 parity/benchmark binary.
Invoke-Compile -Name 'mobile_parity' -Source $sources.parity -Flags ($baseFlags + '/arch:AVX2')
# Portable scalar build of the same header, for instruction-set comparison only.
Invoke-Compile -Name 'mobile_parity_scalar' -Source $sources.parity -Flags ($baseFlags + '/arch:SSE2')
# Existing batch reference, compiled unchanged from its current source for a
# bit-identical comparison against the incremental API on the same fixture.
Invoke-Compile -Name 'old_check_prefix' -Source $sources.old -Flags ($baseFlags + '/arch:AVX2')

$inputRecords = @($sources.Values | Sort-Object -Unique | ForEach-Object {
    Get-FileHash -LiteralPath $_ -Algorithm SHA256 | Select-Object Path, Hash
})
$outputRecords = @($outputs.Values | Sort-Object | ForEach-Object {
    Get-FileHash -LiteralPath $_ -Algorithm SHA256 | Select-Object Path, Hash
})
$receipt = [ordered]@{
    format       = 'MCA-V3-mobile-host-build-1'
    timestampUtc = (Get-Date).ToUniversalTime().ToString('o')
    root         = $root
    runRoot      = $RunRoot
    compiler     = $compiler
    platform     = 'x64 Windows host; single-threaded reference'
    flags        = [ordered]@{
        base   = $baseFlags
        avx2   = ($baseFlags + '/arch:AVX2')
        scalar = ($baseFlags + '/arch:SSE2')
    }
    inputs       = $inputRecords
    outputs      = $outputRecords
    note         = 'old_check_prefix.exe is built from the unchanged legacy check_prefix.cpp + prefix_reference.hpp solely to compare outputs; only runRoot/native is written.'
}
$receiptPath = Join-Path $outDir 'mobile-build.json'
$receipt | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $receiptPath -Encoding utf8
Write-Host "[compile_mobile] wrote $($outputs.Values -join ', ')"
Write-Host "[compile_mobile] receipt $receiptPath"
