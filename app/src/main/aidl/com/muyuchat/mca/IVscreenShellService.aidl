package com.muyuchat.mca;

import android.view.Surface;

/**
 * Shizuku UserService 边界：在 **shell 进程**里建一块「只显示自己内容」的虚拟屏。
 *
 * 为什么必须跨这一步：`MediaProjection.createVirtualDisplay` 建出来的显示带
 * `FLAG_PRESENTATION`，系统标记 `canHostTasks=false` —— `am start --display N` 会"成功"，
 * 但应用不会出现在那块屏上，投影继续镜像主屏（真机 2026-11-15 实测）。
 *
 * shell 进程用隐藏的 `DisplayManager.createVirtualDisplay(… OWN_CONTENT_ONLY …)` 建的屏
 * 才有承载任务的能力，而且画面会渲染到调用方给的 Surface 上。
 *
 * [surface] 由 App 进程的 `ImageReader` 提供；`Surface` 是 `Parcelable`，可以直接过 Binder。
 */
interface IVscreenShellService {
    /** 建屏，返回 displayId；失败返回负数（-1 参数/权限问题，-2 建屏被拒）。 */
    int createDisplay(in Surface surface, int width, int height, int dpi);

    /**
     * 把应用启动到 [displayId] 上，返回 `am start` 的退出码（0 表示成功）。
     *
     * [componentName] 为空时按 `包名/.Settings` 之类的默认组件解析。
     */
    int startApp(int displayId, String packageName, String componentName);

    /** 销毁这块屏；幂等。 */
    void destroyDisplay(int displayId);

    /**
     * 在 [displayId] 上注入输入，命令形如 `input -d 12 tap 300 600`。
     * 返回进程退出码（0 表示成功）。
     */
    int runShellCommand(String command);

    /** 常驻进程自检：返回 true 表示服务活着。 */
    boolean isAlive();
}
