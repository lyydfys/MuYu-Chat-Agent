param(
    [Parameter(Mandatory)][string]$GgmlBaseLib,
    [Parameter(Mandatory)][string]$OutDir
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../../../..')).Path
Import-Module (Join-Path $root 'tools/build-guards/McaBuildLock.psm1') -Force
Assert-McaBuildSlot | Out-Null
$library = (Resolve-Path -LiteralPath $GgmlBaseLib).Path
$gg = Join-Path $root 'third_party/llama.cpp/ggml'
$htp = Join-Path $gg 'src/ggml-hexagon'
$inc = Join-Path $root 'core/native/src/main/cpp/mca/llm'
if ((Get-FileHash -LiteralPath "$htp/htp-repack.cpp").Hash -ne '770C3F16ACD7C22AF4D820B24D554BE53622406027A5828B9CB751740898FC4E') {
    throw 'Unexpected HTP source. Verify the T1 tile ABI before updating the codec.'
}
if (Test-Path -LiteralPath $OutDir) { throw 'Choose a fresh output directory' }
$guard = Enter-McaBuildLock -Kind test -CommandLine 'MCAQ-T1 host codec' -RetrySeconds 240
try {
    $out = (New-Item -ItemType Directory -Path $OutDir).FullName
    Push-Location -LiteralPath $out
    try {
        & cl.exe /nologo /utf-8 /std:c++17 /LD /MD /EHsc /O2 /DNOMINMAX /D_CRT_SECURE_NO_WARNINGS /DGGML_SHARED "/I$gg/include" "/I$htp" "/I$gg/src" "/I$inc" "$PSScriptRoot/codec.cpp" "$htp/htp-repack.cpp" $library /Fe:codec.dll
        if ($LASTEXITCODE) { throw 'Codec compile failed' }
    } finally {
        Pop-Location
    }
} finally {
    Exit-McaBuildLock -Lock $guard | Out-Null
}
