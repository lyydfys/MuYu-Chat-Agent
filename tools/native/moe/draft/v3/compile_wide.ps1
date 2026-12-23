param([ValidateSet('check_renewal','contest','check-prefix','contest-prefix','contest-prefix-sharp','contest-prefix-cal','check-prefix-r4','contest-prefix-r4','check-prefix-r4cal','contest-prefix-r4cal')][string]$Name='contest')
$ErrorActionPreference='Stop'
Import-Module .\tools\build-guards\McaBuildLock.psm1 -Force
Assert-McaBuildSlot | Out-Null
$guard=Enter-McaBuildLock -Kind build -CommandLine "independent V3 wide-vocabulary $Name"
try {
    $root=(Resolve-Path '.').Path
    $dir='tools/native/moe/draft/v3'
    $contest=$Name -like 'contest*'
    $src=if($contest){"$dir/contest_wide.cpp"}elseif($Name -like 'check-prefix*'){"$dir/check_prefix.cpp"}else{"$dir/check_renewal_wide.cpp"}
    $header="$dir/renewal_reference_wide.hpp"
    foreach($path in @($src,$header)) {
        if((Resolve-Path $path).Path -notlike "$root*"){throw "wrong checkout $path"}
    }
    $receipts=Get-Content '.verify/qwen4-mobile/exp04/draft/libs-w01.json' -Raw | ConvertFrom-Json
    foreach($item in $receipts) {
        if((Get-FileHash -LiteralPath $item.Path).Hash -ne $item.Hash){throw "stale library $($item.Path)"}
    }
    $vs='C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools'
    Import-Module "$vs\Common7\Tools\Microsoft.VisualStudio.DevShell.dll"
    Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64' | Out-Null
    $out=Join-Path $env:TEMP 'mca-independent-v3-wave2'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $stem=if($Name -like '*-prefix*'){$Name}else{"$Name-wide"}
    $exe=Join-Path $out "$stem.exe"
    $proof=if($Name -like '*-prefix*') {
        ".verify/qwen4-mobile/exp13/$stem-build.json"
    } elseif($Name -eq 'contest') {
        '.verify/qwen4-mobile/exp12/contest-wide-build.json'
    } else {
        '.verify/qwen4-mobile/exp13/check_renewal-wide-build.json'
    }
    if((Test-Path -LiteralPath $exe) -or (Test-Path -LiteralPath $proof)){throw "previous build $Name"}
    $llama='third_party/llama.cpp'
    $flags=@('/MD','/O2','/arch:AVX2','/EHsc','/utf-8','/std:c++17','/DNDEBUG','/DGGML_USE_CPU','/DLLAMA_SUBPROCESS',"/I$llama/ggml/include","/I$llama/common","/I$llama/vendor","/I$llama/include",'/Icore/native/src/main/cpp/mca/llm')
    $objects=@()
    if($contest) {
        $card=Get-Content '.verify/qwen4-mobile/exp10/teacher-v7.json' -Raw | ConvertFrom-Json
        foreach($record in $card) {
            if($record.Path -like '*.obj') {
                if((Get-FileHash -LiteralPath $record.Path).Hash -ne $record.Hash){throw 'baseline build drift'}
                $objects+=$record.Path
            }
        }
        if($objects.Count -ne 2){throw 'reference objects missing'}
    }
    $extra=@()
    if($Name -eq 'contest-prefix-sharp'){$extra+='/DMCA_PREFIX_POWER=2.5'}
    if($Name -eq 'contest-prefix-cal' -or $Name -like '*-r4cal'){$extra+='/DMCA_PREFIX_POWERS={2.0f,3.0f,3.5f,3.5f,5.0f}'}
    cl.exe @flags $extra /nologo "/Fo$out/$stem.obj" $src @objects $receipts.Path advapi32.lib user32.lib ws2_32.lib bcrypt.lib shell32.lib ole32.lib "/Fe$exe"
    if($LASTEXITCODE){throw "failed building $Name"}
    $inputs=@($src,$exe,$header,$PSCommandPath)+$objects+$receipts.Path
    if($contest -or $Name -like 'check-prefix*'){$inputs+="$dir/prefix_reference.hpp"}
    $records = @(Get-FileHash -LiteralPath $inputs | Select-Object Path,Hash)
    if($Name -like '*-r4*'){
        $powers=if($Name -like '*-r4cal'){@(2.0,3.0,3.5,3.5,5.0)}else{@(1,1,1,1,1)}
        $records[1] | Add-Member -NotePropertyName Powers -NotePropertyValue $powers
        $records[1] | Add-Member -NotePropertyName Flags -NotePropertyValue ($flags+$extra)
    }
    $records | ConvertTo-Json -Depth 4 | Set-Content $proof -Encoding utf8
} finally {Exit-McaBuildLock -Lock $guard}
