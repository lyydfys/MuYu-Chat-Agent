package com.muyuchat.mca.priv;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Process;
import android.view.Surface;
import java.io.*;
import java.nio.ByteBuffer;

/**
 * 探测 3（M2 的关键）：**我们自己的 shell 进程**能否建虚拟屏并抓到帧。
 *
 * 与 Shizuku 路径的差别只有一处：这里没有 `bindUserService`，进程是 `app_process` 直接起的，
 * 所以能证明「不需要 Shizuku 也能建屏」。
 */
public final class VDProbe {

    static final String SHELL_PACKAGE = "com.android.shell";
    static final String DISPLAY_NAME = "mca-agent";
    static final int FLAG_PUBLIC = 1 << 0;
    static final int FLAG_OWN_CONTENT_ONLY = 1 << 3;
    static final int FLAG_SUPPORTS_TOUCH = 1 << 6;
    static final int FLAG_ROTATES_WITH_CONTENT = 1 << 7;
    static final int FLAG_TRUSTED = 1 << 10;
    static final int FLAG_OWN_FOCUS = 1 << 14;
    static final int FLAGS_PLAIN = FLAG_PUBLIC | FLAG_OWN_CONTENT_ONLY | FLAG_SUPPORTS_TOUCH | FLAG_ROTATES_WITH_CONTENT;
    static final int FLAGS_TRUSTED = FLAGS_PLAIN | FLAG_TRUSTED | FLAG_OWN_FOCUS;

    static class ShellContext extends ContextWrapper {
        ShellContext(Context base) { super(base); }
        @Override public String getPackageName() { return SHELL_PACKAGE; }
        @Override public String getOpPackageName() { return SHELL_PACKAGE; }
        @Override public AttributionSource getAttributionSource() {
            return new AttributionSource.Builder(android.os.Process.SHELL_UID).setPackageName(SHELL_PACKAGE).build();
        }
    }

    static Context shellContext() throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object current = at.getMethod("currentActivityThread").invoke(null);
        Context system = null;
        if (current != null) system = (Context) at.getMethod("getSystemContext").invoke(current);
        if (system == null) {
            // app_process 直起时没有 ActivityThread；用 systemMain() 正规初始化，
            // 手工 new + 塞字段会让进程直接被系统杀掉（真机实测 Killed）。
            java.lang.reflect.Method systemMain = at.getMethod("systemMain");
            Object thread = systemMain.invoke(null);
            system = (Context) at.getMethod("getSystemContext").invoke(thread);
        }
        return new ShellContext(system);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("VD uid=" + android.os.Process.myUid());
        try { android.os.Looper.prepareMainLooper(); } catch (Throwable ignored) { }
        Context context = shellContext();
        DisplayManager manager;
        java.lang.reflect.Constructor<DisplayManager> ctor =
            DisplayManager.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        manager = ctor.newInstance(context);

        int width = 720, height = 1280, dpi = 320;
        ImageReader reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        Surface surface = reader.getSurface();

        VirtualDisplay display = null;
        int usedFlags = 0;
        for (int flags : new int[]{FLAGS_TRUSTED, FLAGS_PLAIN}) {
            try {
                java.lang.reflect.Method m = DisplayManager.class.getMethod("createVirtualDisplay",
                    String.class, int.class, int.class, int.class, Surface.class, int.class);
                m.setAccessible(true);
                display = (VirtualDisplay) m.invoke(manager, DISPLAY_NAME, width, height, dpi, surface, flags);
                usedFlags = flags;
                break;
            } catch (Throwable t) {
                System.out.println("createVirtualDisplay flags=0x" + Integer.toHexString(flags) + " failed: " + t.getCause());
            }
        }
        if (display == null) { System.out.println("RESULT display=null"); return; }
        int displayId = display.getDisplay().getDisplayId();
        System.out.println("RESULT displayId=" + displayId + " flags=0x" + Integer.toHexString(usedFlags));

        runShell("am start --display " + displayId + " -n com.android.settings/.Settings");
        Thread.sleep(4000);

        Image image = null;
        for (int i = 0; i < 20 && image == null; i++) {
            image = reader.acquireLatestImage();
            if (image == null) Thread.sleep(200);
        }
        if (image == null) {
            System.out.println("RESULT frame=none");
        } else {
            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int rowStride = plane.getRowStride();
            int pixelStride = plane.getPixelStride();
            Bitmap bitmap = Bitmap.createBitmap(width + (rowStride - pixelStride * width) / pixelStride,
                height, Bitmap.Config.ARGB_8888);
            bitmap.copyPixelsFromBuffer(buffer);
            Bitmap cropped = Bitmap.createBitmap(bitmap, 0, 0, width, height);
            File out = new File("/data/local/tmp/mca-vd-frame.png");
            FileOutputStream fos = new FileOutputStream(out);
            cropped.compress(Bitmap.CompressFormat.PNG, 90, fos);
            fos.close();
            image.close();
            System.out.println("RESULT frame=" + out.length() + " bytes");
        }
        display.release();
        reader.close();
        System.out.println("RESULT done");
    }

    static void runShell(String command) {
        try {
            java.lang.Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", command});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) System.out.println("  am> " + line);
            System.out.println("  am rc=" + p.waitFor());
        } catch (Throwable t) { System.out.println("  am failed: " + t); }
    }
}