# 真机自检：在设备上跑「生产客户端代码」

没有安装权限时，仍然可以验证 App 侧真正会执行的那份代码。做法是把
`app/src/main/java/com/muyuchat/mca/priv/` 里**已经由 Gradle 编译好的 class**
连同 Kotlin 标准库一起 d8 成一个 jar，用 `app_process` 以 shell 身份运行。

这里跑的是**生产代码本身**（`PrivProtocol` / `PrivServerStaging` / `EmbeddedPrivChannel` /
`EmbeddedPrivilegeController`），只有一个 Java 壳 `PrivSelfTest` 负责串流程。

## 构建

```powershell
$sdk = <Android SDK>
$work = <临时目录>
# 1) 生产 class（Gradle 已编译）
$classes = "app/build/tmp/kotlin-classes/debug/com/muyuchat/mca/priv"
# 2) Java 壳
javac -cp "$classes;kotlin-stdlib.jar;$sdk/platforms/android-36/android.jar" -d out PrivSelfTest.java
# 3) d8：按类名挑选生产 class（含内部类）+ 自检壳 + stdlib
d8 --min-api 29 --lib "$sdk/platforms/android-36/android.jar" --output dex <classes...> stdlib.jar
```

## 运行

```sh
adb push selftest.jar /data/local/tmp/mca-selftest.jar
adb push mca-priv.jar /data/local/tmp/mca-priv.jar

# 第一次：服务端没起，应看到 AwaitingStart + channel-not-running，并落盘四个文件
adb shell CLASSPATH=/data/local/tmp/mca-selftest.jar app_process /system/bin PrivSelfTest

# 用落盘出来的 token/proof 起服务端
adb shell sh /sdcard/Android/data/com.muyuchat.mca/files/priv/start.sh

# 第二次：应看到 Ready + exec Ok + 建屏/取帧
adb shell CLASSPATH=/data/local/tmp/mca-selftest.jar app_process /system/bin PrivSelfTest
```

## 真机结果（2026-11-18，Xiaomi Pad 8 Pro）

```
SELFTEST staged=true
SELFTEST state=AwaitingStart(scriptPath=/sdcard/Android/data/com.muyuchat.mca/files/priv/start.sh)
SELFTEST exec-id=Unavailable(reason=channel-not-running)
...
SELFTEST state=Ready
SELFTEST exec-id=Ok(code=0, stdout=uid=2000(shell) ...)
SELFTEST exec-denied=Rejected(reason=command-not-allowlisted)
SELFTEST exec-getprop=Ok(code=0, stdout=user)
SELFTEST ping=Ok(payload=pong)
SELFTEST create=Ok(payload=28)
SELFTEST start=Ok(payload=0 com.android.settings)
SELFTEST frameBytes=50656 jpeg=true
SELFTEST destroy=Ok(payload=destroyed 28)
SELFTEST-DONE
```

注意：`d8` 会抱怨 Kotlin metadata 版本（2.3.0 > 2.2.0），只是元数据无法重写，运行时不使用，可忽略。