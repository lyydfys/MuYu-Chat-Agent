param([ValidateSet('teacher-layer39')][string]$Name='teacher-layer39')
$ErrorActionPreference='Stop'
Import-Module .\tools\build-guards\McaBuildLock.psm1 -Force
Assert-McaBuildSlot | Out-Null
$guard=Enter-McaBuildLock -Kind build -CommandLine 'independent V3 layer 39 target-only teacher'
try {
    $root=(Resolve-Path '.').Path
    $source='tools/native/moe/draft/v3/scratch_teacher_l39.cpp'
    if((Resolve-Path $source).Path -notlike "$root*"){throw 'wrong checkout'}
    $receipts=Get-Content '.verify/qwen4-mobile/exp04/draft/libs-w01.json' -Raw | ConvertFrom-Json
    foreach($item in $receipts) {
        if((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash){throw "stale library $($item.Path)"}
    }
    $vs='C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools'
    Import-Module "$vs\Common7\Tools\Microsoft.VisualStudio.DevShell.dll"
    Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64' | Out-Null
    $out=Join-Path $env:TEMP 'mca-independent-v3-wave2-teacher'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $exe=Join-Path $out "$Name.exe"
    $proof=Join-Path '.verify/qwen4-mobile/exp13' "$Name-build.json"
    if((Test-Path -LiteralPath $exe) -or (Test-Path -LiteralPath $proof)){throw 'previous build exists'}
    $llama='third_party/llama.cpp'
    $flags=@('/MD','/O2','/EHsc','/utf-8','/std:c++17','/DNDEBUG','/DGGML_USE_CPU','/DLLAMA_SUBPROCESS',"/I$llama/ggml/include","/I$llama/common","/I$llama/vendor","/I$llama/include",'/Icore/native/src/main/cpp/mca/llm')
    cl.exe @flags /nologo "/Fo$out/$Name.obj" $source $receipts.Path advapi32.lib user32.lib ws2_32.lib bcrypt.lib shell32.lib ole32.lib "/Fe$exe"
    if($LASTEXITCODE){throw 'teacher compile failed'}
    $inputs=@($source,$exe)+$receipts.Path
    Get-FileHash -LiteralPath $inputs | Select-Object Path,Hash | ConvertTo-Json | Set-Content $proof -Encoding utf8
} finally {Exit-McaBuildLock -Lock $guard}
