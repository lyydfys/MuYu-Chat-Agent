package com.muyuchat.core.nativebridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/** Standalone Android app_process probe. Uses production JNI in a separate VM, no APK data writes. */
public final class NativeLlamaBridge {
    private native void initBackends(String dir);
    private native int loadModel(String path, String params);
    private native int beginCompletion(String messages, String params);
    private native String generateNextChunk();
    private native void requestStop();
    private native String getRuntimeStatsJson();
    private native void unloadModel();
    private native void shutdown();

    private static long counter(String file, String prefix) {
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            for (String s; (s = reader.readLine()) != null;) {
                if (s.startsWith(prefix)) return Long.parseLong(s.substring(prefix.length()).trim().split("\\s+")[0]);
            }
        } catch (java.io.IOException | SecurityException | NumberFormatException unavailable) {
            // Process counters are optional on restricted Android builds.
        }
        return -1;
    }

    private static String sha256(String value) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte b : hash) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    private JSONObject report(String stage) throws Exception {
        JSONObject stats = new JSONObject(getRuntimeStatsJson());
        stats.remove("modelPath");
        System.out.println(stage + " " + stats);
        return stats;
    }

    private static long delta(JSONObject after, JSONObject before, String field) {
        return after.optLong(field) - before.optLong(field);
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (Exception error) {
            error.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        if (args.length < 3) throw new IllegalArgumentException("dir model config-json [repetitions] [stop-after-chunks] [prompt]");
        System.load(new File(args[0], "libmca_native.so").getAbsolutePath());
        NativeLlamaBridge engine = new NativeLlamaBridge();
        engine.initBackends(args[0]);
        String config = args[2];
        int repeat = args.length > 3 ? Integer.parseInt(args[3]) : 1;
        int stop = args.length > 4 ? Integer.parseInt(args[4]) : 0;
        String prompt = args.length > 5 ? args[5] :
            "Explain in detail how a rainbow forms and how its colors depend on the angle of sunlight. Include five examples.";
        String messages = new JSONArray().put(new JSONObject().put("role","user").put("content",prompt)).toString();
        try {
            int rc = engine.loadModel(args[1], config);
            JSONObject loaded = engine.report("load");
            if (rc != 0) throw new IllegalStateException("load " + rc);
            int budget = loaded.getJSONObject("effectiveConfig").optInt("moe_cache_mib");
            boolean strict = "require_requested_backend".equals(new JSONObject(config).optString("fallback_policy"));
            if (strict && budget != new JSONObject(config).optInt("moe_cache_mib")) {
                throw new IllegalStateException("unexpected fallback");
            }
            for (int i = 0; i < repeat; ++i) {
                long start = System.nanoTime();
                rc = engine.beginCompletion(messages, config);
                JSONObject prefill = engine.report("prefill");
                if (rc < 0) throw new IllegalStateException("begin " + rc);
                JSONObject initial = prefill.optJSONObject("moeCache");
                long beforeRead = counter("/proc/self/io", "read_bytes:");
                long decode = System.nanoTime();
                long first = 0;
                long windowStart = decode;
                int windowTokens = 0;
                StringBuilder result = new StringBuilder();
                int chunks = 0;
                for (String piece; (piece = engine.generateNextChunk()) != null;) {
                    if (first == 0 && !piece.isEmpty()) first = System.nanoTime();
                    result.append(piece);
                    if (++chunks == stop && i == 0) engine.requestStop();
                    if (chunks % 128 == 0) {
                        long now = System.nanoTime();
                        int total = new JSONObject(engine.getRuntimeStatsJson()).getInt("completionTokens");
                        System.out.printf(Locale.ROOT, "window run=%d tokens=%d..%d wallTps=%.3f%n",
                            i, windowTokens, total, (total - windowTokens) * 1e9 / (now - windowStart));
                        windowStart = now;
                        windowTokens = total;
                    }
                }
                long end = System.nanoTime();
                long afterRead = counter("/proc/self/io", "read_bytes:");
                long peakRssKiB = counter("/proc/self/status", "VmHWM:");
                JSONObject stats = engine.report("end");
                int n = stats.getInt("completionTokens");
                double readMiB = beforeRead < 0 || afterRead < beforeRead ? Double.NaN :
                    (afterRead - beforeRead) / 1048576.0 / Math.max(n, 1);
                if (stats.optString("lastError").length() > 0 || n <= 0 || first == 0) {
                    throw new IllegalStateException("no valid completion");
                }
                boolean requestedStop = i == 0 && stop > 0;
                if (requestedStop != "stop_requested".equals(stats.optString("generationStopReason"))) {
                    throw new IllegalStateException("unexpected stop state: " + stats.optString("generationStopReason"));
                }
                System.out.printf(Locale.ROOT, "check run=%d sha256=%s peakRssKiB=%d reason=%s%n",
                    i, sha256(result.toString()), peakRssKiB, stats.optString("generationStopReason"));
                if (budget > 0) {
                    JSONObject current = stats.getJSONObject("moeCache");
                    long hits = delta(current, initial, "hits");
                    long misses = delta(current, initial, "misses");
                    JSONObject htp = stats.getJSONObject("htpExecutionEvidence");
                    if (!htp.getBoolean("available") || delta(htp, prefill.getJSONObject("htpExecutionEvidence"),
                            "batchesCompleted") <= 0) {
                        throw new IllegalStateException("no HTP execution during decode");
                    }
                    if (hits + misses == 0 || current.getLong("allocatedBytes") == 0) {
                        throw new IllegalStateException("expert cache never used");
                    }
                    System.out.printf(Locale.ROOT,
                        "cache run=%d hitPct=%.2f uploadMiBPerToken=%.2f uploadMsPerToken=%.2f routerMsPerToken=%.2f%n",
                        i,100.0*hits/(hits+misses),delta(current,initial,"uploadBytes")/1048576.0/n,
                        delta(current,initial,"uploadUs")/1000.0/n,delta(current,initial,"routerUs")/1000.0/n);
                }
                System.out.printf(Locale.ROOT, "run=%d tokens=%d ttft=%.3fs wallTps=%.3f readMiBPerToken=%.2f output=%s%n",
                    i,n,(first-start)/1e9,n*1e9/(end-decode),readMiB,JSONObject.quote(result.toString()));
            }
        } finally {
            try {
                engine.unloadModel();
                JSONObject unloaded = engine.report("unload");
                JSONObject cache = unloaded.optJSONObject("moeCache");
                if (unloaded.optBoolean("loaded") || (cache != null && cache.optLong("allocatedBytes") != 0)) {
                    throw new IllegalStateException("unload did not reset runtime");
                }
            } finally {
                engine.shutdown();
            }
        }
    }
}
