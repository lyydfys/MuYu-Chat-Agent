$ErrorActionPreference = 'Continue'
$env:JAVA_HOME = 'E:\model\toolchains\jdk-21\jdk-21.0.12.1+1'
$env:MCA_QNN_SDK_ROOT = 'E:\tools\qairt-sdk\2.45.0.260326'
$jar = 'E:\MAC\feature\chat\build\intermediates\compile_r_class_jar\debug\generateDebugRFile\R.jar'
$log = 'E:\MAC\_cbm_build.log'

function Test-Locked($p) {
    if (-not (Test-Path $p)) { return $false }
    try {
        $fs = [System.IO.File]::Open($p, 'Open', 'ReadWrite', 'None')
        $fs.Close()
        return $false
    } catch { return $true }
}

$ok = $false
for ($cycle = 1; $cycle -le 6; $cycle++) {
    Write-Output "=== cycle $cycle : waiting for unlock ==="
    $waited = 0
    while ((Test-Locked $jar) -and $waited -lt 150) {
        Start-Sleep -Seconds 5
        $waited += 5
    }
    $stillLocked = Test-Locked $jar
    Write-Output "  lock cleared=$(-not $stillLocked) after ${waited}s"
    if ($stillLocked) { Write-Output '  still locked, cycling'; continue }

    Write-Output "=== cycle $cycle : gradle ==="
    Push-Location 'E:\MAC'
    & .\gradlew.bat "feature:chat:compileDebugKotlin" --console=plain --offline --build-cache -PmcaQnnTypedBindingsRequired=false -x lint *> $log
    $code = $LASTEXITCODE
    Pop-Location
    Write-Output "  exit=$code"
    if ($code -eq 0) { $ok = $true; break }
    $tail = (Get-Content $log -Tail 12) -join "`n"
    Write-Output $tail
    if ((Get-Content -Raw $log) -notmatch 'R\.jar|daemon has been stopped|Could not|Timeout waiting') {
        Write-Output '  failure does not look transient; stopping'
        break
    }
}
Write-Output "RESULT ok=$ok"
Write-Output '--- final log tail ---'
if (Test-Path $log) { Get-Content $log -Tail 25 }
