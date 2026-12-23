import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Properties
import kotlin.io.path.createTempFile

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

fun strictBooleanProperty(value: String?, name: String): Boolean? = value
    ?.trim()
    ?.lowercase()
    ?.let { normalized ->
        when (normalized) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> throw GradleException("$name must be true or false, but was '$value'.")
        }
    }

fun String.withLfLineEndings(): String = replace("\r\n", "\n").replace('\r', '\n')

fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes)
    .joinToString(separator = "") { byte -> "%02x".format(byte) }

data class McaCommandResult(
    val exitCode: Int,
    val stdout: ByteArray,
    val stderr: String,
)

fun runMcaCommand(arguments: List<String>): McaCommandResult {
    val stderrFile = createTempFile("mca-command-", ".stderr").toFile()
    try {
        val process = try {
            ProcessBuilder(arguments)
                .redirectError(stderrFile)
                .start()
        } catch (error: Exception) {
            throw GradleException("Unable to run '${arguments.firstOrNull() ?: "command"}'.", error)
        }
        val stdout = process.inputStream.use { it.readBytes() }
        val exitCode = process.waitFor()
        val stderr = stderrFile.readText(StandardCharsets.UTF_8)
        return McaCommandResult(exitCode, stdout, stderr)
    } finally {
        stderrFile.delete()
    }
}

val configuredMnnSourceRoot = providers.gradleProperty("mcaMnnSourceRoot")
    .orElse(providers.environmentVariable("MCA_MNN_SOURCE_ROOT"))
val mcaMnnSourceRootCandidate = configuredMnnSourceRoot.orNull
    ?.takeIf { it.isNotBlank() }
    ?.let(::file)
    ?: rootProject.file("third_party/MNN")
val mcaMnnSourceRoot = mcaMnnSourceRootCandidate.takeIf { it.isDirectory }
val mcaMnnAndroidBuildRoot = providers.gradleProperty("mcaMnnAndroidBuildRoot")
    .orElse(providers.environmentVariable("MCA_MNN_ANDROID_BUILD_ROOT"))
val mcaMnnVendorManifest = providers.gradleProperty("mcaMnnVendorManifest")
    .orElse(providers.environmentVariable("MCA_MNN_VENDOR_MANIFEST"))
val mcaMnnVendorRequired = strictBooleanProperty(
    providers.gradleProperty("mcaMnnVendorRequired")
        .orElse(providers.environmentVariable("MCA_MNN_VENDOR_REQUIRED"))
        .orNull,
    "mcaMnnVendorRequired",
)
// Android library variant matching can invoke this module's `*Release*` CMake
// tasks while building an app Debug APK. Use the requested top-level task,
// rather than that implementation detail, to identify an isolated debug
// runtime experiment. A release invocation can never opt out of vendor
// verification.
val mcaDebugOnlyInvocation = run {
    val requestedTasks = gradle.startParameter.taskNames.map(String::lowercase)
    requestedTasks.any { "debug" in it } && requestedTasks.none { "release" in it }
}
val mcaMnnDebugRuntimeExperiment = run {
    mcaMnnVendorRequired == false && mcaDebugOnlyInvocation
}
// MNN 3.5 is only used in an isolated chat/VLM compatibility experiment. Its
// diffusion API predates the local safe runner, so it must be possible to
// leave that unrelated shim out of this Debug APK. Never allow that switch to
// alter a normal/debug product build or any release invocation.
val mcaWithMnnDiffusionRequested = strictBooleanProperty(
    providers.gradleProperty("mcaWithMnnDiffusion")
        .orElse(providers.environmentVariable("MCA_WITH_MNN_DIFFUSION"))
        .orNull,
    "mcaWithMnnDiffusion",
)
val mcaWithMnnDiffusion = when (mcaWithMnnDiffusionRequested) {
    false -> {
        check(mcaMnnDebugRuntimeExperiment) {
            "mcaWithMnnDiffusion=false is only permitted for an isolated Debug MNN runtime experiment."
        }
        false
    }
    else -> true
}
val mcaQnnSdkRoot = providers.gradleProperty("mcaQnnSdkRoot")
    .orElse(providers.environmentVariable("MCA_QNN_SDK_ROOT"))
// llama.cpp Hexagon (HTP) backend for LLM layer offload. The host backend is
// compiled against the checked-in IDL sources and the matching MCA DSP skeletons;
// only the Hexagon SDK headers are read from this path, so the DSP toolchain is
// not needed on the build machine. Without the property the backend stays off
// and the APK keeps the CPU/OpenCL paths unchanged.
val mcaHexagonSdkRoot = providers.gradleProperty("mcaHexagonSdkRoot")
    .orElse(providers.environmentVariable("MCA_HEXAGON_SDK_ROOT"))
val mcaQnnRuntimeRoot = providers.gradleProperty("mcaQnnRuntimeRoot")
    .orElse(providers.environmentVariable("MCA_QNN_RUNTIME_ROOT"))
