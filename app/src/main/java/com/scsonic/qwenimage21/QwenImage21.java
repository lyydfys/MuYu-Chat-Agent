package com.scsonic.qwenimage21;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.Locale;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Minimal JNI facade for MCA's isolated Qwen-Image-2.1 worker process.
 *
 * <p>The Qwen MNN build has a private SONAME and must only be loaded from the
 * dedicated :qwen_image21 process. Runtime libraries are copied from APK
 * assets to app-private code cache and compared byte-for-byte before dlopen.
 */
public final class QwenImage21 {
    private static final String ASSET_ROOT = "qwen-image-2.1/";
    private static final String MANIFEST_NAME = "runtime-manifest.json";
    private static final String[] LIBRARIES = {
            "libc++_shared.so",
            "libmca_qwenimage21_mnn.so",
            "libqwenimage21_jni.so"
    };
    private static final String[] DSP_SKELETONS = {
            "libqi21_htp_v73.so",
            "libqi21_htp_v75.so",
            "libqi21_htp_v79.so",
            "libqi21_htp_v81.so"
    };
    private static volatile boolean librariesLoaded;

    /**
     * Primary DiT backend. Legacy MNN modes keep text encoder and VAE on CPU; streaming modes
     * ({@link #OPENCL_STREAMING}, {@link #VULKAN_STREAMING}, and {@link #HTP_STREAMING}) run
     * DMD2 2-step .qi21 graphs layer-by-layer with TAEQI2.1 tiny VAE preference.
     */
    public enum Backend {
        CPU(0, false),
        OPENCL(1, true),
        QNN(2, true),
        OPENCL_STREAMING(3, true),
        VULKAN_STREAMING(4, true),
        HTP_STREAMING(5, true);

        private final int nativeCode;
        private final boolean gpuLike;

        Backend(int nativeCode, boolean gpuLike) {
            this.nativeCode = nativeCode;
            this.gpuLike = gpuLike;
        }

        public int nativeCode() {
            return nativeCode;
        }

        public boolean isGpuLike() {
            return gpuLike;
        }

        public boolean isStreaming() {
            return this == OPENCL_STREAMING || this == VULKAN_STREAMING || this == HTP_STREAMING;
        }
    }

    private QwenImage21() {}

    public interface ProgressListener {
        void onProgress(int percent);
    }

    /** Extracts and verifies the ABI-matched private runtime, then loads it by absolute path. */
    public static synchronized File loadRuntimeLibraries(Context context) throws IOException {
        if (librariesLoaded) return runtimeDirectory(context);
        String abi = selectedAbi(context);
        String assetDirectory = ASSET_ROOT + abi + "/";
        JSONObject runtimeManifest;
        try (InputStream input = context.getAssets().open(assetDirectory + MANIFEST_NAME)) {
            ByteArrayOutputStream manifestBytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                manifestBytes.write(buffer, 0, count);
                if (manifestBytes.size() > 16 * 1024) {
                    throw new IOException("Qwen runtime asset manifest is too large.");
                }
            }
            if (manifestBytes.size() == 0) throw new IOException("Qwen runtime asset manifest is empty.");
            runtimeManifest = new JSONObject(manifestBytes.toString("UTF-8"));
        } catch (Exception error) {
            if (error instanceof IOException) throw (IOException) error;
            throw new IOException("Qwen runtime asset manifest is invalid.", error);
        }
        if (!"mca.qwen-image-2.1.runtime.v1".equals(runtimeManifest.optString("schema"))) {
            throw new IOException("Qwen runtime asset manifest has an unsupported schema.");
        }
        File targetDirectory = runtimeDirectory(context);
        if (!targetDirectory.isDirectory() && !targetDirectory.mkdirs()) {
            throw new IOException("Cannot create the private Qwen runtime directory.");
        }
        File[] verified = extractVerifiedSection(context, assetDirectory, targetDirectory, runtimeManifest, "libraries", LIBRARIES);
        // Optional Hexagon DSP ELF skeletons: extract and SHA-verify onto ADSP_LIBRARY_PATH,
        // but never pass them to System.load() (they are DSP ELFs, not ARM64 libraries).
        if (runtimeManifest.optJSONArray("dspSkeletons") != null) {
            extractVerifiedSection(context, assetDirectory, targetDirectory, runtimeManifest, "dspSkeletons", DSP_SKELETONS);
        }

