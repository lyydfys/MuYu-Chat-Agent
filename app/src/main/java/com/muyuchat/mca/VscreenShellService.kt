package com.muyuchat.mca

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Process
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * 跑在 **shell 进程**里的虚拟屏服务（由外部特权服务 `bindUserService` 拉起并常驻）。
 *
 * 这里做的事就是 `docs/verification` 的 AE 节记录的那套已验证步骤：
 *
 * 1. 用带 shell 身份的 Context（`getAttributionSource()` 声明 `Process.SHELL_UID`），
 *    否则系统会报 `SecurityException: packageName must match the owner uid`；
 * 2. 反射调隐藏的 `DisplayManager.createVirtualDisplay(name, w, h, dpi, surface, flags)`，
 *    flags 必须含 `OWN_CONTENT_ONLY`（只显示这块屏自己的内容，不镜像主屏），
 *    优先带 `TRUSTED` / `OWN_FOCUS`，被拒时降级重试；
 * 3. `am start --display N` 把应用启动到这块屏上；
 * 4. 进程必须常驻 —— 显示的生命周期绑在创建它的进程上（真机实测：进程一退显示即消失）。
 *
 * 形状上直接继承 AIDL 的 `Stub`（它本身就是 `Binder` → `IBinder`）：外部特权服务的 starter 是在
 * 一个没有 Android 服务框架的 shell 进程里 **直接实例化这个类并当 IBinder 用**，
 * 所以它不能是 `android.app.Service` 的子类 —— 那样会得到
 * `ClassCastException: … cannot be cast to android.os.IBinder`（真机 2026-11-15 实测）。
 */
@Suppress("unused") // 外部特权服务在 shell 进程里按类名反射实例化
class VscreenShellService : IVscreenShellService.Stub() {

    private val displays = ConcurrentHashMap<Int, VirtualDisplay>()

    override fun createDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int {
        if (width <= 0 || height <= 0 || dpi <= 0) {
            log("createDisplay rejected: bad geometry ${width}x$height/$dpi")
            return ERROR_ARGUMENTS
        }
        if (!surface.isValid) {
            log("createDisplay rejected: surface is not valid")
            return ERROR_ARGUMENTS
        }
        val context = shellContext()
        val manager = runCatching {
            val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            ctor.isAccessible = true
            ctor.newInstance(context)
        }.getOrElse { failure ->
            log("cannot construct DisplayManager: ${failure.javaClass.simpleName} $failure")
            return ERROR_UNAVAILABLE
        }

        // 先带可信标志（能拿到自己的焦点），被拒再降级 —— 有的系统不给 ADD_TRUSTED_DISPLAY。
        val attempts = listOf(FLAGS_TRUSTED, FLAGS_PLAIN)
        for (flags in attempts) {
            val created = runCatching {
                val method = DisplayManager::class.java.getMethod(
                    "createVirtualDisplay",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Surface::class.java,
                    Int::class.javaPrimitiveType
                )
                method.isAccessible = true
                method.invoke(manager, DISPLAY_NAME, width, height, dpi, surface, flags) as? VirtualDisplay
            }.getOrElse { failure ->
                log("createVirtualDisplay flags=0x${flags.toString(16)} failed: $failure")
                null
            }
            if (created != null) {
                val id = created.display.displayId
                displays[id] = created
                log("display created id=$id flags=0x${flags.toString(16)} ${width}x$height/$dpi")
                return id
            }
        }
        return ERROR_REJECTED
    }

    override fun startApp(displayId: Int, packageName: String, componentName: String): Int {
        if (!displays.containsKey(displayId)) {
            log("startApp rejected: display $displayId is not ours")
            return ERROR_ARGUMENTS
        }
        val component = componentName.takeIf { it.isNotBlank() } ?: "$packageName/.Settings"
        return runCatching {
            val process = Runtime.getRuntime()
                .exec(arrayOf("sh", "-c", "am start --display $displayId -n $component"))
            val output = readAll(process.inputStream) + readAll(process.errorStream)
            val code = process.waitFor()
            log("startApp display=$displayId $component rc=$code ${output.trim()}")
            code
        }.getOrElse { failure ->
            log("startApp failed: ${failure.javaClass.simpleName} $failure")
            ERROR_UNAVAILABLE
        }
    }