val mcaQnnRuntimeOverrideGenieX = strictBooleanProperty(
    providers.gradleProperty("mcaQnnRuntimeOverrideGenieX")
        .orElse(providers.environmentVariable("MCA_QNN_RUNTIME_OVERRIDE_GENIEX"))
        .orNull,
    "mcaQnnRuntimeOverrideGenieX",
) ?: false
val mcaQnnTypedBindingsRequiredOverride = strictBooleanProperty(
    providers.gradleProperty("mcaQnnTypedBindingsRequired")
        .orElse(providers.environmentVariable("MCA_QNN_TYPED_BINDINGS_REQUIRED"))
        .orNull,
    "mcaQnnTypedBindingsRequired",
)
// A normal APK must not silently package a QNN JNI stub that can only fail at
// runtime when the user selects a QNN image model. Keep an explicit opt-out for
// isolated Debug builds, but make typed graph bindings the product default.
val mcaQnnTypedBindingsRequired = mcaQnnTypedBindingsRequiredOverride ?: true
if (!mcaQnnTypedBindingsRequired && !mcaDebugOnlyInvocation) {
    throw GradleException(
        "mcaQnnTypedBindingsRequired=false is only permitted for an isolated Debug native experiment."
    )
}
val mcaWithLlamaCpp = strictBooleanProperty(
    providers.gradleProperty("mcaWithLlamaCpp")
        .orElse(providers.environmentVariable("MCA_WITH_LLAMA_CPP"))
        .orNull,
    "mcaWithLlamaCpp",
) ?: true
val mcaAbiFilters = providers.gradleProperty("mca.abis")
    .orElse("arm64-v8a,x86_64")
    .get()
    .split(",")
    .map { it.trim() }
    .filter { it.isNotBlank() }
// MNN's current Android CMake build emits a coherent split runtime at the
// build root.  Older build directories keep a second, nested `OFF/` layout.
// Do not mix those layouts: libllm is ABI-coupled to MNN/Express/OpenCL/CV/
// Audio, and selecting a fresh libllm with stale dependencies can crash Omni
// model loading.  Prefer the current layout as one atomic set and retain the
// legacy layout only as a compatibility fallback for older vendor builds.
val mcaMnnCurrentRuntimeRelativeLibs = listOf(
    "libMNN.so",
    "libMNN_Express.so",
    "libMNN_CL.so",
    "tools/cv/libMNNOpenCV.so",
    "tools/audio/libMNNAudio.so",
    "libllm.so",
)
val mcaMnnLegacyRuntimeRelativeLibs = listOf(
    "OFF/arm64-v8a/libMNN.so",
    "express/OFF/arm64-v8a/libMNN_Express.so",
    "source/backend/opencl/OFF/arm64-v8a/libMNN_CL.so",
    "tools/cv/OFF/arm64-v8a/libMNNOpenCV.so",
    "tools/audio/OFF/arm64-v8a/libMNNAudio.so",
    "OFF/arm64-v8a/libllm.so"
)
val mcaMnnRuntimeLayoutCandidates = listOf(
    "current" to mcaMnnCurrentRuntimeRelativeLibs,
    "legacy" to mcaMnnLegacyRuntimeRelativeLibs,
)
data class McaMnnRuntimeSelection(
    val root: File,
    val layout: String,
    val relativeLibs: List<String>,
)
val mcaMnnRuntimeSelection = run {
    val explicitBuildRoot = mcaMnnAndroidBuildRoot.orNull?.takeIf { it.isNotBlank() }?.let(::file)
    val sourceRoot = mcaMnnSourceRoot
    val candidateRoots = buildList {
        explicitBuildRoot?.let(::add)
        sourceRoot?.let { root ->
            add(root.resolve("project/android/build_64_mca_full"))
        }
    }
    candidateRoots.firstNotNullOfOrNull { root ->
        mcaMnnRuntimeLayoutCandidates.firstOrNull { (_, relativeLibs) ->
            relativeLibs.all { relativePath -> root.resolve(relativePath).isFile }
        }?.let { (layout, relativeLibs) ->
            McaMnnRuntimeSelection(root, layout, relativeLibs)
        }
    }
}
val mcaMnnRuntimeRoot = mcaMnnRuntimeSelection?.root
val mcaMnnRuntimeLibs = mcaMnnRuntimeSelection
    ?.let { selection -> selection.relativeLibs.map(selection.root::resolve) }
    .orEmpty()
