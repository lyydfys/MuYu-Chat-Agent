$ErrorActionPreference = 'Continue'
$env:JAVA_HOME = 'E:\model\toolchains\jdk-21\jdk-21.0.12.1+1'
$env:MCA_QNN_SDK_ROOT = 'E:\tools\qairt-sdk\2.45.0.260326'
$log = 'E:\MAC\build_chat_assist_panel.log'

function Get-FreeMb {
    $os = Get-CimInstance Win32_OperatingSystem
    return [int]($os.FreePhysicalMemory / 1024)
}

# Wait politely for concurrent shards to release memory (up to 40 minutes).
for ($i = 0; $i -lt 40; $i++) {
    $free = Get-FreeMb
    $javaCount = (Get-Process -Name java -ErrorAction SilentlyContinue | Measure-Object).Count
    Write-Output ("[{0}] free={1} MB java={2}" -f (Get-Date -Format 'HH:mm:ss'), $free, $javaCount)
    if ($free -gt 2600) { break }
    Start-Sleep -Seconds 60
}

$free = Get-FreeMb
Write-Output ("START free={0} MB" -f $free)

for ($attempt = 1; $attempt -le 3; $attempt++) {
    Write-Output "=== attempt $attempt ==="
    & cmd /c "cd /d E:\MAC && .\gradlew.bat :feature:chat:compileDebugKotlin --console=plain --offline --build-cache -PmcaQnnTypedBindingsRequired=false -x lint > `"$log`" 2>&1"
    $code = $LASTEXITCODE
    Write-Output "exit=$code"
    $tail = Get-Content $log -Tail 25
    $tail | ForEach-Object { Write-Output $_ }
    if ($code -eq 0) { Write-Output 'COMPILE_OK'; break }
    $failure = ($tail | Select-String -Pattern 'daemon disappeared|Couldn.t delete|Could not delete|Timed out waiting' -Quiet)
    if (-not $failure) { Write-Output 'COMPILE_HARD_FAIL'; break }
    Start-Sleep -Seconds 45
}
