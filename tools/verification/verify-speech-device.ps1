<#
MCA 离线语音：真机验证一键脚本 v2（音色 + 语言矩阵 + 流式）

一条命令把「音色选择 / 多语种 / 流式」三项的真机可判定部分跑完，产出日志、截图、pref 快照与 SUMMARY。

用法：
  powershell -File tools/verification/verify-speech-device.ps1
  powershell -File tools/verification/verify-speech-device.ps1 -SkipInstall
  powershell -File tools/verification/verify-speech-device.ps1 -EnglishArchive build\tmp\sp-stream-en\xxx.tar.bz2
  powershell -File tools/verification/verify-speech-device.ps1 -DryRun

写进脚本里的真机教训（都踩过）：
  1. `input swipe` / `input tap` 对 Compose 按钮无效 → 导航必须 `keyevent 61`(TAB) + `keyevent 66`(ENTER)；
  2. 息屏/锁屏时 app 会被系统 freezer 冻结（wchan=do_freezer_trap），探针卡在解包/解码中途；
     所以先 `KEYCODE_WAKEUP` + `svc power stayon true`；
  3. 锁屏状态下无法操作输入区，涉及手势的断言一律跳过并记 NOT_RUN，而不是假装通过。

退出码：0 全部通过；1 有断言失败；2 adb 缺失；3 设备不在线；4 APK 缺失。
#>
[CmdletBinding()]
param(
    [string]$Serial = "98a37aa7",
    [string]$Apk = "app/build/outputs/apk/debug/app-debug.apk",
    [string]$Adb = "D:\model\android-sdk\platform-tools\adb.exe",
    [string]$EnglishArchive = "",
    [switch]$SkipInstall,
    [switch]$DryRun
)

$ErrorActionPreference = "Continue"
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not (Test-Path $repoRoot)) { $repoRoot = (Get-Location).Path }
$stamp = Get-Date -Format "yyyyMMdd-HHmm"
$outDir = Join-Path $repoRoot "build\voice-verify\$stamp"
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

$failures = New-Object System.Collections.Generic.List[string]
$passes = New-Object System.Collections.Generic.List[string]
$skips = New-Object System.Collections.Generic.List[string]

# 注意：不能把参数命名为 $Args —— 那是 PowerShell 的自动变量，会把调用方传的实参吞掉。
# 这里用自动变量 $args 并做一次展平，兼容 `Adb @("install", ...)` 与 `Adb "install" "-r"` 两种写法。
function Adb {
    $flat = @()
    foreach ($a in $args) {
        if ($a -is [System.Array]) { $flat += $a } else { $flat += $a }
    }
    if ($DryRun) { Write-Host ("[dry] adb -s {0} {1}" -f $Serial, ($flat -join " ")) -ForegroundColor DarkGray; return "" }
    return (& $AdbExe -s $Serial @flat 2>&1 | Out-String)
}
function Sh([string]$Command) { return (Adb @("shell", $Command)) }

function Save([string]$Name, [string]$Content) {
    if ($DryRun) { $Content = "(dry-run placeholder)" }
    $path = Join-Path $outDir $Name
    Set-Content -Path $path -Value $Content -Encoding UTF8
    Write-Host ("    saved {0}" -f $Name) -ForegroundColor DarkGray
}

function Check([string]$Label, [string]$Content, [string]$Pattern, [string]$LogName) {
    if ($DryRun) { Write-Host ("  [dry] check {0} ~ /{1}/" -f $Label, $Pattern) -ForegroundColor DarkGray; return }
    if ($Content -match $Pattern) {
        Write-Host ("  PASS {0}" -f $Label) -ForegroundColor Green
        $passes.Add($Label)
    } else {
        Write-Host ("  FAIL {0}（未匹配 /{1}/，见 {2}）" -f $Label, $Pattern, $LogName) -ForegroundColor Red
        $failures.Add("$Label（未匹配 /$Pattern/，见 $LogName）")
    }
}