val mcaMnnSharedLib = mcaMnnRuntimeLibs.firstOrNull()
val mcaMnnRuntimeStamp = mcaMnnRuntimeRoot?.resolve("mca-mnn-runtime.properties")
val mcaMnnGeneratedJniLibs = layout.buildDirectory.dir("generated/mcaMnnJniLibs/main")
// A build without an explicit QNN runtime synchronizes an empty directory.
// Keep it separate from the selected SDK between preBuild and the JNI merge.
// Only the selected directory is ever registered as a source set.
val mcaQnnOutputSlot = mcaQnnRuntimeRoot.orNull?.takeIf { it.isNotBlank() }?.let { root ->
    val selection = file(root).absoluteFile.normalize().path + "|" + mcaQnnRuntimeOverrideGenieX
    "runtime-" + sha256Hex(selection.toByteArray(StandardCharsets.UTF_8)).take(24)
} ?: "main"
val mcaQnnGeneratedJniLibs = layout.buildDirectory.dir("generated/mcaQnnJniLibs/$mcaQnnOutputSlot")
// A complete HTP profile has more than System/Htp plus a Skel/Stub pair on
// newer QAIRT releases: the versioned HTP transport (`libQnnHtpVxx.so`) and
// its calculator stub are also loaded on the DSP path.  Keep every versioned
// HTP companion from an explicitly selected, coherent runtime root together.
val qnnRuntimeLibraryName = Regex("""^libQnn(System|Saver|Htp|HtpPrepare|HtpV.*)\.so$""")
// The HTP host uses cdsprpc for the CDSP transport on several Snapdragon
// generations.  It is not a QNN-prefixed filename, but when an explicit
// coherent runtime root is requested it must travel with that same runtime
// into the app-private native library directory.  Relying on a shell-side or
// OEM copy is neither linkable nor reproducible for a regular app process.
val qnnRuntimeTransportLibraryNames = setOf("libcdsprpc.so")
val qnnRuntimeLibrariesProvidedByGenieX = buildSet {
    // The SM8550 validation profile uses the System/HTP pair from the same
    // runtime bundle as its V73 Skel/Stub. Keep this opt-in: the default APK
    // continues to use GenieX's QAIRT host runtime for its V79/V81 paths.
    if (!mcaQnnRuntimeOverrideGenieX) {
        add("libQnnSystem.so")
        add("libQnnHtp.so")
    }
    addAll(
        listOf(
            "libQnnSaver.so",
            "libQnnHtpPrepare.so",
            "libQnnHtpV79.so",
            "libQnnHtpV79CalculatorStub.so",
            "libQnnHtpV79Skel.so",
            "libQnnHtpV79Stub.so",
            "libQnnHtpV81.so",
            "libQnnHtpV81CalculatorStub.so",
            "libQnnHtpV81Skel.so",
            "libQnnHtpV81Stub.so"
        )
    )
}.toSet()
val mcaQnnRuntimeLibs = mcaQnnRuntimeRoot.orNull
    ?.takeIf { it.isNotBlank() }
    ?.let(::file)
    ?.takeIf { it.isDirectory }
    ?.walkTopDown()
    ?.filter {
        it.isFile &&
            (qnnRuntimeLibraryName.matches(it.name) || it.name in qnnRuntimeTransportLibraryNames) &&
            it.name !in qnnRuntimeLibrariesProvidedByGenieX
    }
    ?.distinctBy { it.name }
    ?.toList()
    .orEmpty()
val mcaQnnRequiredHeaders = listOf(
    "include/QNN/QnnInterface.h",
    "include/QNN/QnnBackend.h",
    "include/QNN/QnnContext.h",
    "include/QNN/QnnDevice.h",
    "include/QNN/QnnGraph.h",
    "include/QNN/QnnTensor.h",
    "include/QNN/HTP/QnnHtpDevice.h",
    "include/QNN/System/QnnSystemInterface.h"
)
val mcaQnnSdkRoots = listOfNotNull(
    mcaQnnSdkRoot.orNull?.takeIf(String::isNotBlank),
    providers.environmentVariable("QNN_SDK_ROOT").orNull?.takeIf(String::isNotBlank),
    providers.environmentVariable("QAIRT_SDK_ROOT").orNull?.takeIf(String::isNotBlank)
)
    .map(::file)
    .distinctBy { it.absoluteFile.normalize().path.lowercase() }
val mcaQnnCompleteSdkRoot = mcaQnnSdkRoots.firstOrNull { root ->
    mcaQnnRequiredHeaders.all { relativePath -> root.resolve(relativePath).isFile }
}
val mcaQnnSdkRootForCMake = mcaQnnCompleteSdkRoot
    ?: mcaQnnSdkRoots.firstOrNull { it.resolve("include/QNN/QnnInterface.h").isFile }
    ?: mcaQnnSdkRoots.firstOrNull()
val verifyMcaQnnSdkHeaders = tasks.register("verifyMcaQnnSdkHeaders") {
    group = "verification"
    description = "Fails when a QNN product build cannot compile typed QAIRT/QNN graph bindings."

    doLast {
        if (mcaQnnCompleteSdkRoot == null) {
            val inspected = if (mcaQnnSdkRoots.isEmpty()) {
                "  - no SDK root configured"
            } else {
                mcaQnnSdkRoots.joinToString(separator = "\n") { root ->
                    val missing = mcaQnnRequiredHeaders.filterNot { root.resolve(it).isFile }
                    "  - ${root.absolutePath}: missing ${missing.joinToString()}"
                }
            }
            throw GradleException(
                """
                Typed QAIRT/QNN bindings are required for this build, but a complete SDK header set was not found.
                Configure -PmcaQnnSdkRoot=<QAIRT SDK root> (or MCA_QNN_SDK_ROOT/QNN_SDK_ROOT/QAIRT_SDK_ROOT).
                Inspected SDK roots:
                $inspected
                A stub is only allowed for an explicitly opted-in isolated Debug build
                using -PmcaQnnTypedBindingsRequired=false; product builds must include
                the typed graph runner.
                """.trimIndent()
            )
        }
        logger.lifecycle("MCA typed QAIRT/QNN bindings verified at ${mcaQnnCompleteSdkRoot.absolutePath}")
    }
}

