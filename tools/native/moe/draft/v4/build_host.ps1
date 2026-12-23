param(
    [Parameter(Mandatory)][string]$OutputDirectory,
    [ValidateRange(1, 4)][int]$Jobs = 1
)
$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '../../../../..')).Path
$llamaPath = Join-Path $projectRoot 'third_party/llama.cpp'
$buildDir = [IO.Path]::GetFullPath($OutputDirectory)
$work = Join-Path $projectRoot '.verify'
if (!$buildDir.StartsWith($work + '\', [StringComparison]::OrdinalIgnoreCase)) {
    throw 'Host native outputs must stay in the local verification workspace'
}
$proof = Join-Path $buildDir 'host-build.json'
if (Test-Path -LiteralPath $proof) { throw "Existing immutable build $proof" }
Import-Module (Join-Path $projectRoot 'tools/build-guards/McaBuildLock.psm1') -Force
Assert-McaBuildSlot | Out-Null
$lock = Enter-McaBuildLock -Kind build -CommandLine 'independent V4 comparison and capture'
try {
    $vs = 'C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools'
    foreach ($name in 'NO_PROXY','no_proxy','HTTP_PROXY','http_proxy','HTTPS_PROXY','https_proxy','ALL_PROXY','all_proxy') {
        [Environment]::SetEnvironmentVariable($name, $null, 'Process')
    }
    Import-Module (Join-Path $vs 'Common7/Tools/Microsoft.VisualStudio.DevShell.dll')
    Enter-VsDevShell -VsInstallPath $vs -SkipAutomaticLocation -DevCmdArguments '-arch=x64 -host_arch=x64' | Out-Null
    New-Item -ItemType Directory -Path $buildDir -Force | Out-Null
    $env:TEMP = $buildDir
    $env:TMP = $buildDir
    $files = @('contest_wide.cpp','scratch_teacher.cpp','check_prefix.cpp','prefix_reference.hpp','renewal_reference_wide.hpp') |
        ForEach-Object { (Resolve-Path (Join-Path $PSScriptRoot "../v3/$_")).Path }
    $files += @($PSCommandPath, (Join-Path $PSScriptRoot 'CMakeLists.txt'), (Join-Path $PSScriptRoot 'draft_features.hpp'))
    $inputs = @(Get-FileHash -LiteralPath $files | Select-Object Path,Hash)
    $head = git -C $llamaPath rev-parse HEAD
    $changes = @(git -C $llamaPath status --short --untracked-files=all)
    $changedPaths = @(git -C $llamaPath ls-files -m -o --exclude-standard | ForEach-Object { Join-Path $llamaPath $_ } |
        Where-Object { Test-Path -LiteralPath $_ -PathType Leaf })
    $patch = @(Get-FileHash -LiteralPath $changedPaths | Select-Object Path,Hash)
    $configure = @('-S',$PSScriptRoot,'-B',$buildDir,'-G','Ninja','-DCMAKE_BUILD_TYPE=Release','-DCMAKE_EXPORT_COMPILE_COMMANDS=ON')
    cmake.exe @configure
    if ($LASTEXITCODE) { throw 'V4 CMake generation failed' }
    $build = @('--build',$buildDir,'--parallel',$Jobs,'--target','check_v4','contest_v4','teacher_v4')
    cmake.exe @build
    if ($LASTEXITCODE) { throw 'V4 host build failed' }
    $outputs = @('bin/contest_v4.exe','bin/check_v4.exe','bin/teacher_v4.exe','contest_v4.cpp','check_v4.cpp','compile_commands.json','CMakeCache.txt','build.ninja') |
        ForEach-Object { Join-Path $buildDir $_ }
    foreach ($file in ($inputs + $patch)) {
        if ((Get-FileHash -LiteralPath $file.Path).Hash -ne $file.Hash) { throw "Build input drift $($file.Path)" }
    }
    if ($head -ne (git -C $llamaPath rev-parse HEAD) -or
        (Compare-Object $changes @(git -C $llamaPath status --short --untracked-files=all))) { throw 'llama checkout changed' }
    $record = [ordered]@{
        format = 'MCA-V4-HOST-01'
        utc = [DateTime]::UtcNow.ToString('o')
        compiler = (Get-Command cl.exe).Path
        compilerVersion = (Get-Item (Get-Command cl.exe).Path).VersionInfo.FileVersion
        configure = $configure
        build = $build
        repo = (git -C $projectRoot rev-parse HEAD)
        llama = $head
        status = $changes
        localLlamaInputs = $patch
        harness = $inputs
        artifacts = @(Get-FileHash -LiteralPath $outputs | Select-Object Path,Hash)
    }
    $record | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $proof -Encoding utf8
    Write-Output $proof
} finally {
    Exit-McaBuildLock -Lock $lock
}