function CheckAbsent([string]$Label, [string]$Content, [string]$Pattern, [string]$LogName) {
    if ($DryRun) { Write-Host ("  [dry] check-absent {0}" -f $Label) -ForegroundColor DarkGray; return }
    if ($Content -notmatch $Pattern) { Write-Host ("  PASS {0}" -f $Label) -ForegroundColor Green; $passes.Add($Label) }
    else { Write-Host ("  FAIL {0}（不应出现 /{1}/）" -f $Label, $Pattern) -ForegroundColor Red; $failures.Add("$Label（不应出现 /$Pattern/，见 $LogName）") }
}

# 偏好文件是唯一可控的写入口：先停进程（避免内存态覆盖磁盘态），写完再起探针，读的是生产 store。
# 偏好写入：文件先落到宿主机临时文件，再 push 到 /data/local/tmp，最后 run-as cp 到应用私有目录。
# （上一版用 `run-as sh -c "printf ..."` 层层引号转义，实测写不进去 —— prefs 文件 0 字节，
#   结果 10 条语言/音色断言全部误判为 FAIL。这里改成文件搬运，稳定可核。）
function Set-Prefs([string]$Language, [string]$Tier = "fast", [string]$Voice = "") {
    $voiceNode = if ($Voice) { "<string name=`"speech_tts_voice`">$Voice</string>" } else { "" }
    $xml = '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><string name="speech_asr_language">' +
           $Language + '</string><string name="speech_asr_tier">' + $Tier + '</string>' + $voiceNode + '</map>'
    $local = Join-Path $env:TEMP "mca_speech_prefs.xml"
    [System.IO.File]::WriteAllText($local, $xml, (New-Object System.Text.UTF8Encoding($false)))
    Sh "am force-stop com.muyuchat.mca" | Out-Null
    if ($DryRun) {
        Write-Host ("[dry] push + run-as cp prefs (language={0} voice={1})" -f $Language, $Voice) -ForegroundColor DarkGray
        return $xml
    }
    Adb @("push", $local, "/data/local/tmp/mca_speech_prefs.xml") | Out-Null
    Sh "run-as com.muyuchat.mca mkdir -p shared_prefs" | Out-Null
    Sh "run-as com.muyuchat.mca cp /data/local/tmp/mca_speech_prefs.xml shared_prefs/mca_speech.xml" | Out-Null
    Sh "rm -f /data/local/tmp/mca_speech_prefs.xml" | Out-Null
    return (Sh "run-as com.muyuchat.mca cat shared_prefs/mca_speech.xml")
}

$AdbExe = $Adb
Write-Host "== 0. 环境 ==" -ForegroundColor Cyan
Write-Host "  repo=$repoRoot"
Write-Host "  out=$outDir"
if (-not $DryRun -and -not (Test-Path $AdbExe)) { Write-Host "  adb 不存在: $AdbExe" -ForegroundColor Red; exit 2 }

Write-Host "== 1. 设备 ==" -ForegroundColor Cyan
if (-not $DryRun) {
    $devices = (& $AdbExe devices 2>&1 | Out-String)
    if ($devices -notmatch "$Serial\s+device") {
        Write-Host "  设备 $Serial 不在线（拔插 USB 或开无线调试后重跑）" -ForegroundColor Red
        Save "adb-devices.txt" $devices
        exit 3
    }
    Sh "input keyevent 224" | Out-Null
    Sh "svc power stayon true" | Out-Null
    $keyguard = Sh "dumpsys window | grep -m1 isKeyguardShowing"
    Save "keyguard.txt" $keyguard
    $locked = $keyguard -match "isKeyguardShowing=true"
    Write-Host ("  设备在线；锁屏=" + $locked)
}

Write-Host "== 2. 安装 ==" -ForegroundColor Cyan
if (-not $SkipInstall) {
    $apkPath = Join-Path $repoRoot $Apk
    if (-not $DryRun -and -not (Test-Path $apkPath)) { Write-Host "  APK 不存在: $apkPath" -ForegroundColor Red; exit 4 }
    Adb @("install","-r","-g","-t",$apkPath) | Out-Null
    Write-Host "  install 完成"
}

Write-Host "== 3. 流式（language=auto）==" -ForegroundColor Cyan
Adb @("logcat","-c") | Out-Null
Sh "am start -n com.muyuchat.mca/.debug.StreamingAsrRuntimeProbeActivity" | Out-Null
Start-Sleep -Seconds 25
$streamAuto = Adb @("logcat","-d","-s","MCA-ASR-STREAM:I")
Save "streaming-auto.log" $streamAuto
Check "auto 下有 partial 变更" $streamAuto "stage=partial.*changed=true" "streaming-auto.log"
Check "auto 下有 final" $streamAuto "stage=final" "streaming-auto.log"

Write-Host "== 4. 整段离线（language=auto）==" -ForegroundColor Cyan
Adb @("logcat","-c") | Out-Null
Sh "am start -n com.muyuchat.mca/.debug.OfflineAsrRuntimeProbeActivity" | Out-Null
Start-Sleep -Seconds 25
$offlineAuto = Adb @("logcat","-d","-s","MCA-ASR-RUNTIME:I")
Save "offline-auto.log" $offlineAuto
Check "auto 下整段识别出文本" $offlineAuto "stage=decode OK" "offline-auto.log"

Write-Host "== 5. 语言矩阵：非中文语言必须排除中文专用流式模型 ==" -ForegroundColor Cyan
foreach ($lang in @("en","ja","ko","yue")) {
    $prefs = Set-Prefs -Language $lang
    Save ("prefs-" + $lang + ".txt") $prefs
    Adb @("logcat","-c") | Out-Null
    Sh "am start -n com.muyuchat.mca/.debug.StreamingAsrRuntimeProbeActivity" | Out-Null
    Start-Sleep -Seconds 18
    $log = Adb @("logcat","-d","-s","MCA-ASR-STREAM:I")
    Save ("streaming-" + $lang + ".log") $log
    # 必须是 LANGUAGE_MISMATCH 而不是“未安装”：两者都让流式不启动，但含义完全不同。
    # 上一版正则允许 absent|incomplete，模型其实装着时也会误判为通过（已踩过）。
    Check ("$lang 下流式因语言不匹配被排除") $log "reason=LANGUAGE_MISMATCH" ("streaming-" + $lang + ".log")
    CheckAbsent ("$lang 下没有中文 partial") $log "changed=true.*text=\[开放" ("streaming-" + $lang + ".log")
}

Write-Host "== 6. 英文流式（可选）==" -ForegroundColor Cyan
if ($EnglishArchive) {
    $arc = Join-Path $repoRoot $EnglishArchive
    if (-not $DryRun -and -not (Test-Path $arc)) { $skips.Add("英文归档不存在: $arc") }
    else {
        # 设备拉不动 GitHub，用宿主机本地 Range 服务 + adb reverse
        $server = Start-Job -ScriptBlock { param($p,$f) Set-Location (Split-Path $p -Parent); & $p --file $f --port 8899 } -ArgumentList `
            (Join-Path $repoRoot "tools\verification\serve_local_model_http.py"), $arc
        Start-Sleep -Seconds 4
        Adb @("reverse","tcp:8899","tcp:8899") | Out-Null
        Adb @("logcat","-c") | Out-Null
        Sh ("am start -n com.muyuchat.mca/.debug.SpeechDownloadProbeActivity --es entry streaming-zipformer-en-20m-2023-02-17 --es url http://127.0.0.1:8899/" + (Split-Path $arc -Leaf)) | Out-Null
        Start-Sleep -Seconds 120
        $dl = Adb @("logcat","-d","-s","MCA-SP-DL-PROBE:I")
        Save "download-english.log" $dl
        Check "英文流式安装成功" $dl "stage=isInstalled true" "download-english.log"
        $prefsEn = Set-Prefs -Language "en"
        Save "prefs-en-after-install.txt" $prefsEn
        Adb @("logcat","-c") | Out-Null
        Sh "am start -n com.muyuchat.mca/.debug.StreamingAsrRuntimeProbeActivity" | Out-Null
        Start-Sleep -Seconds 25
        $streamEn = Adb @("logcat","-d","-s","MCA-ASR-STREAM:I")
        Save "streaming-en.log" $streamEn
        Check "en 下选了英文流式模型" $streamEn "entry=streaming-zipformer-en-20m-2023-02-17" "streaming-en.log"
        Check "en 下有 partial" $streamEn "stage=partial.*changed=true" "streaming-en.log"
        Stop-Job $server -ErrorAction SilentlyContinue
        Remove-Job $server -ErrorAction SilentlyContinue
        Adb @("reverse","--remove-all") | Out-Null
    }
} else {
    $skips.Add("未提供 -EnglishArchive：英文流式的安装与 partial 未验证")
}