val verifyMcaMnnVendor = tasks.register("verifyMcaMnnVendor") {
    group = "verification"
    description = "Fails when the pinned MNN checkout differs from the repository-owned overlay."

    doLast {
        val manifestFile = mcaMnnVendorManifest.orNull
            ?.takeIf { it.isNotBlank() }
            ?.let(::file)
            ?: rootProject.file("vendor/mnn/mnn-vendor.properties")
        if (!manifestFile.isFile) {
            throw GradleException(
                "MNN vendor manifest is missing: ${manifestFile.absolutePath}. " +
                    "Restore repository vendor metadata before a product native build."
            )
        }
        val manifest = Properties().apply {
            manifestFile.inputStream().use(::load)
        }
        fun requiredManifestValue(name: String): String = manifest.getProperty(name)
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?: throw GradleException("MNN vendor manifest is missing required property '$name'.")

        val expectedCommit = requiredManifestValue("commit").lowercase()
        val expectedPatchSha = requiredManifestValue("patchSha256").lowercase()
        if (!Regex("[0-9a-f]{40}").matches(expectedCommit)) {
            throw GradleException("MNN vendor manifest commit must be a full 40-character SHA-1.")
        }
        if (!Regex("[0-9a-f]{64}").matches(expectedPatchSha)) {
            throw GradleException("MNN vendor manifest patchSha256 must be a full SHA-256.")
        }
        val patchFile = manifestFile.parentFile.resolve(requiredManifestValue("patch")).normalize()
        if (!patchFile.isFile) {
            throw GradleException("MNN vendor patch is missing: ${patchFile.absolutePath}")
        }
        val patchText = patchFile.readText(StandardCharsets.UTF_8).withLfLineEndings()
        val actualPatchSha = sha256Hex(patchText.toByteArray(StandardCharsets.UTF_8))
        if (actualPatchSha != expectedPatchSha) {
            throw GradleException(
                "MNN vendor patch checksum mismatch. Expected $expectedPatchSha, got $actualPatchSha."
            )
        }
        val expectedFiles = requiredManifestValue("files")
            .split('|')
            .map(String::trim)
            .filter(String::isNotEmpty)
        val patchFiles = Regex("(?m)^diff --git a/(.+) b/(.+)$")
            .findAll(patchText)
            .map { match ->
                val before = match.groupValues[1]
                val after = match.groupValues[2]
                if (before != after) {
                    throw GradleException("MNN vendor patch renames are not supported: $before -> $after")
                }
                before
            }
            .toList()
        if (patchFiles != expectedFiles) {
            throw GradleException(
                "MNN vendor manifest file list does not match the patch: ${patchFiles.joinToString()}."
            )
        }

        val sourceRoot = mcaMnnSourceRootCandidate.absoluteFile.normalize()
        if (!sourceRoot.isDirectory) {
            throw GradleException(
                "MNN vendor checkout is missing: ${sourceRoot.absolutePath}. " +
                    "Run tools/vendor/bootstrap-mnn-vendor.ps1."
            )
        }
        val git = providers.gradleProperty("mcaGitExecutable")
            .orElse(providers.environmentVariable("MCA_GIT_EXECUTABLE"))
            .orElse("git")
            .get()
        fun gitResult(vararg arguments: String): McaCommandResult = runMcaCommand(
            listOf(git, "-C", sourceRoot.absolutePath) + arguments
        )
        fun requireGit(result: McaCommandResult, action: String): McaCommandResult {
            if (result.exitCode != 0) {
                throw GradleException(
                    "Unable to $action for MNN vendor checkout (exit ${result.exitCode}): " +
                        result.stderr.trim().ifEmpty { "no diagnostic output" }
                )
            }
            return result
        }

        val head = String(
            requireGit(gitResult("rev-parse", "HEAD"), "read HEAD").stdout,
            StandardCharsets.UTF_8,
        ).trim().lowercase()
        if (head != expectedCommit) {
            throw GradleException("MNN vendor commit mismatch. Expected $expectedCommit, got $head.")
        }
        val status = String(
            requireGit(
                gitResult("status", "--porcelain=v1", "--untracked-files=all"),
                "read status",
            ).stdout,
            StandardCharsets.UTF_8,
        ).withLfLineEndings()
        val untracked = status.lineSequence().filter { it.startsWith("??") }.toList()
        if (untracked.isNotEmpty()) {
            throw GradleException(
                "MNN vendor checkout contains untracked drift:\n${untracked.joinToString("\n")}"
            )
        }
        val diffCommand = runMcaCommand(
            listOf(
                git, "-c", "core.safecrlf=false", "-c", "diff.suppressBlankEmpty=true",
                "-C", sourceRoot.absolutePath,
                "diff", "--binary", "--full-index", "--no-ext-diff", "--no-color", "HEAD", "--",
            )
        )
        val currentDiff = String(
            requireGit(diffCommand, "compute canonical diff").stdout,
            StandardCharsets.UTF_8,
        ).withLfLineEndings()
        if (currentDiff.isBlank()) {
            throw GradleException("MNN vendor overlay patch is not applied.")
        }
        if (currentDiff != patchText) {
            val reverseCheck = gitResult(
                "apply", "--reverse", "--check", "--whitespace=nowarn", patchFile.absolutePath,
            )
            val reason = if (reverseCheck.exitCode == 0) {
                "the overlay is present, but additional tracked drift exists"
            } else {
                "the overlay is partial or modified"
            }
            throw GradleException(
                "MNN vendor diff mismatch: $reason.\n" + status.trim().ifEmpty { "(clean status)" }
            )
        }
        requireGit(
            gitResult("apply", "--reverse", "--check", "--whitespace=nowarn", patchFile.absolutePath),
            "reverse-check required overlay",
        )
        requireGit(gitResult("diff", "--check", "HEAD", "--"), "check overlay whitespace")
        logger.lifecycle(
            "MCA MNN vendor verified at $expectedCommit with ${patchFiles.size} patched files " +
                "(SHA-256 $actualPatchSha)."
        )
    }
}

