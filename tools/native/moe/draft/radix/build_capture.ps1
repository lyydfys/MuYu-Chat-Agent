param(
    [Parameter(Mandatory)][string]$HostBuild,
    [Parameter(Mandatory)][string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../../../..')).Path
$project = Join-Path $root 'third_party/llama.cpp'
$proof = (Resolve-Path $HostBuild).Path
$out = [IO.Path]::GetFullPath($OutputDirectory)
if (!$out.StartsWith((Join-Path $root '.verify\'), [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Use the local verification directory for native outputs'
}
$original = Get-Content -LiteralPath $proof -Raw -Encoding utf8 | ConvertFrom-Json
if ($original.format -ne 'MCA-V4-HOST-01') { throw 'Unexpected host build' }
if (Test-Path -LiteralPath (Join-Path $out 'build.json')) { throw 'Existing build record' }
Import-Module (Join-Path $root 'tools/build-guards/McaBuildLock.psm1') -Force
Assert-McaBuildSlot | Out-Null
$guard = Enter-McaBuildLock -Kind build -CommandLine 'MCA RadixArk target capture build'
try {
    foreach ($item in ($original.artifacts + $original.localLlamaInputs)) {
        if ((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash) { throw "Source drift $($item.Path)" }
    }
    if ((git -C $project rev-parse HEAD) -ne $original.llama) { throw 'llama revision changed' }
    $vs = 'C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools'
    foreach ($name in 'NO_PROXY','no_proxy','HTTP_PROXY','http_proxy','HTTPS_PROXY','https_proxy','ALL_PROXY','all_proxy') {
        [Environment]::SetEnvironmentVariable($name, $null, 'Process')
    }
    Import-Module (Join-Path $vs 'Common7/Tools/Microsoft.VisualStudio.DevShell.dll')
    Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64' | Out-Null
    if ((Get-Command cl.exe).Path -ne $original.compiler) { throw 'Host compiler changed' }
    New-Item -ItemType Directory -Path $out -Force | Out-Null
    $env:TEMP = $out
    $env:TMP = $out
    $build = Split-Path -Parent $proof
    $lib = @('common/llama-common','common/llama-common-base','vendor/cpp-httplib/cpp-httplib','src/llama',
             'ggml/src/ggml','ggml/src/ggml-cpu','ggml/src/ggml-base') |
        ForEach-Object { (Resolve-Path (Join-Path $build "llama_build/$_.lib")).Path }
    $flags = @('/nologo','/MD','/O2','/EHsc','/utf-8','/std:c++17','/arch:AVX2','/DNDEBUG','/DGGML_USE_CPU',
               '/DLLAMA_SUBPROCESS',"/I$project","/I$project/ggml/include","/I$project/common","/I$project/vendor","/I$project/include")
    $source = Join-Path $PSScriptRoot 'capture.cpp'
    $exe = Join-Path $out 'capture.exe'
    $inputs = @(Get-FileHash -LiteralPath ($lib + @($source, (Join-Path $PSScriptRoot '../v4/attn_mix_teacher.cpp'), $proof, $PSCommandPath)) | Select-Object Path,Hash)
    cl.exe @flags "/Fo$out/capture.obj" $source @lib advapi32.lib user32.lib ws2_32.lib bcrypt.lib shell32.lib ole32.lib "/Fe$exe"
    if ($LASTEXITCODE) { throw 'attn_mix teacher build failed' }
    foreach ($item in $inputs) {
        if ((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash) { throw "Build changed $($item.Path)" }
    }
    [ordered]@{ format='MCA-RADIX-CAPTURE-01'; inputs=$inputs; compiler=$original.compiler;
        flags=$flags; binary=(Get-FileHash -LiteralPath $exe | Select-Object Path,Hash) } |
        ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $out 'build.json') -Encoding utf8
    Write-Output (Join-Path $out 'build.json')
} finally { Exit-McaBuildLock -Lock $guard }
