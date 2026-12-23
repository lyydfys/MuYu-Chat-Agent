param(
    [Parameter(Mandatory)][string]$OutputDirectory,
    [Parameter(Mandatory)][string]$HostBuild,
    [string]$PreviousHeaderDirectory
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../../../../..')).Path
$mobile = Join-Path $repo 'core/native/src/main/cpp/mca/llm'
$ref = (Resolve-Path (Join-Path $PSScriptRoot '../v3')).Path
$out = [IO.Path]::GetFullPath($OutputDirectory)
if (!$out.StartsWith((Join-Path $repo '.verify\'), [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Use an isolated verification directory'
}
if (Test-Path -LiteralPath $out) { throw 'Use a new directory' }
$hostInputs = Get-Content -Raw -LiteralPath $HostBuild | ConvertFrom-Json
if ($hostInputs.format -ne 'MCA-V4-HOST-01') {throw 'Invalid host proof'}
$headers = [ordered]@{current=$mobile}
if ($PreviousHeaderDirectory) {
    $headers.previous = (Resolve-Path $PreviousHeaderDirectory).Path
    if (!$headers.previous.StartsWith((Join-Path $repo '.verify\'), [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Keep the previous header snapshot under .verify'
    }
}
$source = Join-Path $PSScriptRoot 'check_mobile.cpp'
$inputs = @($source,$PSCommandPath,$HostBuild,(Join-Path $ref 'prefix_reference.hpp'),(Join-Path $ref 'renewal_reference_wide.hpp'))
foreach ($folder in $headers.Values) { $inputs += (Join-Path $folder 'mca_v3_draft.hpp') }
$proof = @(Get-FileHash -LiteralPath $inputs | Select-Object Path,Hash)
Import-Module (Join-Path $repo 'tools/build-guards/McaBuildLock.psm1') -Force
Assert-McaBuildSlot | Out-Null
$guard = Enter-McaBuildLock -Kind build -CommandLine 'MCA V4 mobile probability and memory checks'
try {
    $vs = 'C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools'
    Import-Module (Join-Path $vs 'Common7/Tools/Microsoft.VisualStudio.DevShell.dll')
    Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64' | Out-Null
    if ((Get-Command cl.exe).Path -ne $hostInputs.compiler) { throw 'Host compiler mismatch' }
    New-Item -ItemType Directory -Path $out | Out-Null
    $env:TMP = $out
    $env:TEMP = $out
    $bins = @()
    foreach ($key in $headers.Keys) {
        $folder = $headers[$key]
        $exe = Join-Path $out "$key.exe"
        $flags = @('/nologo','/MD','/O2','/EHsc','/utf-8','/std:c++17','/arch:AVX2','/DNDEBUG',"/I$folder","/I$ref")
        cl.exe @flags "/Fo$out/$key.obj" $source "/Fe$exe"
        if ($LASTEXITCODE) { throw 'Mobile differential checker compile failed' }
        $bins += Get-FileHash -LiteralPath $exe | Select-Object Path,Hash
    }
    foreach ($item in $proof) {
        if ((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash) { throw "Input drift $($item.Path)" }
    }
    [ordered]@{format='MCA-V4-MOBILE-CHECK-01';compiler=$hostInputs.compiler;inputs=$proof;binaries=$bins} |
        ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $out 'build.json') -Encoding utf8
} finally { Exit-McaBuildLock -Lock $guard }