val verifyMcaMnnRuntimeStamp = tasks.register("verifyMcaMnnRuntimeStamp") {
    group = "verification"
    description = "Fails when packaged MNN runtime libraries were built from a stale vendor overlay."
    dependsOn(verifyMcaMnnVendor)

    doLast {
        val manifestFile = mcaMnnVendorManifest.orNull
            ?.takeIf { it.isNotBlank() }
            ?.let(::file)
            ?: rootProject.file("vendor/mnn/mnn-vendor.properties")
        val vendor = Properties().apply { manifestFile.inputStream().use(::load) }
        val expectedPatchSha = vendor.getProperty("patchSha256")?.trim()?.lowercase()
            ?: throw GradleException("MNN vendor manifest is missing patchSha256: ${manifestFile.absolutePath}")
        val stampFile = mcaMnnRuntimeStamp
            ?: throw GradleException("MNN runtime build root is not configured or complete.")
        if (!stampFile.isFile) {
            throw GradleException(
                "MNN runtime provenance is missing: ${stampFile.absolutePath}. " +
                    "Run tools/build-mnn-runtime.ps1 before assembling the APK."
            )
        }
        val stamp = Properties().apply { stampFile.inputStream().use(::load) }
        val actualPatchSha = stamp.getProperty("vendorPatchSha256")?.trim()?.lowercase()
        if (actualPatchSha != expectedPatchSha) {
            throw GradleException(
                "MNN runtime is stale: built from patch ${actualPatchSha ?: "<missing>"}, " +
                    "current vendor patch is $expectedPatchSha. Run tools/build-mnn-runtime.ps1."
            )
        }
        if (stamp.getProperty("abi")?.trim() != "arm64-v8a") {
            throw GradleException("MNN runtime provenance does not describe arm64-v8a.")
        }
        mcaMnnRuntimeLibs.forEach { library ->
            val expectedHash = stamp.getProperty("lib.${library.name}.sha256")?.trim()?.lowercase()
                ?: throw GradleException("MNN runtime provenance is missing ${library.name} SHA-256.")
            val actualHash = sha256Hex(library.readBytes())
            if (actualHash != expectedHash) {
                throw GradleException(
                    "MNN runtime library changed after provenance was written: ${library.absolutePath}"
                )
            }
        }
        logger.lifecycle("MCA MNN runtime provenance verified for patch $expectedPatchSha")
    }
}

val mcaLlamaSourceRoot = rootProject.file("third_party/llama.cpp")
val mcaLlamaStqPatch = rootProject.file("vendor/llama/llama-stq1_0.patch")
// KleidiAI only provides packing/kernel paths for Q4_0, Q8_0 and F32.  Without this
// patch the CPU_KLEIDIAI buffer callbacks leave a KleidiAI traits pointer on K-quant
// tensors such as Q6_K, so an ordinary Q4_K_M GGUF can fail at graph compute time on
// arm64.  The patch keeps those tensors on the regular CPU path and reports the
// fallback as a warning instead of a failure.
val mcaLlamaKleidiaiPatch = rootProject.file("vendor/llama/llama-kleidiai-kquant-fallback.patch")
// Lets the Android build consume checked-in HTP IDL sources.
val mcaLlamaHexagonPrebuiltPatch = rootProject.file("vendor/llama/llama-hexagon-prebuilt.patch")
val mcaLlamaMobileMoePatch = rootProject.file("vendor/llama/llama-mobile-moe.patch")
// The Vulkan cooperative-matrix patch is gone: v1.1.1 probes glslc with
// test_shader_extension_support() and gates the cooperative-matrix shaders on
// GGML_VULKAN_COOPMAT_GLSLC_SUPPORT, which covers the NDK case natively.
val mcaLlamaPatches = listOf(
    mcaLlamaStqPatch,
    mcaLlamaKleidiaiPatch,
    mcaLlamaHexagonPrebuiltPatch,
    mcaLlamaMobileMoePatch,
)
val mcaLlamaManifest = rootProject.file("vendor/llama/llama-vendor.properties")
val mcaHtpBundle = file("prebuilt/hexagon")
val mcaQ4VerifySkels = providers.gradleProperty("mcaQ4VerifySkels").orNull == "true"
if (mcaQ4VerifySkels) {
    check(providers.gradleProperty("mcaQ4Lab").orNull == "true" &&
        mcaHexagonSdkRoot.isPresent && mcaWithLlamaCpp) {
        "Qwen4 grouped verification requires a diagnostic Hexagon lab build"
    }
}
val verifyMcaHtpBundle = tasks.register("verifyMcaHtpBundle") {
    group = "verification"
    description = "Checks the MCA Hexagon skeletons against the pinned llama.cpp host."
    inputs.dir(mcaHtpBundle)
    inputs.file(mcaLlamaManifest)
    inputs.property("verifyGroup", mcaQ4VerifySkels)
    doLast {
        val htp = Properties().apply { mcaHtpBundle.resolve("hexagon-prebuilt.properties").inputStream().use(::load) }
        val llama = Properties().apply { mcaLlamaManifest.inputStream().use(::load) }
        check(htp.getProperty("llamaBaseCommit") == llama.getProperty("baseCommit")) {
            "MCA HTP bundle and llama.cpp host use different source revisions."
        }
        val names = listOf(73, 75, 79, 81, 85).map { "libggml-htp-llm-v$it.so" }
        val abi = mcaHtpBundle.resolve("arm64-v8a")
        val verifyGroup = "0x48563504u"
        if (mcaQ4VerifySkels) {
            check(htp.getProperty("verifyGroupVersion") == verifyGroup &&
                htp.getProperty("verifyGroupPatchSha256") == llama.getProperty("mobileMoePatchSha256")) {
                "Rebuild the HTP group bundle from the pinned mobile MoE patch"
            }
        }
        check(abi.listFiles().orEmpty().filter { it.extension == "so" }.map { it.name }.sorted() == names) {
            "MCA HTP bundle has missing or unexpected libraries in $abi"
        }
        for (name in names) {
            val bytes = abi.resolve(name).readBytes()
            // ELF32 little-endian ET_DYN, EM_HEXAGON. Do not strip these as ARM libraries.
            check(bytes.size >= 52 && bytes.take(6) == listOf<Byte>(127, 69, 76, 70, 1, 1) &&
                bytes[16].toInt() == 3 && bytes[17].toInt() == 0 &&
                bytes[18] == 164.toByte() && bytes[19].toInt() == 0) { "Unexpected HTP ELF format for $name" }
            check(sha256Hex(bytes) == htp.getProperty(name)) { "MCA HTP checksum mismatch for $name" }
            if (mcaQ4VerifySkels) {
                check(String(bytes, Charsets.ISO_8859_1).contains("MCA_HTP_VERIFY_GROUP=$verifyGroup\u0000")) {
                    "Missing Qwen4 group protocol in $name"
                }
            }
        }
    }
}

