param(
    [Parameter(Mandatory)][string]$CaptureBuild,
    [Parameter(Mandatory)][string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../../../..')).Path
$project = Join-Path $root 'third_party/llama.cpp'
$proof = (Resolve-Path $CaptureBuild).Path
$out = [IO.Path]::GetFullPath($OutputDirectory)
if (!$out.StartsWith((Join-Path $root '.verify\'), [StringComparison]::OrdinalIgnoreCase) -or
    (Test-Path -LiteralPath $out)) {
    throw 'Use a new local verification directory'
}
$teacher = Get-Content -LiteralPath $proof -Raw -Encoding utf8 | ConvertFrom-Json
if ($teacher.format -ne 'MCA-RADIX-CAPTURE-01') { throw 'Unexpected capture build' }
Import-Module (Join-Path $root 'tools/build-guards/McaBuildLock.psm1') -Force
Assert-McaBuildSlot | Out-Null
$guard = Enter-McaBuildLock -Kind build -CommandLine 'MCA RadixArk CPU lattice replay'
try {
    # Use exactly the immutable CPU libraries linked into the trace producer.
    # This isolated checker does not compile or link Android/Hexagon sources.
    foreach ($item in ($teacher.inputs + $teacher.binary)) {
        if ((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash) { throw "Capture drift $($item.Path)" }
    }
    $origin = @($teacher.inputs | Where-Object { $_.Path.EndsWith('host-build.json') })
    if ($origin.Count -ne 1) { throw 'Missing original CPU build receipt' }
    $original = Get-Content -LiteralPath $origin[0].Path -Raw -Encoding utf8 | ConvertFrom-Json
    if ($original.format -ne 'MCA-V4-HOST-01' -or
        (git -C $project rev-parse HEAD) -ne $original.llama) { throw 'llama CPU revision changed' }
    $headers = @('include/llama.h','include/llama-cpp.h','ggml/include/ggml.h',
        'ggml/include/ggml-cpu.h','ggml/include/ggml-backend.h','ggml/include/ggml-alloc.h',
        'ggml/include/ggml-opt.h','ggml/include/gguf.h')
    foreach ($name in $headers) {
        $path = (Resolve-Path (Join-Path $project $name)).Path
        $prev = @($original.localLlamaInputs | Where-Object { $_.Path -eq $path })
        if ($prev.Count -eq 1) {
            if ((Get-FileHash -LiteralPath $path).Hash -ne $prev[0].Hash) { throw "ABI drift $name" }
        } elseif ((git -C $project hash-object -- $name) -ne (git -C $project rev-parse "HEAD:$name")) {
            throw "Modified public header $name"
        }
    }
    $libs = @($teacher.inputs | Where-Object { $_.Path.EndsWith('.lib') } | ForEach-Object { $_.Path })
    if ($libs.Count -ne 7) { throw 'Unexpected CPU libraries' }
    $vs = 'C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools'
    Import-Module (Join-Path $vs 'Common7/Tools/Microsoft.VisualStudio.DevShell.dll')
    Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64' | Out-Null
    if ((Get-Command cl.exe).Path -ne $original.compiler) { throw 'Host compiler changed' }
    New-Item -ItemType Directory -Path $out | Out-Null
    $env:TEMP = $out
    $env:TMP = $out
    $flags = @('/nologo','/MD','/O2','/EHsc','/utf-8','/std:c++17','/arch:AVX2','/DNDEBUG','/DGGML_USE_CPU',
               '/DLLAMA_SUBPROCESS',"/I$project/ggml/include","/I$project/include")
    $source = Join-Path $PSScriptRoot 'replay_joint.cpp'
    $exe = Join-Path $out 'replay_joint.exe'
    $files = $libs + @($source, $proof, $PSCommandPath) + @($headers | ForEach-Object { Join-Path $project $_ })
    $inputs = @(Get-FileHash -LiteralPath $files | Select-Object Path,Hash)
    cl.exe @flags "/Fo$out/replay_joint.obj" $source @libs advapi32.lib user32.lib ws2_32.lib bcrypt.lib shell32.lib ole32.lib "/Fe$exe"
    if ($LASTEXITCODE) { throw 'draft replay build failed' }
    foreach ($item in $inputs) {
        if ((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash) { throw "Replay input changed $($item.Path)" }
    }
    [ordered]@{ format='MCA-RADIX-REPLAY-01'; inputs=$inputs; compiler=$original.compiler;
        llama=$original.llama; flags=$flags; binary=(Get-FileHash -LiteralPath $exe | Select-Object Path,Hash) } |
        ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $out 'build.json') -Encoding utf8
    Write-Output (Join-Path $out 'build.json')
} finally { Exit-McaBuildLock -Lock $guard }