        // Explicit path loading avoids the host application's MNN SONAME and
        // ensures libc++ is resolved before the private MNN dependency.
        for (File library : verified) System.load(library.getAbsolutePath());
        librariesLoaded = true;
        return targetDirectory;
    }

    private static File[] extractVerifiedSection(Context context, String assetDirectory, File targetDirectory,
                                                 JSONObject runtimeManifest, String section, String[] expected)
            throws IOException {
        JSONArray entries = runtimeManifest.optJSONArray(section);
        if (entries == null || entries.length() != expected.length) {
            throw new IOException("Qwen runtime asset manifest has an incomplete " + section + " set.");
        }
        java.util.HashMap<String, LibraryPin> pins = new java.util.HashMap<>();
        for (int index = 0; index < entries.length(); index++) {
            JSONObject entry = entries.optJSONObject(index);
            if (entry == null) throw new IOException("Qwen runtime manifest " + section + " entry is invalid.");
            String name = entry.optString("file");
            long size = entry.optLong("sizeBytes", -1L);
            String digest = entry.optString("sha256").toLowerCase(Locale.ROOT);
            if (name.contains("/") || name.contains("\\") || size <= 0
                    || !digest.matches("[0-9a-f]{64}") || pins.put(name, new LibraryPin(size, digest)) != null) {
                throw new IOException("Qwen runtime manifest contains an invalid " + section + " pin.");
            }
        }
        for (String name : expected) {
            if (!pins.containsKey(name)) throw new IOException("Qwen runtime manifest is missing " + name + ".");
        }
        File[] verified = new File[expected.length];
        for (int i = 0; i < expected.length; i++) {
            String name = expected[i];
            LibraryPin pin = pins.get(name);
            String assetPath = assetDirectory + name;
            long assetLength;
            String assetSha;
            try (InputStream input = context.getAssets().open(assetPath)) {
                MessageDigest digest = sha256();
                byte[] buffer = new byte[64 * 1024];
                long count = 0;
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                    count += read;
                }
                assetLength = count;
                assetSha = hex(digest.digest());
            } catch (IOException error) {
                throw new IOException("Qwen runtime binary is missing: " + name, error);
            }
            if (assetLength <= 0 || assetLength != pin.sizeBytes || !assetSha.equals(pin.sha256)) {
                throw new IOException("Qwen runtime APK asset does not match its pinned size/SHA-256: " + name);
            }

            File destination = new File(targetDirectory, name);
            if (destination.isFile() && destination.length() == assetLength
                    && assetSha.equals(sha256(destination))) {
                verified[i] = destination;
                continue;
            }

            File temporary = new File(targetDirectory, name + ".tmp");
            if (temporary.exists() && !temporary.delete()) {
                throw new IOException("Cannot replace the temporary Qwen runtime binary: " + name);
            }
            try (InputStream input = context.getAssets().open(assetPath);
                 FileOutputStream output = new FileOutputStream(temporary)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                output.getFD().sync();
            }
            if (temporary.length() != assetLength || !assetSha.equals(sha256(temporary))) {
                temporary.delete();
                throw new IOException("Qwen runtime copy failed its APK asset length/SHA-256 check: " + name);
            }
            if (destination.exists() && !destination.delete()) {
                temporary.delete();
                throw new IOException("Cannot replace the installed Qwen runtime binary: " + name);
            }
            if (!temporary.renameTo(destination)) {
                temporary.delete();
                throw new IOException("Cannot atomically install the Qwen runtime binary: " + name);
            }
            verified[i] = destination;
        }
        return verified;
    }

    public static File runtimeDirectory(Context context) {
        return new File(context.getCodeCacheDir(), "qwen-image-2.1-runtime");
    }

    private static String selectedAbi(Context context) throws IOException {
        // ApplicationInfo.nativeLibraryDir identifies the ABI selected by PackageManager for
        // this installed APK even on devices that advertise multiple translation ABIs.
        String appNativeDir = context.getApplicationInfo().nativeLibraryDir.toLowerCase(Locale.ROOT);
        if (appNativeDir.contains("/arm64") || appNativeDir.endsWith("\\arm64")) return "arm64-v8a";
        if (appNativeDir.contains("/x86_64") || appNativeDir.endsWith("\\x86_64")) return "x86_64";
        if (appNativeDir.contains("/x86") || appNativeDir.endsWith("\\x86")) return "x86";
        String abi = Build.SUPPORTED_ABIS.length == 0 ? "unknown" : Build.SUPPORTED_ABIS[0];
        if ("arm64-v8a".equals(abi)) return abi;
        throw new IOException("Qwen-Image-2.1 runtime is not packaged for this app ABI (" + abi + ").");
    }

    private static final class LibraryPin {
        final long sizeBytes;
        final String sha256;

        LibraryPin(long sizeBytes, String sha256) {
            this.sizeBytes = sizeBytes;
            this.sha256 = sha256;
        }
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception error) {
            throw new IOException("SHA-256 is unavailable.", error);
        }
    }

    private static String sha256(File file) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        return hex(digest.digest());
    }

    private static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder(bytes.length * 2);
        for (byte item : bytes) value.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        return value.toString();
    }

    public static long create(String modelDirectory, boolean useGpu, int threads) {
        return create(modelDirectory, useGpu ? Backend.OPENCL : Backend.CPU, null, threads);
    }

    /**
     * Creates the runtime with an explicit DiT backend. The text encoder and VAE are always
     * requested on CPU to keep their memory and operator coverage independent from the primary
     * backend. For QNN, {@code qnnRuntimePath} may point at an app-private directory containing
     * libQnnSystem.so and libQnnHtp.so; a null path lets the native loader use platform libraries.
     */
    public static long create(String modelDirectory, Backend backend, String qnnRuntimePath, int threads) {
        if (backend == null) throw new IllegalArgumentException("Qwen backend is required.");
        if (!configureQnnRuntimePath(backend == Backend.QNN ? qnnRuntimePath : null)) return 0;
        return nativeCreateWithBackend(modelDirectory, backend.nativeCode(), true, true, 0,
                Math.max(1, threads));
    }

    /** Configures DMD2 streaming options on an initialized runtime handle. */
    public static void setStreamingConfig(long handle, boolean useVulkan, boolean useDitQ8,
                                          boolean useTextEncoder4B) {
        if (handle != 0) nativeSetStreamingConfig(handle, useVulkan, useDitQ8, useTextEncoder4B);
    }

    /** Configures an optional bounded app-private disk cache directory for TE embeddings. */
    public static void setTeCacheDir(long handle, String cacheDir) {
        if (handle != 0) nativeSetTeCacheDir(handle, cacheDir);
    }

    /** Runs an on-device OpenCL vs Vulkan W4A16 GEMM micro-benchmark and returns JSON metrics. */
    public static String benchmarkGemm() {
        return nativeBenchmarkGemm();
    }

    /** Preloads QNN host libraries before MNN creates its runtime, without a device allowlist. */
    public static boolean configureQnnRuntimePath(String path) {
        return nativeSetQnnRuntimePath(path);
    }

    public static int generate(long handle, String prompt, String inputImage, String outputPng,
                               int width, int height, int steps, int seed, ProgressListener listener) {
        return nativeGenerate(handle, prompt, inputImage, outputPng, steps, seed, width, height, listener);
    }

    public static int generateV2(long handle, String prompt, String inputImages, String outputPng,
                                 int width, int height, int steps, int seed, int modeCode,
                                 boolean tinyVae, int threads, ProgressListener listener) {
        return nativeGenerateV2(handle, prompt, inputImages, outputPng, steps, seed, width, height,
                modeCode, tinyVae, Math.max(1, threads), listener);
    }

    public static String lastError(long handle) {
        return nativeLastError(handle);
    }

    /**
     * Returns native-only execution evidence for the isolated runtime.  The
     * payload distinguishes the requested backend from MNN's effective
     * backend after graph execution, so an OpenCL request that fell back to
     * CPU cannot be published as a GPU result.
     */
    public static String executionAudit(long handle) {
        return nativeExecutionAudit(handle);
    }

    public static int availableMemoryMB() {
        return nativeAvailableMemoryMB();
    }

    public static void release(long handle) {
        if (handle != 0) nativeRelease(handle);
    }

    private static native long nativeCreate(String modelDir, boolean useGpu, boolean textEncoderOnCpu,
                                             boolean vaeOnCpu, int memoryMode, int threads);
    private static native long nativeCreateWithBackend(String modelDir, int backendCode,
                                                       boolean textEncoderOnCpu, boolean vaeOnCpu,
                                                       int memoryMode, int threads);
    private static native void nativeSetStreamingConfig(long handle, boolean useVulkan,
                                                        boolean useDitQ8, boolean useTextEncoder4B);
    private static native void nativeSetTeCacheDir(long handle, String cacheDir);
    private static native String nativeBenchmarkGemm();
    private static native boolean nativeSetQnnRuntimePath(String path);
    private static native int nativeGenerate(long handle, String prompt, String inputImage, String outputPng,
                                             int steps, int seed, int width, int height, ProgressListener listener);
    private static native int nativeGenerateV2(long handle, String prompt, String inputImages, String outputPng,
                                               int steps, int seed, int width, int height, int modeCode,
                                               boolean tinyVae, int threads, ProgressListener listener);
    private static native String nativeLastError(long handle);
    private static native String nativeExecutionAudit(long handle);
    private static native int nativeAvailableMemoryMB();
    private static native void nativeRelease(long handle);
}