val applyMcaLlamaPatches = tasks.register("applyMcaLlamaPatches") {
    group = "verification"
    description = "Applies the audited MCA patches to the pinned llama.cpp checkout."
    inputs.files(mcaLlamaPatches + mcaLlamaManifest)
    outputs.upToDateWhen { false }
    doLast {
        if (!mcaWithLlamaCpp) return@doLast
        if (!mcaLlamaSourceRoot.resolve("CMakeLists.txt").isFile) {
            throw GradleException("llama.cpp checkout is missing: ${mcaLlamaSourceRoot.absolutePath}")
        }
        val git = providers.gradleProperty("mcaGitExecutable")
            .orElse(providers.environmentVariable("MCA_GIT_EXECUTABLE"))
            .orElse("git")
            .get()
        fun gitResult(vararg arguments: String): McaCommandResult = runMcaCommand(
            listOf(git, "-C", mcaLlamaSourceRoot.absolutePath) + arguments
        )
        // The patches are rebased per upstream revision, so applying them to any other checkout
        // would either fail obscurely or, worse, apply with shifted context. Pin the base commit
        // the same way the tokenizers-cpp task does.
        if (!mcaLlamaManifest.isFile) {
            throw GradleException("llama.cpp provenance manifest is missing: ${mcaLlamaManifest.absolutePath}")
        }
        val llamaManifest = Properties().apply { mcaLlamaManifest.inputStream().use(::load) }
        val mobileMoePatch = mcaLlamaMobileMoePatch.readText().withLfLineEndings().toByteArray(StandardCharsets.UTF_8)
        check(sha256Hex(mobileMoePatch) == llamaManifest.getProperty("mobileMoePatchSha256")) {
            "MCA mobile MoE patch checksum does not match llama-vendor.properties."
        }
        val expectedLlamaBase = llamaManifest.getProperty("baseCommit")?.trim()?.lowercase()
            ?: throw GradleException("llama.cpp manifest is missing baseCommit.")
        val revision = gitResult("rev-parse", "HEAD")
        check(revision.exitCode == 0) { "Unable to read llama.cpp revision: ${revision.stderr.trim()}" }
        val llamaHead = String(revision.stdout, StandardCharsets.UTF_8)
            .trim().lowercase()
        if (llamaHead != expectedLlamaBase) {
            throw GradleException(
                "llama.cpp base commit mismatch. Expected $expectedLlamaBase, got $llamaHead."
            )
        }
        for (patchFile in mcaLlamaPatches) {
            if (!patchFile.isFile) {
                throw GradleException("llama.cpp patch is missing: ${patchFile.absolutePath}")
            }
            // The checkout is CRLF on Windows; the patches are stored with LF line endings.
            val applyOptions = arrayOf("--ignore-whitespace", "--whitespace=nowarn")
            val reverse = gitResult("apply", "--reverse", "--check", *applyOptions, patchFile.absolutePath)
            if (reverse.exitCode == 0) {
                logger.lifecycle("MCA llama.cpp patch already applied: ${patchFile.name}")
                continue
            }
            val forward = gitResult("apply", "--check", *applyOptions, patchFile.absolutePath)
            if (forward.exitCode != 0) {
                throw GradleException(
                    "llama.cpp patch ${patchFile.name} cannot be applied to the pinned checkout:\n" +
                        forward.stderr.trim().ifEmpty { "git apply check failed" }
                )
            }
            val applied = gitResult("apply", *applyOptions, patchFile.absolutePath)
            if (applied.exitCode != 0) {
                throw GradleException(
                    "Unable to apply llama.cpp patch ${patchFile.name} (exit ${applied.exitCode}): " +
                        applied.stderr.trim().ifEmpty { "no diagnostic output" }
                )
            }
            logger.lifecycle("Applied MCA llama.cpp patch from ${patchFile.name}")
        }
    }
}