Write-Host "== 7. 音色偏好往返（不依赖手势）==" -ForegroundColor Cyan
$voiceRoundTrip = $true
foreach ($sid in @("58","3")) {
    $prefs = Set-Prefs -Language "auto" -Voice $sid
    Save ("prefs-voice-" + $sid + ".txt") $prefs
    Check ("音色 $sid 写入偏好") $prefs ("speech_tts_voice`">" + $sid) ("prefs-voice-" + $sid + ".txt")
}
$badPrefs = Set-Prefs -Language "auto" -Voice "9999"
Save "prefs-voice-bad.txt" $badPrefs
$notesBad = "坏音色 9999 写入后仍需能被 store 归一化（归一化发生在读路径；此处仅记录原始落盘状态）"
Write-Host ("  NOTE {0}" -f $notesBad) -ForegroundColor DarkGray

Write-Host "== 8. 设置页截图（TAB+ENTER，不用 tap/swipe）==" -ForegroundColor Cyan
if ($locked) {
    $skips.Add("设备锁屏：设置页导航与音色 chips 点击未验证（不尝试绕过锁屏）")
} else {
    Set-Prefs -Language "auto" -Voice "3" | Out-Null
    Adb @("logcat","-c") | Out-Null
    Sh "am start -n com.muyuchat.mca/.debug.SettingsHubDebugActivity" | Out-Null
    Start-Sleep -Seconds 10
    Sh "input keyevent 61" | Out-Null
    Sh "input keyevent 61" | Out-Null
    Sh "input keyevent 66" | Out-Null
    Start-Sleep -Seconds 6
    Sh "screencap -p /sdcard/speech-settings.png" | Out-Null
    Adb @("pull","/sdcard/speech-settings.png",(Join-Path $outDir "settings-speech.png")) | Out-Null
    Sh "rm -f /sdcard/speech-settings.png" | Out-Null
    Save "settings-hub.log" (Adb @("logcat","-d","-s","MCA-SETTINGS-HUB-DEBUG:I"))
    $skips.Add("试听出声与音质需要人耳确认（脚本只证明回调与 sid）")
}

Write-Host "== 9. 收尾 ==" -ForegroundColor Cyan
Set-Prefs -Language "auto" -Voice "3" | Out-Null
Save "prefs-final.txt" (Sh "run-as com.muyuchat.mca cat shared_prefs/mca_speech.xml")
Sh "svc power stayon false" | Out-Null
Adb @("reverse","--remove-all") | Out-Null
Adb @("devices") | Out-Null

$summary = @()
$summary += "# 语音真机验证（$stamp）"
$summary += ""
$summary += "设备：$Serial"
$summary += ""
$summary += "## 通过 ($($passes.Count))"
if ($passes.Count -eq 0) { $summary += "- （无）" } else { $passes | ForEach-Object { $summary += "- " + $_ } }
$summary += ""
$summary += "## 失败 ($($failures.Count))"
if ($failures.Count -eq 0) { $summary += "- （无）" } else { $failures | ForEach-Object { $summary += "- " + $_ } }
$summary += ""
$summary += "## 跳过 / 需人工 ($($skips.Count))"
if ($skips.Count -eq 0) { $summary += "- （无）" } else { $skips | ForEach-Object { $summary += "- " + $_ } }
$summary += ""
$summary += "## 仍需人眼/人耳"
$summary += "- settings-speech.png 里音色区与语言 chip 是否真的出现"
$summary += "- 试听发音是否自然（脚本无法判断音质）"
Save "SUMMARY.md" ($summary -join "`n")

Write-Host ""
if ($failures.Count -gt 0) {
    Write-Host ("完成，{0} 项未通过" -f $failures.Count) -ForegroundColor Yellow
    $failures | ForEach-Object { Write-Host ("  - " + $_) -ForegroundColor Yellow }
    exit 1
}
Write-Host "完成：脚本可判定的断言全部通过；仍需看截图与听试听。" -ForegroundColor Green
exit 0
