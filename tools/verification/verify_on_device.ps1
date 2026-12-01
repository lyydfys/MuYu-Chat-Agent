# 真机验证：安装 -> 启动 -> 采集证据
$ErrorActionPreference = 'Stop'
$adb = 'E:\model\toolchains\android-sdk\platform-tools\adb.exe'
$serial = '98a37aa7'
$apk = $args[0]

function A($cmd) { & $adb -s $serial shell $cmd 2>&1 }

"### 1. 安装"
& $adb -s $serial install -r -d $apk 2>&1 | Select-Object -Last 4

"### 2. 清空 logcat 并启动"
& $adb -s $serial logcat -c 2>&1 | Out-Null
& $adb -s $serial shell am start -n com.muyuchat.mca/com.muyuchat.mca.MainActivity 2>&1 | Select-Object -First 3
Start-Sleep -Seconds 12

"### 3. 进程与前台"
A "pidof com.muyuchat.mca"
A "dumpsys window | grep -E 'mCurrentFocus'"

"### 4. 崩溃/异常（FATAL / AndroidRuntime / agent）"
& $adb -s $serial logcat -d 2>&1 | Select-String -Pattern 'FATAL|AndroidRuntime|MCA_AGENT|AgentRunOwner|agent\.runtime' | Select-Object -First 25

"### 5. 版本确认"
A "dumpsys package com.muyuchat.mca | grep -E 'versionName|lastUpdateTime'"