val mcaTokenizersSourceRoot = rootProject.file("third_party/tokenizers-cpp")
val mcaTokenizersPatch = rootProject.file("third_party/patches/tokenizers-cpp-mca.patch")
val mcaTokenizersManifest = rootProject.file("vendor/tokenizers-cpp.properties")
val applyMcaTokenizersPatch = tasks.register("applyMcaTokenizersPatch") {
    group = "verification"
    description = "Applies the pinned MCA compatibility patch to tokenizers-cpp."
    inputs.files(mcaTokenizersPatch, mcaTokenizersManifest)
    outputs.upToDateWhen { false }

    doLast {
        if (!mcaTokenizersSourceRoot.resolve("CMakeLists.txt").isFile) {
            throw GradleException("tokenizers-cpp checkout is missing: ${mcaTokenizersSourceRoot.absolutePath}")
        }
        if (!mcaTokenizersPatch.isFile || !mcaTokenizersManifest.isFile) {
            throw GradleException("tokenizers-cpp patch or provenance manifest is missing.")
        }

        val manifest = Properties().apply { mcaTokenizersManifest.inputStream().use(::load) }
        val expectedBase = manifest.getProperty("baseCommit")?.trim()?.lowercase()
            ?: throw GradleException("tokenizers-cpp manifest is missing baseCommit.")
        val expectedPatchSha = manifest.getProperty("patchSha256")?.trim()?.lowercase()
            ?: throw GradleException("tokenizers-cpp manifest is missing patchSha256.")
        val actualPatchSha = sha256Hex(mcaTokenizersPatch.readBytes())
        if (actualPatchSha != expectedPatchSha) {
            throw GradleException("tokenizers-cpp patch SHA-256 mismatch: ${mcaTokenizersPatch.absolutePath}")
        }

        val git = providers.gradleProperty("mcaGitExecutable")
            .orElse(providers.environmentVariable("MCA_GIT_EXECUTABLE"))
            .orElse("git")
            .get()
        fun gitResult(vararg arguments: String): McaCommandResult = runMcaCommand(
            listOf(git, "-C", mcaTokenizersSourceRoot.absolutePath) + arguments
        )

        val head = String(gitResult("rev-parse", "HEAD").stdout, StandardCharsets.UTF_8)
            .trim().lowercase()
        if (head != expectedBase) {
            throw GradleException("tokenizers-cpp base commit mismatch. Expected $expectedBase, got $head.")
        }

        val patchPath = mcaTokenizersPatch.absolutePath
        val reverse = gitResult("apply", "--reverse", "--check", "--whitespace=nowarn", patchPath)
        if (reverse.exitCode == 0) {
            logger.lifecycle("MCA tokenizers-cpp patch already applied (SHA-256 $actualPatchSha).")
            return@doLast
        }
        val forward = gitResult("apply", "--check", "--whitespace=nowarn", patchPath)
        if (forward.exitCode != 0) {
            throw GradleException(
                "tokenizers-cpp patch cannot be applied to the pinned checkout:\n" +
                    forward.stderr.trim().ifEmpty { "git apply check failed" }
            )
        }
        val applied = gitResult("apply", "--whitespace=nowarn", patchPath)
        if (applied.exitCode != 0) {
            throw GradleException("Unable to apply tokenizers-cpp patch: ${applied.stderr.trim()}")
        }
        logger.lifecycle("Applied MCA tokenizers-cpp patch (SHA-256 $actualPatchSha).")
    }
}