    override fun destroyDisplay(displayId: Int) {
        displays.remove(displayId)?.let { display ->
            runCatching { display.release() }
                .onFailure { log("destroyDisplay($displayId) failed: ${it.javaClass.simpleName}") }
        }
    }

    override fun runShellCommand(command: String): Int = runCatching {
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
        val output = readAll(process.inputStream) + readAll(process.errorStream)
        val code = process.waitFor()
        if (code != 0) log("runShellCommand rc=$code $command ${output.trim()}")
        code
    }.getOrElse { failure ->
        log("runShellCommand failed: ${failure.javaClass.simpleName} $failure")
        ERROR_UNAVAILABLE
    }

    override fun isAlive(): Boolean = true

    /**
     * 让 Context 报出 shell 身份。
     *
     * 关键不是包名，而是 [AttributionSource] 里声明的 uid：DisplayManagerService 建屏时会校验
     * 「packageName 必须与 owner uid 对应」，只改 `getPackageName()` 仍然会被拒。
     */
    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PACKAGE

        override fun getOpPackageName(): String = SHELL_PACKAGE

        @androidx.annotation.RequiresApi(31)
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(Process.SHELL_UID)
                .setPackageName(SHELL_PACKAGE)
                .build()
    }

    private companion object {
        const val TAG = "McaVscreenShell"
        const val SHELL_PACKAGE = "com.android.shell"
        const val DISPLAY_NAME = "mca-agent"

        const val ERROR_ARGUMENTS = -1
        const val ERROR_REJECTED = -2
        const val ERROR_UNAVAILABLE = -3

        // android.hardware.display.DisplayManager 的隐藏标志位
        const val FLAG_PUBLIC = 1 shl 0
        const val FLAG_OWN_CONTENT_ONLY = 1 shl 3
        const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        const val FLAG_ROTATES_WITH_CONTENT = 1 shl 7
        const val FLAG_TRUSTED = 1 shl 10
        const val FLAG_OWN_FOCUS = 1 shl 14

        const val FLAGS_PLAIN = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or
            FLAG_ROTATES_WITH_CONTENT
        const val FLAGS_TRUSTED = FLAGS_PLAIN or FLAG_TRUSTED or FLAG_OWN_FOCUS

        fun log(message: String) {
            android.util.Log.i(TAG, message)
        }

        /**
         * shell 进程里没有 Activity/Service 上下文，这里拿系统上下文。
         *
         * 外部特权服务 starter 起的进程里 `ActivityThread.currentActivityThread()` 通常已存在；
         * 若为空（纯 `app_process` 形态），按 scrcpy 的做法反射造一个。
         */
        fun shellContext(): Context {
            val existing = runCatching {
                val activityThreadClass = Class.forName("android.app.ActivityThread")
                val current = activityThreadClass.getMethod("currentActivityThread").invoke(null)
                if (current == null) {
                    null
                } else {
                    activityThreadClass.getMethod("getSystemContext").invoke(current) as? Context
                }
            }.getOrNull()
            if (existing != null) return ShellContext(existing)

            val created = runCatching {
                val activityThreadClass = Class.forName("android.app.ActivityThread")
                val ctor = activityThreadClass.getDeclaredConstructor()
                ctor.isAccessible = true
                val thread = ctor.newInstance()
                activityThreadClass.getDeclaredField("sCurrentActivityThread").apply {
                    isAccessible = true
                    set(null, thread)
                }
                activityThreadClass.getDeclaredField("mSystemThread").apply {
                    isAccessible = true
                    setBoolean(thread, true)
                }
                activityThreadClass.getMethod("getSystemContext").invoke(thread) as? Context
            }.getOrElse { failure ->
                log("shellContext unavailable: ${failure.javaClass.simpleName} $failure")
                null
            }
            return ShellContext(created ?: error("no shell context"))
        }

        fun readAll(stream: java.io.InputStream): String = runCatching {
            val sink = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var read = stream.read(buffer)
            while (read > 0) {
                sink.write(buffer, 0, read)
                read = stream.read(buffer)
            }
            String(sink.toByteArray(), Charsets.UTF_8)
        }.getOrDefault("")
    }
}
