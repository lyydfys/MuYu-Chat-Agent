# Requires PowerShell 7, JDK, Android SDK and a trusted MCA APK or matching arm64 build.
[CmdletBinding()]
param(
    [Parameter(Mandatory, ParameterSetName='Directory')][string]$NativeDir,
    [Parameter(Mandatory, ParameterSetName='APK')][string]$ApkPath,
    [Parameter(Mandatory)][string]$ModelPath,
    [Parameter(Mandatory)][string]$Config,
    [string]$Serial,
    [ValidateRange(1, 100)][int]$Repeat = 1,
    [ValidateRange(0, 65536)][int]$StopAfter = 0,
    [string]$Prompt,
    [string]$AndroidHome = $env:ANDROID_HOME,
    [string]$NdkVersion = '29.0.13113456',
    [string]$BuildTools = '36.0.0',
    [string]$Platform = 'android-36',
    [Parameter(ParameterSetName='Directory')][string]$SkelDir
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$adb = "$AndroidHome/platform-tools/adb.exe"
$target = if ($Serial) { @('-s', $Serial) } else { @() }
$nonce = [Guid]::NewGuid().ToString('N')
$remote = "/data/local/tmp/mca-moe-$nonce"
$local = Join-Path ([IO.Path]::GetTempPath()) "mca-moe-$nonce"
$lib = "$local/lib"
$jar = "$AndroidHome/platforms/$Platform/android.jar"
$configText = ConvertTo-Json (ConvertFrom-Json -InputObject $Config -AsHashtable) -Depth 16 -Compress
function Invoke-ProbeCommand([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Executable failed with code $LASTEXITCODE" }
}
function ConvertTo-ProbeShellArgument([string]$Value) {
    return "'" + $Value.Replace("'", "'\''") + "'"
}

$created = $false
New-Item -ItemType Directory -Path $local | Out-Null
try {
    New-Item -ItemType Directory -Path $lib, "$local/classes" | Out-Null
    Invoke-ProbeCommand "$env:JAVA_HOME/bin/javac.exe" @(
        '-encoding','UTF-8','--release','8','-cp',$jar,'-d',"$local/classes","$PSScriptRoot/NativeLlamaBridge.java")
    Invoke-ProbeCommand "$AndroidHome/build-tools/$BuildTools/d8.bat" @(
        '--min-api','26','--lib',$jar,'--output',$lib,"$local/classes/com/muyuchat/core/nativebridge/NativeLlamaBridge.class")
    if ($ApkPath) {
        $apk = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $ApkPath).Path)
        try {
            $pattern = '^lib/arm64-v8a/lib(mca_(native|llama[\w.-]*|ggml[\w.-]*)|omp|c\+\+_shared|ggml-(hexagon-mca|opencl-mca|htp-llm-v[0-9]+))\.so$'
            foreach ($entry in $apk.Entries) {
                if ($entry.FullName -cmatch $pattern) {
                    [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, (Join-Path $lib $entry.Name))
                }
            }
        } finally {
            $apk.Dispose()
        }
    } else {
        $libs = Get-ChildItem -Path "$NativeDir/*" -File -Include @(
            'libmca_native.so','libmca_llama*.so','libmca_ggml*.so','libomp.so','libc++_shared.so',
            'libggml-hexagon-mca.so','libggml-opencl-mca.so')
        if ('libmca_native.so' -notin $libs.Name) { throw 'Missing libmca_native.so' }
        $libs | Copy-Item -Destination $lib
        $strip = "$AndroidHome/ndk/$NdkVersion/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
        Invoke-ProbeCommand $strip (@('--strip-unneeded') + (Get-ChildItem "$lib/*.so").FullName)
        if ('libggml-hexagon-mca.so' -in $libs.Name) {
            if (!$SkelDir) { $SkelDir = "$root/core/native/prebuilt/hexagon/arm64-v8a" }
            Get-ChildItem -Path "$SkelDir/libggml-htp-llm-*.so" -File | Copy-Item -Destination $lib
        }
    }
    if (!(Test-Path -LiteralPath "$lib/libmca_native.so")) { throw 'Missing arm64 libmca_native.so' }
    if ((Test-Path -LiteralPath "$lib/libggml-hexagon-mca.so") -and
        !(Test-Path -Path "$lib/libggml-htp-llm-v*.so")) {
        throw 'Missing matching MCA HTP skeletons'
    }
    Invoke-ProbeCommand $adb ($target + @('shell', "mkdir -m 700 $remote"))
    $created = $true
    Invoke-ProbeCommand $adb ($target + @('push', "$lib/.", "$remote/"))
    Invoke-ProbeCommand $adb ($target + @('shell', "chmod 444 $remote/classes.dex"))
    $arguments = @($remote, $ModelPath, $configText, $Repeat, $StopAfter)
    if ($Prompt) { $arguments += $Prompt }
    $quoted = ($arguments | ForEach-Object { ConvertTo-ProbeShellArgument "$_" }) -join ' '
    $command = "CLASSPATH=$remote/classes.dex LD_LIBRARY_PATH=$remote ADSP_LIBRARY_PATH=$remote " +
        "app_process /system/bin com.muyuchat.core.nativebridge.NativeLlamaBridge $quoted"
    Invoke-ProbeCommand $adb ($target + @('shell', $command))
} finally {
    if ($created) { & $adb @target shell "rm -rf $remote" }
    Remove-Item -LiteralPath $local -Recurse -Force
}