android {
    namespace = "com.muyuchat.core.nativebridge"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()

        ndk {
            abiFilters += mcaAbiFilters
        }

        externalNativeBuild {
            cmake {
                val cmakeArgs = mutableListOf(
                    "-DANDROID_STL=c++_shared",
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DCMAKE_MESSAGE_LOG_LEVEL=STATUS",
                    "-DBUILD_SHARED_LIBS=ON",
                    "-DLLAMA_BUILD_APP=OFF",
                    "-DLLAMA_BUILD_COMMON=ON",
                    "-DLLAMA_OPENSSL=OFF",
                    "-DGGML_NATIVE=OFF",
                    "-DGGML_BACKEND_DL=ON",
                    "-DGGML_CPU_ALL_VARIANTS=ON",
                    "-DMCA_WITH_LLAMA_OPENCL=ON",
                    "-DGGML_LLAMAFILE=OFF",
                    "-DMCA_WITH_LLAMA_CPP=${if (mcaWithLlamaCpp) "ON" else "OFF"}",
                    "-DMCA_WITH_MNN_DIFFUSION=${if (mcaWithMnnDiffusion) "ON" else "OFF"}",
                    "-DMCA_QNN_TYPED_BINDINGS_REQUIRED=${if (mcaQnnTypedBindingsRequired) "ON" else "OFF"}"
                )
                mcaMnnSourceRoot?.absolutePath?.let {
                    cmakeArgs += "-DMCA_MNN_SOURCE_ROOT=$it"
                }
                mcaMnnRuntimeRoot?.absolutePath?.let {
                    cmakeArgs += "-DMCA_MNN_ANDROID_BUILD_ROOT=$it"
                }
                mcaQnnSdkRootForCMake?.absolutePath?.let {
                    cmakeArgs += "-DMCA_QNN_SDK_ROOT=$it"
                }
                if (mcaHexagonSdkRoot.isPresent) {
                    val hexagonRoot = rootProject.file(mcaHexagonSdkRoot.get())
                    if (!hexagonRoot.isDirectory) {
                        throw GradleException(
                            "mcaHexagonSdkRoot is not a directory: ${hexagonRoot.absolutePath}"
                        )
                    }
                    cmakeArgs += "-DMCA_WITH_LLAMA_HEXAGON=ON"
                    val q4Lab = providers.gradleProperty("mcaQ4Lab").orNull == "true"
                    if (q4Lab) {
                        val tasks = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
                        check(providers.gradleProperty("mcaTestBuildType").orNull == "diagnostic" &&
                            tasks.any { "Diagnostic" in it } &&
                            tasks.all { "Diagnostic" in it || it == "verifyMcaHtpBundle" }) {
                            "Q4 lab requires a diagnostic-only instrumentation build"
                        }
                        cmakeArgs += "-DMCA_Q4_LAB=ON"
                        cmakeArgs += "-DMCA_Q4_VERIFY_SKELS=${if (mcaQ4VerifySkels) "ON" else "OFF"}"
                        val pipeline = providers.gradleProperty("mcaQ4ProjectionPipeline").orNull == "true"
                        cmakeArgs += "-DMCA_Q4_PROJECTION_PIPELINE=${if (pipeline) "ON" else "OFF"}"
                    } else {
                        cmakeArgs += "-DMCA_Q4_LAB=OFF"
                    }
                    cmakeArgs += "-DMCA_HEXAGON_SDK_ROOT=${hexagonRoot.absolutePath}"
                } else {
                    cmakeArgs += "-DMCA_WITH_LLAMA_HEXAGON=OFF"
                }
                if (mcaWithLlamaCpp) {
                    // Compile the optional W01 DFlash2 reader in every MCA
                    // llama build. A draft GGUF must opt in with its own
                    // validated metadata before the path can execute.
                    cmakeArgs += "-DMCA_DRAFT_WIDE=ON"
                }
                arguments += cmakeArgs
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    sourceSets {
        getByName("main") {
            if (mcaWithLlamaCpp && mcaHexagonSdkRoot.isPresent) {
                jniLibs.srcDir("prebuilt/hexagon")
            }
            jniLibs.srcDir(mcaMnnGeneratedJniLibs)
            jniLibs.srcDir(mcaQnnGeneratedJniLibs)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Product builds require both the typed QNN SDK and the exact pinned MNN overlay.
// QNN graph bindings are strict by default for every APK build: a silently
// packaged JNI stub fails only after a user selects QNN image generation. An
// isolated Debug experiment may explicitly opt out; release builds cannot.
tasks.configureEach {
    val lowerName = name.lowercase()
    val isProductNativeBuildTask =
        lowerName == "prebuild" ||
            lowerName.startsWith("predebugbuild") ||
            lowerName.startsWith("prereleasebuild") ||
            lowerName.startsWith("externalnativebuild") ||
            lowerName.startsWith("configurecmake") ||
            lowerName.startsWith("buildcmake")
    val isReleaseProductBuild = "release" in lowerName && !mcaDebugOnlyInvocation
    if (isProductNativeBuildTask) {
        dependsOn(applyMcaLlamaPatches)
        if (mcaQ4VerifySkels) dependsOn(verifyMcaHtpBundle)
        dependsOn(applyMcaTokenizersPatch)
        if (isReleaseProductBuild && !mcaMnnDebugRuntimeExperiment) {
            dependsOn(verifyMcaQnnSdkHeaders)
            dependsOn(verifyMcaMnnVendor)
        } else if (mcaQnnTypedBindingsRequired == true) {
            dependsOn(verifyMcaQnnSdkHeaders)
            if (mcaMnnVendorRequired != false) {
                dependsOn(verifyMcaMnnVendor)
            }
        } else if (mcaMnnVendorRequired == true) {
            dependsOn(verifyMcaMnnVendor)
        }
    }
}

// Always synchronize the generated MNN directory.  If a configuration starts
// while the external runtime is incomplete, leaving this task unregistered
// allows libraries from an older experiment to remain in generated/ and be
// silently packaged into a new APK.  Clear the directory first, then copy one
// verified coherent runtime set atomically from the selected build root.
val prepareMcaMnnJniLibs = tasks.register("prepareMcaMnnJniLibs") {
    inputs.property("mcaMnnRuntimeLayout", mcaMnnRuntimeSelection?.layout ?: "none")
    inputs.files(mcaMnnRuntimeLibs)
    outputs.dir(mcaMnnGeneratedJniLibs)
    if (mcaMnnRuntimeSelection != null) {
        dependsOn(verifyMcaMnnRuntimeStamp)
    }
    doLast {
        val outputRoot = mcaMnnGeneratedJniLibs.get().asFile
        delete(outputRoot)
        if (mcaMnnRuntimeLibs.isNotEmpty()) {
            copy {
                from(mcaMnnRuntimeLibs)
                into(outputRoot.resolve("arm64-v8a"))
            }
        }
    }
}
tasks.named("preBuild") {
    dependsOn(prepareMcaMnnJniLibs)
    if (mcaWithLlamaCpp && mcaHexagonSdkRoot.isPresent) dependsOn(verifyMcaHtpBundle)
}

// Always synchronize this generated directory, including when no external QNN
// runtime is requested. Without an always-present task, a previous
// `mcaQnnRuntimeOverrideGenieX=true` validation build leaves its System/HTP
// libraries behind and a following standard build attempts to merge those
// stale libraries with GenieX's copies.
val prepareMcaQnnJniLibs = tasks.register("prepareMcaQnnJniLibs") {
    inputs.property("mcaQnnRuntimeOverrideGenieX", mcaQnnRuntimeOverrideGenieX)
    inputs.files(mcaQnnRuntimeLibs)
    outputs.dir(mcaQnnGeneratedJniLibs)
    doLast {
        val outputRoot = mcaQnnGeneratedJniLibs.get().asFile
        delete(outputRoot)
        if (mcaQnnRuntimeLibs.isNotEmpty()) {
            copy {
                from(mcaQnnRuntimeLibs)
                into(outputRoot.resolve("arm64-v8a"))
            }
        }
    }
}
tasks.named("preBuild") {
    dependsOn(prepareMcaQnnJniLibs)
}

