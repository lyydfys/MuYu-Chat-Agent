$ErrorActionPreference = 'Continue'
$env:JAVA_HOME='E:\model\toolchains\jdk-21\jdk-21.0.12.1+1'
$env:MCA_QNN_SDK_ROOT='E:\tools\qairt-sdk\2.45.0.260326'
Set-Location 'E:\MAC'
for ($i = 1; $i -le 8; $i++) {
    Write-Output "===== ATTEMPT $i ====="
    $out = & .\gradlew.bat "feature:chat:compileDebugKotlin" --console=plain --offline --build-cache -PmcaQnnTypedBindingsRequired=false -x lint 2>&1
    $code = $LASTEXITCODE
    $out | Select-Object -Last 25 | ForEach-Object { Write-Output $_ }
    Write-Output "===== EXIT $code (attempt $i) ====="
    if ($code -eq 0) {
        Write-Output "COMPILE_OK"
        break
    }
    $tail = ($out | Out-String)
    if ($tail -match 'Couldn.t delete .*R\.jar' -or $tail -match 'daemon has disappeared' -or $tail -match 'daemon has been stopped' -or $tail -match 'Timeout waiting to lock') {
        Start-Sleep -Seconds 75
        continue
    }
    Write-Output "NON_CONTENTION_FAILURE"
    break
}
