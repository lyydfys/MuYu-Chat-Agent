package com.muyuchat.mca

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.system.Os
import android.content.pm.PackageManager
import android.os.Build
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.modelstore.ModelStoreRepository
import java.io.File
import android.view.MotionEvent
import android.view.InputDevice
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import android.app.Application
import android.app.Activity
import android.os.Bundle
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.ReasoningMode
import com.muyuchat.core.modelstore.ModelManifest
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject

@RunWith(AndroidJUnit4::class)
class Qwen4MobileFrontendTest {
    private lateinit var act: MainActivity
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context get() = instrumentation.targetContext
    private val dir get() = File(context.filesDir,"q4-lab")
    private val fixture by lazy { args.getString("downloadFolder")?.let {
        Qwen4DownloadFixture(context, it, originalDraft, ::sha, ::log)
    } }
    private val download get() = fixture?.directory
    private val first get() = File(download ?: dir,"Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")
    private val second get() = File(download ?: dir,"Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf")
    private val primary get() = if (download == null) File(source, "primary.bin") else first
    private lateinit var vm: MainViewModel
    private val ui get() = vm.uiState.value
    private fun now() = SystemClock.elapsedRealtime()
    private fun log(s:String) {
        Log.i("McaUiMoE", s)
        instrumentation.sendStatus(0,android.os.Bundle().apply { putString("moe",s) })
    }
    private fun main(run:()->Unit) = instrumentation.runOnMainSync { run() }
    private fun await(ms:Long, stage:String, ok:()->Boolean) {
        val deadline=now()+ms
        while (!ok()) {
            if(now()>deadline) error("timeout "+stage+" "+brief())
            SystemClock.sleep(30)
        }
    }
    private fun brief()="busy="+ui.busy+" active="+ui.isGenerating+" tab="+ui.tab+" model="+(ui.loadedModelId!=null)+" backend="+ui.selectedChatBackend+" loadStage="+ui.modelLoadStage
    private fun findNode(tag:String): SemanticsNode? {
        fun walk(x:SemanticsNode):SemanticsNode? {
            if(x.config.getOrNull(SemanticsProperties.TestTag)==tag) return x
            for (child in x.children) walk(child)?.let { return it }
            return null
        }
        fun visit(v:View):SemanticsNode? {
            val getter=v.javaClass.methods.firstOrNull { it.name=="getSemanticsOwner" && it.parameterCount==0 }
            if(getter!=null) {
                val owner=getter.invoke(v) as SemanticsOwner
                return walk(owner.unmergedRootSemanticsNode) ?: walk(owner.rootSemanticsNode)
            }
            if(v is ViewGroup) for(i in 0 until v.childCount) visit(v.getChildAt(i))?.let { return it }
            return null
        }
        if(tag.startsWith("chat.html.")) {
            for (view in android.view.inspector.WindowInspector.getGlobalWindowViews().asReversed()) {
                if(view.isAttachedToWindow && view.isShown) visit(view)?.let{ return it }
            }
        }
        return visit(act.window.decorView)
    }
    private fun hasNode(tag:String):Boolean {
        var result=false
        main { result=findNode(tag)!=null }
        return result
    }
    private fun previewClick(tag:String) {
        await(9000,"preview tag $tag"){hasNode(tag)}
        main {
            val node=requireNotNull(findNode(tag))
            val click=requireNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)
            check(click())
        }
        log("UI_CLICK $tag")
    }

    private val shared get() = if (download != null) second else File(requireNotNull(context.getExternalFilesDir("models")),
        "qwen4-35b-a3b/Qwen4-35B-A3B-UD-IQ1_S-00002-of-00002.gguf")
    private val sharedSha = "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4"
    private val source get() = File(requireNotNull(context.getExternalFilesDir(null)), "q4exp1217")
    // Missing draftKind keeps the legacy DFlash2 path. Unknown values are rejected: never
    // silently fall back to DFlash2/Code v2 for a requested V3 or external RadixArk trial.
    private val p2Kind = "draft-dflash2-p2"
    private val tunedRadixKind = "draft-dflash2-radix-tuned"
    private val jointRadixKind = "draft-dflash2-radix-joint"
    private val fixedRadixKind = "draft-dflash2-radix-fixed"
    private val downloadedKinds = setOf("draft-dflash2-radix", jointRadixKind, fixedRadixKind) +
        Qwen4AlignmentFixture.drafts.keys
    private val q40 get() = Qwen4AlignmentFixture.drafts[draftKind]
    private val indexAsset get() = Qwen4AlignmentFixture.indexes[args.getString("tiles", "0")]
    private val indexedTiles get() = indexAsset != null
    private val fixedRadixDigest = "56969d5ddaf2ccaec066039eba914e35cd1f117f7cee2c63e0d996ae10334c50"
    private val jointRadixDigest = "1dcc88d27e01f5a2956b71133d0b8557bfcf9bdbb99d9ba56b83779b053a6c42"
    private val tunedRadixDigest = "a3eb23cc674be5fda04b73f7482dd79da154d5aabd2142c809f2023c297df482"
    private val p2Digest = "c0bdf44ced95cc7a6def516cae01365abe7e9c71238a4b08411da44c0606e59c"
    private val draftKind: String get() {
        val value = args.getString("draftKind")?.takeIf { it.isNotBlank() } ?: "draft-dflash2"
        require(value in setOf("draft-dflash2", "draft-dflash2-radix", tunedRadixKind,
            jointRadixKind, fixedRadixKind, p2Kind, "draft-mca-v3") || value in Qwen4AlignmentFixture.drafts) {
            "Unknown draftKind '$value'"
        }
        return value
    }
    private val v3DraftFile = "draft-v3.mca"
    private val v3DraftFormat get() = when (args.getString("candidateFeatures", "stream_mean")) {
        "stream_mean" -> "MCAPFX02"
        "attn_mix" -> {
            require(draftAssetName == "v4.bin") { "Mixed target features require a V4 candidate" }
            "MCAPFX03"
        }
        else -> error("Unrecognized independent draft feature source")
    }
    private val v3SpecType = "draft-mca-v3"
    private val draftFileArg get() = args.getString("draftFile")?.takeIf { it.isNotBlank() }
    private val draftAssetName get() = q40?.name ?: when (draftKind) {
        "draft-mca-v3" -> when (args.getString("candidateAsset", "candidate.bin")) {
            "candidate.bin" -> "candidate.bin"
            "v4.bin" -> "v4.bin"
            else -> error("Unexpected independent draft test asset")
        }
        p2Kind -> "draft-p2.bin"
        tunedRadixKind -> "draft-radix-tuned.bin"
        jointRadixKind -> "draft-radix-joint.bin"
        fixedRadixKind -> "draft-radix-fixed.bin"
        "draft-dflash2-radix" -> "draft-radix.bin"
        else -> if (draftSha == originalDraft) "draft.bin" else "candidate.bin"
    }
    // V3 deploys the host-provided candidate to a dedicated sibling of the target shard.
    // The legacy dflash2.gguf name/file is never reused for V3 weights.
    private val draftFileName get() = when (draftKind) {
        "draft-mca-v3" -> {
            require(draftFileArg == null || draftFileArg == v3DraftFile) {
                "draft-mca-v3 deploys to $v3DraftFile, not $draftFileArg"
            }
            v3DraftFile
        }
        else -> {
            require(draftFileArg == null || draftFileArg == "dflash2.gguf") {
                "draft-dflash2 keeps the legacy dflash2.gguf name"
            }
            "dflash2.gguf"
        }
    }
    private val draft get() = fixture?.candidate ?: File(dir, draftFileName)
    private val specType: String get() {
        val requested = args.getString("specType")?.takeIf { it.isNotBlank() }
        return if (draftKind == "draft-mca-v3") {
            require(requested == null || requested == v3SpecType) {
                "draft-mca-v3 uses spec_type=$v3SpecType, not $requested"
            }
            v3SpecType
        } else {
            require(requested == null || requested == "draft-dflash2") {
                "draft-dflash2 keeps spec_type=draft-dflash2"
            }
            "draft-dflash2"
        }
    }
    private val originalDraft = "bd4bf359b94162a51afc369074a8707f099ec5fbfb8876dc8f1eed5b2c71b8e2"
    // External RadixArk DFlash2 candidates are frozen by exact SHA-256 and byte length.
    // Q8_0 and Q4_K_M were converted from RadixArk/Qwen4-35B-A3B-Dflash2 in exp15.
    private val radixDrafts = mapOf(
        "e738c27675318a72ce83ff8d38b0bd73cc4c59fd3c7d331533b09c4a84827384" to 431123776L,
        "f0568050551638e5dc3191db7acbb537216715f2052f84c45bbb9710e5fec476" to 240356672L,
    )
    private val draftSha: String get() {
        val value = args.getString("draftSha")?.takeIf { it.isNotBlank() }
            ?: if (draftKind != "draft-dflash2") {
                throw IllegalArgumentException("$draftKind requires the host's frozen draftSha")
            } else originalDraft
        require(value.matches(Regex("[0-9a-f]{64}"))) { "draftSha must be 64 lowercase hex characters" }
        return value
    }
    private val draftSize: Long get() {
        val value = args.getString("draftBytes")?.takeIf { it.isNotBlank() }?.toLong()
            ?: if (draftKind != "draft-dflash2") {
                throw IllegalArgumentException("$draftKind requires the host's frozen draftBytes")
            } else 335442144L
        if (draftKind == "draft-mca-v3") {
            require(draftSha != originalDraft && value >= 32L) {
                "Independent draft must be a distinct $v3DraftFormat candidate"
            }
        } else if (q40 != null) {
            checkNotNull(q40).verify(value, draftSha)
        } else if (draftKind == p2Kind) {
            require(draftSha == p2Digest && value == 328626400L) { "Unexpected P2-MCA asset" }
        } else if (draftKind == tunedRadixKind) {
            require(draftSha == tunedRadixDigest && value == 431123776L) { "Unexpected RadixArk derivative" }
        } else if (draftKind == jointRadixKind) {
            require(draftSha == jointRadixDigest && value == 431123808L) { "Unexpected joint RadixArk draft" }
        } else if (draftKind == fixedRadixKind) {
            require(draftSha == fixedRadixDigest && value == 431123776L) { "Unexpected fixed-width RadixArk draft" }
        } else if (draftKind == "draft-dflash2-radix") {
            require(radixDrafts[draftSha] == value) {
                "RadixArk DFlash2 draft size does not match its known frozen SHA-256"
            }
        } else {
            require(when (draftSha) {
                originalDraft -> value == 335442144L
                "4f2bd3ea5f885dcc31ee710328ed816ccd76bccc3116a30a141d9e3cd613f1a6" -> value == 335442208L
                else -> value in 335443300L..335446240L
            }) { "legacy DFlash2 draft size does not match its known SHA-256" }
        }
        return value
    }
    private var draftFormat = ""
    private var draftHeaderHex = ""
    private var verifiedPrimarySha = ""
    private var verifiedSecondarySha = ""
    private val marker get() = File(first.path + ".q4lab")
    private val trace get() = File(first.path + ".q4lab.out")
    private val tiles get() = File(first.path + ".mca-hvxtiles")
    private val parked get() = File(dir, "tiles.bin")
    private val tilesSha = "eba19c4bc6a2f3634d557f6ff1130ae300d5b3d4ebd90d8631fd47af566fce6f"
    private val trial get() = requireNotNull(args.getString("trial")).also {
        require(it.matches(Regex("[a-zA-Z0-9_-]{1,40}")))
    }
    private val resultDir get() = File(dir, trial)
    private val repo = "local/McaQ4Lab"
    private val stamp = "q4lab-v1"
    private val primarySha = "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089"

    private fun sha(file: File): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { stream ->
            val buf = ByteArray(1024 * 1024)
            while (true) {
                val n = stream.read(buf)
                if (n == -1) break
                hash.update(buf, 0, n)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    private fun draftHeader(file: File): ByteArray {
        val header = ByteArray(32)
        file.inputStream().use { input ->
            var offset = 0
            while (offset < header.size) {
                val n = input.read(header, offset, header.size - offset)
                check(n > 0) { "short draft header: ${file.name}" }
                offset += n
            }
        }
        return header
    }

    // Independent drafts use five mean (02) or mixed (03) Qwen4 inputs.
    // 8-byte tag + <6i> rows, dim, emb, keySize, vocab, features (little endian),
    // followed by the sorted short-vocab IDs and FP32 tensors verified by SHA-256.
    private fun verifyDraftHeader(file: File, stage: String) {
        val header = draftHeader(file)
        draftHeaderHex = header.joinToString("") { "%02x".format(it) }
        if (draftKind == "draft-mca-v3") {
            val format = header.copyOfRange(0, 8).toString(Charsets.US_ASCII)
            require(format == v3DraftFormat) { "V3 draft header at $stage must be $v3DraftFormat, got '$format'" }
            val buffer = java.nio.ByteBuffer.wrap(header, 8, 24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val rows = buffer.int
            val dim = buffer.int
            val emb = buffer.int
            val keySize = buffer.int
            val vocab = buffer.int
            val features = buffer.int
            require(rows in 32..65536 && dim in 32..768 && emb in 8..512 && keySize in 8..256) {
                "V3 draft shape out of range rows=$rows dim=$dim emb=$emb key=$keySize"
            }
            require(vocab == 248320) { "V3 draft vocab $vocab does not match target vocab 248320" }
            require(features == 5 * 2048) {
                "V3 draft feature width $features is not a supported 2048-wide layer stack"
            }
            draftFormat = format
            log("DRAFT_HEADER stage=$stage format=$format rows=$rows dim=$dim emb=$emb key=$keySize vocab=$vocab features=$features")
        } else {
            require(header[0] == 'G'.code.toByte() && header[1] == 'G'.code.toByte() &&
                header[2] == 'U'.code.toByte() && header[3] == 'F'.code.toByte()) {
                "legacy DFlash2 draft at $stage is not GGUF"
            }
            draftFormat = "GGUF"
        }
    }

    private fun buildEvidence(): JSONObject {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        val testPkg = instrumentation.context.packageManager.getPackageInfo(instrumentation.context.packageName, 0)
        @Suppress("DEPRECATION")
        val signatures = context.packageManager.getPackageInfo(
            context.packageName, PackageManager.GET_SIGNATURES
        ).signatures.orEmpty()
        val signer = signatures.joinToString(",") { signature ->
            java.security.MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
        return JSONObject()
            .put("packageName", context.packageName)
            .put("versionName", pkg.versionName)
            .put("versionCode", if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else pkg.versionCode.toLong())
            .put("debuggable", (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            .put("apkPath", context.applicationInfo.sourceDir)
            .put("apkSha256", sha(File(context.applicationInfo.sourceDir)))
            .put("signerSha256", signer)
            .put("testPackageName", instrumentation.context.packageName)
            .put("testVersionName", testPkg.versionName)
            .put("testApkSha256", sha(File(instrumentation.context.applicationInfo.sourceDir)))
    }

    private fun deviceEvidence(): JSONObject {
        val abis = JSONArray()
        Build.SUPPORTED_ABIS.forEach { abis.put(it) }
        return JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
            .put("device", Build.DEVICE).put("androidRelease", Build.VERSION.RELEASE)
            .put("sdkInt", Build.VERSION.SDK_INT).put("abis", abis)
    }

    private fun attach(): ModelManifest {
        check(dir.isDirectory || dir.mkdir())
        check(dir.canonicalFile == File(context.filesDir.canonicalFile, "q4-lab"))
        val target = primary
        log("ATTACH ext=" + context.getExternalFilesDir(null) + " models=" + context.getExternalFilesDir("models") +
            " target=" + target.path + " targetLen=" + target.length() +
            " shared=" + shared.path + " sharedLen=" + shared.length())
        try {
            val st = android.system.Os.stat(target.path)
            log("STAT_PRIMARY size=" + st.st_size + " mode=" + Integer.toOctalString(st.st_mode) +
                " uid=" + st.st_uid + " gid=" + st.st_gid)
        } catch (e: Exception) {
            log("STAT_PRIMARY_ERR " + e)
        }
        try {
            target.inputStream().use { val first = it.read(); log("READ_PRIMARY firstByte=" + first) }
        } catch (e: Exception) {
            log("READ_PRIMARY_ERR " + e)
        }
        check(target.length() == 12922970208L) {
            "primary.bin length ${target.length()} != 12922970208 at ${target.path}"
        }
        check(shared.length() == 11520258240L) {
            "shared shard length ${shared.length()} != 11520258240 at ${shared.path}"
        }
        if (download != null) {
            check(draftKind in downloadedKinds && draftFileArg == null)
            check(listOf(first, second, draft).all { it.canonicalFile == it })
            check(!draft.exists() && !marker.exists() && !trace.exists())
            requireNotNull(fixture).verifyOriginal()
        } else for ((link, original) in listOf(first to target, second to shared)) {
            if (!link.exists()) Os.symlink(original.path, link.path)
            check(Os.readlink(link.path) == original.path && link.canRead())
        }
        // Hash the files the native loader really opens. This runs outside the timed interval
        // and is recorded as actual-asset evidence, not just the store's expected digest.
        verifiedPrimarySha = sha(target)
        verifiedSecondarySha = sha(shared)
        check(verifiedPrimarySha == primarySha) { "primary target shard sha256 mismatch: $verifiedPrimarySha" }
        check(verifiedSecondarySha == sharedSha) { "shared target shard sha256 mismatch: $verifiedSecondarySha" }
        log("ASSETS primarySha=$verifiedPrimarySha secondarySha=$verifiedSecondarySha")
        check(ui.loadedModelId == null && draft.canonicalFile == File((download ?: dir).canonicalFile, draft.name))
        val asset = File(source, draftAssetName)
        if (download != null || q40 != null || draftKind == tunedRadixKind || draftKind == jointRadixKind || draftKind == fixedRadixKind) {
            check(asset.canonicalFile == File(source.canonicalFile, draftAssetName))
            check(asset.isFile && asset.length() == draftSize && sha(asset) == draftSha)
            verifyDraftHeader(asset, "external")
        }
        if (draftKind == "draft-mca-v3") {
            // The self-trained V3 candidate is always verified from the host-provided asset,
            // even when the internal deployment already carries the same digest.
            check(asset.canonicalFile == File(source.canonicalFile, asset.name)) { "V3 candidate escapes q4exp1217" }
            check(asset.isFile && asset.length() == draftSize) {
                "V3 candidate length mismatch: ${asset.length()} != $draftSize"
            }
            val assetSha = sha(asset)
            check(assetSha == draftSha) { "V3 candidate sha256 mismatch: $assetSha" }
            verifyDraftHeader(asset, "external")
        }
        val store = ModelStoreRepository(context)
        if (download != null) {
            val model = store.listModels().single { File(it.path).canonicalFile == first.canonicalFile }
            check(model.sha256.equals(primarySha, true))
            log("EXISTING_DOWNLOAD registered=true preserved=true")
            return model
        }
        val previous = if (draft.exists()) sha(draft) else null
        if (previous != draftSha) {
            if (previous != null) {
                val announced = args.getString("previousDraft")
                val allowed = if (draftKind == "draft-mca-v3") previous == announced
                    else previous == originalDraft || previous == announced
                check(allowed) { "existing ${draft.name} differs from the requested draft; pass previousDraft to replace it" }
            }
            check(asset.length() == draftSize)
            val incoming = File(dir, "incoming.bin")
            check(incoming.createNewFile())
            try {
                asset.inputStream().use { src -> incoming.outputStream().use { dst -> src.copyTo(dst) } }
                check(sha(incoming) == draftSha)
                if (draftKind == "draft-mca-v3") verifyDraftHeader(incoming, "incoming")
                Os.rename(incoming.path, draft.path)
            } finally {
                if (incoming.exists()) check(incoming.delete())
            }
        }
        check(draft.length() == draftSize && sha(draft) == draftSha)
        verifyDraftHeader(draft, "internal")
        log("DRAFT kind=$draftKind sha=$draftSha bytes=$draftSize file=${draft.name} format=$draftFormat")
        // A removed download can retain a damaged record with the same digest.
        // Never claim another registration or physical copy for this trial.
        check(store.listModels().none { it.path != first.path &&
            File(it.path).canonicalFile == first.canonicalFile })
        val existing = store.listModels().singleOrNull { it.path == first.path }
        val model = existing ?: store.registerDownloadedModel(file = first, repoId = repo,
            revision = stamp, displayName = "Qwen4 HEXQ2K experiment")
        check(model.repoId == repo && model.revision == stamp && model.path == first.path)
        check(model.sha256.equals(primarySha, true))
        log("REGISTERED fresh=" + (existing == null))
        return model
    }

    private fun releaseBench() {
        check(download == null) { "A registered user download is never a removable experiment" }
        val store = ModelStoreRepository(context)
        val model = store.listModels().singleOrNull { it.path == first.path }
        require(ui.loadedModelId == null && !ui.busy && !ui.isGenerating)
        for (file in listOf(tiles, parked)) {
            if (!file.exists()) continue
            check(file.canonicalFile == File(dir.canonicalFile, file.name))
            check(sha(file) == tilesSha && file.delete())
        }
        if (model != null) {
            check(model.repoId == repo && model.revision == stamp && model.sha256.equals(primarySha, true))
            check(model.physicalCopies.all { it.path == first.path && it.visionProjectorPath == null })
        }
        if (second.exists()) {
            check(Os.readlink(second.path) == shared.path)
            check(second.delete())
        }
        if (model != null) {
            check(Os.readlink(first.path) == File(source, "primary.bin").path)
            vm.modelGenerationProfileStore.remove(ModelGenerationProfileKey.local(model.id))
            check(store.deleteModel(model.id))
        }
        if (first.exists()) {
            check(Os.readlink(first.path) == File(source, "primary.bin").path)
            check(first.delete())
        }
        check(shared.length() == 11520258240L && !first.exists())
        if (draft.exists()) {
            check(draft.canonicalFile == File(dir.canonicalFile, draft.name))
            if (draftKind == "draft-mca-v3") {
                // Only the internal deployment copy (draft-v3.mca) may be removed. The host
                // retains candidate.pt/candidate.mca, external q4exp1217/candidate.bin and any
                // q4-lab/candidate.mca: self-trained artifacts must survive test cleanup.
                val announced = args.getString("previousDraft")
                val asset = File(source, draftAssetName)
                val expected = args.getString("draftSha")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
                    ?: asset.takeIf { it.isFile }?.let { sha(it) }
                val digest = sha(draft)
                if (expected == null) {
                    log("DRAFT_V3_KEPT no digest available for ${draft.name}; refusing to delete")
                } else {
                    check(digest == expected || digest == announced) {
                        "refusing to remove unexpected V3 draft ${draft.name}: $digest"
                    }
                    log("DRAFT_V3_REMOVED bytes=${draft.length()} sha=$digest")
                    check(draft.delete())
                }
            } else if (q40 != null) {
                checkNotNull(q40).verify(draft.length(), sha(draft))
                check(draft.delete())
            } else if (draftKind == p2Kind) {
                check(sha(draft) == p2Digest && draft.delete())
            } else if (draftKind == tunedRadixKind) {
                check(sha(draft) == tunedRadixDigest && draft.delete())
            } else if (draftKind == jointRadixKind) {
                check(sha(draft) == jointRadixDigest && draft.delete())
            } else if (draftKind == fixedRadixKind) {
                check(sha(draft) == fixedRadixDigest && draft.delete())
            } else if (draftKind == "draft-dflash2-radix") {
                // Only remove the internal copy. Retain the external comparator.
                val announced = args.getString("previousDraft")
                val digest = sha(draft)
                check(digest == draftSha || digest == announced) {
                    "refusing to remove unexpected RadixArk draft ${draft.name}: $digest"
                }
                log("DRAFT_RADIX_REMOVED bytes=${draft.length()} sha=$digest")
                check(draft.delete())
            } else {
                check(sha(draft) in setOf(originalDraft, args.getString("previousDraft")) && draft.delete())
            }
        }
        for (name in listOf("candidate.mca", "candidate.pt")) {
            val kept = File(dir, name)
            if (kept.exists()) {
                check(kept.canonicalFile == File(dir.canonicalFile, name))
                log("PRESERVED $name bytes=${kept.length()}")
            }
        }
        if (draftKind == "draft-mca-v3") {
            val externalCandidate = File(source, "candidate.bin")
            if (externalCandidate.exists()) {
                log("PRESERVED external candidate.bin bytes=${externalCandidate.length()} sha256=${sha(externalCandidate)}")
            }
        }
        log("RELEASED")
    }

    private fun visibleMatch(content: String, final: Boolean): Boolean {
        val plain = content.lineSequence().map {
            it.trim()
                .replaceFirst(Regex("^(?:[-*]\\s+|[0-9]{1,3}[.)]\\s+)"), "")
                .replace("*", "")
                .replace("#", "")
        }
            .filter { it.length >= 2 && !it.startsWith("\u0060\u0060\u0060") }
        val probe = (if (final) plain.lastOrNull()?.takeLast(14) else plain.firstOrNull()?.take(8))
        fun visible(n: SemanticsNode): Boolean {
            val bounds = n.boundsInWindow
            if (bounds.width <= 0 || bounds.height <= 0) return false
            val tag = n.config.getOrNull(SemanticsProperties.TestTag)
            if (tag == "chat.editor") return false
            // A preview button cannot prove that text after the closing fence is visible.
            if (final && tag == "chat.html.open.0" &&
                content.substringAfterLast("</html>", "missing").trim().trim('`').isBlank()) return true
            val texts = n.config.getOrNull(SemanticsProperties.Text)
            if (!probe.isNullOrBlank() && texts?.any { it.text.contains(probe) } == true) return true
            return n.children.any { visible(it) }
        }
        fun visit(v: View): Boolean {
            val getter = v.javaClass.methods.firstOrNull { it.name == "getSemanticsOwner" && it.parameterCount == 0 }
            if (getter != null) return visible((getter.invoke(v) as SemanticsOwner).unmergedRootSemanticsNode)
            if (v is ViewGroup) for (i in 0 until v.childCount) if (visit(v.getChildAt(i))) return true
            return false
        }
        var found = false
        main { found = act.hasWindowFocus() && visit(act.window.decorView) }
        return found
    }
    private fun frame(index: Int) {
        check(hasNode("chat.html.surface"))
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(resultDir, "frame$index.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }
    private fun preview(content: String): JSONObject {
        previewClick("chat.html.open.0")
        try {
            await(12000,"preview surface") { hasNode("chat.html.surface") }
            for ((i, delay) in listOf(500L, 630L, 870L).withIndex()) {
                SystemClock.sleep(delay)
                frame(i)
            }
            previewClick("chat.html.source")
            await(8000,"source") { hasNode("chat.html.text") }
            var shown = ""
            main {
                shown = findNode("chat.html.text")?.config?.getOrNull(SemanticsProperties.Text)
                    ?.joinToString("") { it.text }.orEmpty()
            }
            check(shown.isNotBlank() && content.contains(shown))
            File(resultDir, "source.html").writeText(shown)
            previewClick("chat.html.preview")
            await(8000,"return to preview") { hasNode("chat.html.surface") || !hasNode("chat.html.dialog") }
            if (!hasNode("chat.html.dialog")) {
                log("DIALOG_DISMISSED reopening same answer")
                previewClick("chat.html.open.0")
            }
            await(12000,"restored preview surface") { hasNode("chat.html.surface") }
            previewClick("chat.html.restart")
            SystemClock.sleep(650)
            frame(3)
            SystemClock.sleep(970)
            frame(4)
            log("REPLAY_CAPTURED")
        } finally {
            if (hasNode("chat.html.close")) previewClick("chat.html.close")
        }
        val hashes = mutableListOf<String>()
        val frames = JSONArray()
        for (index in 0..4) {
            val file = File(resultDir, "frame$index.png")
            check(file.isFile && file.length() > 0) { "missing preview frame $index" }
            val digest = sha(file)
            hashes += digest
            frames.put(JSONObject().put("index", index).put("file", file.name)
                .put("bytes", file.length()).put("sha256", digest))
        }
        val reply = File(resultDir, "reply.txt")
        val sourceFile = File(resultDir, "source.html")
        check(reply.isFile && sourceFile.isFile)
        return JSONObject()
            .put("sourceCaptured", true)
            .put("sourceMatchesAnswer", true)
            .put("sourceFile", sourceFile.name).put("sourceSha256", sha(sourceFile))
            .put("replyFile", reply.name).put("replySha256", sha(reply))
            .put("frameCount", frames.length()).put("frames", frames)
            .put("distinctFrameCount", hashes.toSet().size)
            .put("replayCaptured", true)
    }

    private fun sendTouch():Long {
        var t=0L
        var screenX=0f
        var screenY=0f
        var down=0L
        main {
            val rect=requireNotNull(findNode("chat.send_fab")).boundsInWindow
            require(rect.width>0 && rect.height>0 && act.hasWindowFocus()) {"send not visible or window inactive"}
            screenX=rect.center.x
            screenY=rect.center.y
            down=SystemClock.uptimeMillis()
            t=SystemClock.elapsedRealtimeNanos()
            val event=MotionEvent.obtain(down,down,MotionEvent.ACTION_DOWN,screenX,screenY,0).apply {source=InputDevice.SOURCE_TOUCHSCREEN}
            try {check(act.dispatchTouchEvent(event)){"send touch down not consumed"}} finally { event.recycle() }
        }
        SystemClock.sleep(40)
        main {
            val event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),MotionEvent.ACTION_UP,screenX,screenY,0).apply {source=InputDevice.SOURCE_TOUCHSCREEN}
            try {check(act.dispatchTouchEvent(event)){"send touch release not consumed"}} finally { event.recycle() }
        }
        log("SENT t="+t+" utcMs="+System.currentTimeMillis()+" x="+screenX+" y="+screenY)
        return t
    }

    private fun nativeRead() = JSONObject(vm.runtimeAssembly.nativeStatsJson())
    private fun cleanTestPersona(id:String, fallback:String?, prompts:Set<String>) {
        val persona=ui.assistants.singleOrNull {it.id==id}?:return
        check(Regex("MCA-Q4-Lab-[0-9a-f]{8}").matches(persona.name) && persona.tag=="MoE" && persona.systemPrompt=="你是一个有帮助的助手。")
        val targets=ui.chatSessions.filter{it.assistantId==id}
        check(targets.all { c -> !c.pinned && !c.manualTitle && !c.mixedAssistantHistory && c.assistantSnapshot?.assistantId==id && c.messages.filter{it.role==Role.USER}.let{it.isEmpty() || (it.size==1 && it.single().content in prompts)} })
        val others=ui.chatSessions.filter{it.assistantId!=id}
        val desired=others.firstOrNull{it.id==fallback} ?: others.firstOrNull {it.id==ui.activeChatSessionId} ?: others.maxByOrNull {it.updatedAt}
        if(desired!=null && desired.id!=ui.activeChatSessionId){
            main {vm.selectChatSession(desired.id)}
            SystemClock.sleep(650)
        }
        if(ui.selectedAssistantId==id && desired==null) {
            main{vm.selectAssistant(AssistantRecord.DEFAULT_ID)}
            SystemClock.sleep(650)
        }
        check(ui.selectedAssistantId!=id && targets.none{it.id==ui.activeChatSessionId}){"No safe switch to previous chat"}
        for(c in targets){
            main {vm.deleteChatSession(c.id)}
            await(5000,"remove own session"){ui.chatSessions.none{it.id==c.id}}
            SystemClock.sleep(600)
            await(160000,"await session storage"){
                var waiting=true
                main{waiting=vm.rejectWhileConversationMutationInProgress()}
                if(waiting) SystemClock.sleep(650)
                !waiting
            }
            log("CHAT_SAVED removed="+ui.chatSessions.none{it.id==c.id})
        }
        check(ui.chatSessions.none{it.assistantId==id})
        main {vm.deleteAssistant(id)}
        SystemClock.sleep(650)
        check(ui.assistants.none{it.id==id}){"Persona cleanup refused "+ui.statusMessage?.take(110)}
        log("PERSONA_CLEAN targets="+targets.size+" switched="+(desired?.id==ui.activeChatSessionId))
    }

    private fun performTest() {
        val originalTab = ui.tab
        check(!ui.isGenerating && ui.input.isEmpty() && !ui.busy)
        if (args.getString("cleanup") == "1") { releaseBench(); return }
        val requestedBudget = args.getString("budget", "3072").toInt()
        val tileMode = args.getString("tiles", "0")
        require((tileMode in setOf("0", "1") || indexedTiles) && requestedBudget in 320..8192)
        if (indexedTiles) require(requestedBudget > 4096)
        if (requestedBudget > 4096 || q40 != null) {
            requireNotNull(q40).verify(draftSize, draftSha)
            require(tileMode != "1" && args.getString("production") != "1" && args.getString("trace") != "1")
            require(args.getString("hvx") == "5" && args.getString("cap") == "32")
            require(args.getString("width") in setOf("5", "7"))
            require(args.getString("features") in setOf("168", "184") &&
                args.getString("experts") in setOf("53", "55", "63"))
        }
        val model = attach()
        val run: () -> Unit = {
            val index = indexAsset
            if (index != null) {
                require(q40 != null && args.getString("production") != "1")
                Qwen4AlignmentFixture.withIndex(index, source, tiles, ::sha) { generateAndVerify(model, originalTab) }
            } else generateAndVerify(model, originalTab)
        }
        val downloaded = fixture ?: return run()
        downloaded.withLockedDraft(File(source, draftAssetName), draftKind, draftSize, draftSha, run)
    }

    private fun generateAndVerify(model: ModelManifest, originalTab: AppTab) {
        check(ui.selectedChatBackend == ChatBackend.LOCAL && !ui.agentModeEnabled &&
            !ui.webSearchOneShotEnabled && ui.webSearchTurnMode != WebSearchTurnMode.ON)
        check(ui.loadedModelId == null)
        check(resultDir.mkdir()) { "Trial already exists" }
        val cap = args.getString("cap","8").toInt()
        val mtp = args.getString("width","3").toInt()
        val tokenLimit = args.getString("limit","8192").toInt()
        val budget = args.getString("budget","3072").toInt()
        val recording = args.getString("trace") == "1"
        val nativeDefaults = args.getString("production") == "1"
        val speedProfile = args.getString("speedProfile") == "1"
        val pairedPrefix = args.getString("pairedPrefix") == "1"
        if (speedProfile || pairedPrefix) {
            require(nativeDefaults && budget == 3072 && mtp == 7 && specType == "draft-dflash2")
        }
        val features = args.getString("features", "0").toInt()
        val hvx = args.getString("hvx", "0").toInt()
        val experts = args.getString("experts", "0").toInt()
        val prepacked = args.getString("tiles") == "1"
        require(download == null || !prepacked)
        require(features in 0..255 && hvx in 0..5 && experts in 0..63)
        if (nativeDefaults) require(!recording && !prepacked && features == 0 && hvx == 0 && experts == 0)
        check(tiles.exists() == indexedTiles)
        require(cap in setOf(8,32) && mtp in 1..7)
        require(tokenLimit == 8192) { "Only full runs are supported. Assistant presets can override short limits." }
        check(!marker.exists() && !trace.exists())
        val prompt = "创建一个HTML，内容是SVG绘制一个鹈鹕骑自行车的2D动画。"
        val nCtx = 16384
        val workers = 6
        val kind = draftKind
        val spec = specType
        val requestId = java.util.UUID.randomUUID().toString()
        val assetName = draftAssetName
        val advanced = JSONObject()
            .put("n_gpu_layers",-1).put("n_batch",512).put("n_ubatch",32)
            .put("main_gpu",0).put("split_mode","none").put("n_cpu_moe",0)
            .put("n_threads_batch",workers).put("mmap",true).put("mlock",false)
            .put("perf",true).put("enable_thinking",false).put("moe_cache_mib",budget)
            .put("moe_cache_elastic", !speedProfile).put("spec_type",spec)
            .put("spec_draft_n_max",mtp).put("cache_reuse", if (pairedPrefix) 16 else 0)
        val params = GenerationParams(nCtx=nCtx, nPredict=tokenLimit, nThreads=workers,
            temperature=0.6f, topK=20, topP=0.9f, minP=0f, repeatPenalty=1.05f,
            frequencyPenalty=0f, seed=42, reasoningMode=ReasoningMode.OFF,
            systemPrompt="你是一个有帮助的助手。", advancedJson=advanced.toString())
        val old = GenerationPreferences.loadGenerationParams(context)
        val oldAuth = GenerationPreferences.loadRuntimeUserOverrideFields(context)
        val oldId = ui.activeChatSessionId
        val oldTools = ui.chatLocalToolsEnabled
        val enableTools = false
        val existingIds = ui.chatSessions.map { it.id }.toSet()
        val existingAssistants = ui.assistants.map { it.id }.toSet()
        val tempName = "MCA-Q4-Lab-" + java.util.UUID.randomUUID().toString().take(8)
        var newAssistant: String? = null
        val key = ModelGenerationProfileKey.local(model.id)
        val profiles = vm.modelGenerationProfileStore
        val previousProfile = if (profiles.contains(key)) profiles.load(key, old) else null
        var ownSession: String? = null
        var pressed = false
        var createdMarker = false
        var createdTrace = false
        try {
        try {
            if (prepacked) {
                check(parked.canonicalFile == File(dir.canonicalFile, parked.name))
                check(parked.length() == 2113933312L && sha(parked) == tilesSha)
                check(parked.renameTo(tiles))
            }
            if (!nativeDefaults) {
                check(marker.createNewFile())
                createdMarker = true
                marker.writeBytes(byteArrayOf(cap.toByte(), if (recording) 1 else 0, 5,
                    features.toByte(), hvx.toByte(), experts.toByte()))
                check(trace.createNewFile())
                createdTrace = true
            } else {
                log("DEFAULTS noMarker=true noTrace=true")
            }
            main {
                vm.selectTab(AppTab.CHAT)
                if(ui.chatLocalToolsEnabled!=enableTools) vm.setChatLocalToolsEnabled(enableTools)
                check(vm.saveAssistantProfile(id=null,name=tempName,avatar="",tag="MoE",systemPrompt="你是一个有帮助的助手。",defaultModelMode="follow_current",defaultModelId=null,
                    temperature=params.temperature,topP=params.topP,nPredict=tokenLimit,topK=params.topK,minP=params.minP,repeatPenalty=params.repeatPenalty,
                    presencePenalty=params.presencePenalty,frequencyPenalty=params.frequencyPenalty,stopWords=emptyList(),reasoningMode=ReasoningMode.OFF,
                    memoryEnabled=false,memorySummaryInterval=10,webSearchEnabled=false,fileContextEnabled=false))
                newAssistant=ui.assistants.single{it.id !in existingAssistants && it.name==tempName}.id
                check(ui.selectedAssistantId==newAssistant)
                vm.updateParams(params)
                vm.modelGenerationProfileStore.save(key,params)
                if(ui.models.none{it.id==model.id}) vm.refreshLocalModels()
            }
            log("NEW session="+(ui.activeChatSessionId !in existingIds)+" messages="+ui.messages.size+" userMessages="+ui.messages.count{it.role==Role.USER}+" modelVisible="+ui.models.any{it.id==model.id}+" physicalCopies="+model.physicalCopies.size)
            check(ui.activeChatSessionId!=null && ui.activeChatSessionId !in existingIds && ui.messages.none{it.role==Role.USER})
            ownSession=ui.activeChatSessionId
            await(180000,"model visible"){ ui.models.any{it.id==model.id} && !ui.busy && !ui.isGenerating }
            log("PRESET tools="+ui.chatLocalToolsEnabled+" nCtx="+ui.params.nCtx+" limit="+ui.params.nPredict+" cacheField="+("moe_cache_mib" in GenerationPreferences.loadRuntimeUserOverrideFields(context)))
            val loadStart=now()
            main { vm.loadModel(model) }
            SystemClock.sleep(700)
            var stage:String?=null
            await(420000,"load") {
                if(ui.modelLoadStage!=stage) { stage=ui.modelLoadStage;log("STAGE "+stage) }
                !ui.busy && (ui.loadedModelId==model.id || now()-loadStart>4000)
            }
            log("LOAD elapsed="+(now()-loadStart)+" "+brief())
            val loaded=nativeRead()
            val cfg=loaded.optJSONObject("effectiveConfig")
            check(ui.loadedModelId==model.id && ui.selectedChatBackend==ChatBackend.LOCAL && !ui.reloadRequired) {"Load failed: "+brief()}
            log("PARAMS actualCtx="+ui.params.nCtx+" actualLimit="+ui.params.nPredict+" temperature="+ui.params.temperature+" mode="+ui.params.reasoningMode+" cache="+cfg?.optInt("moe_cache_mib")+" specType="+cfg?.optString("spec_type")+" width="+cfg?.optInt("spec_draft_n_max"))
            check((cfg?.optInt("moe_cache_mib")==budget) && (loaded.optJSONObject("moeCache")?.optInt("layers")?:0)==40) {"Expert cache not active"}
            check(loaded.optInt("nCtx")==nCtx && ui.params.nPredict==tokenLimit && ui.params.reasoningMode==ReasoningMode.OFF && ui.params.temperature==params.temperature){"Unexpected sampling or output cap"}
            check(cfg?.optString("spec_type")==spec) {"Requested spec_type $spec was not applied: "+cfg?.optString("spec_type")}
            check(cfg?.optInt("spec_draft_n_max")==mtp) {"Requested width $mtp was not applied: "+cfg?.optInt("spec_draft_n_max")}
            check(loaded.optJSONObject("speculative")?.optBoolean("contextReady")==true) {"Speculative context not ready for $spec"}
            fixture?.verifyLoaded(draftSize)
            val effectiveSpecType = cfg?.optString("spec_type").orEmpty()
            val effectiveWidth = cfg?.optInt("spec_draft_n_max", -1) ?: -1
            await(75000,"editor"){
                if(!act.hasWindowFocus()) {
                    val root=instrumentation.uiAutomation.rootInActiveWindow
                    if(root?.packageName?.toString()==context.packageName && root.findAccessibilityNodeInfosByText("发现新版本").isNotEmpty()) {
                        var btn=root.findAccessibilityNodeInfosByText("稍后").singleOrNull{it.text?.toString()=="稍后"}
                        while(btn!=null && !btn.isClickable) btn=btn.parent
                        if(btn?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)==true) log("LATER")
                    }
                }
                hasNode("chat.editor") && act.hasWindowFocus()
            }
            check(ui.activeChatSessionId==ownSession && ui.messages.none{it.role==Role.USER} && ui.input.isEmpty() && !ui.isGenerating)
            main {
                val editor=requireNotNull(findNode("chat.editor"))
                val setText=requireNotNull(editor.config.getOrNull(SemanticsActions.SetText)?.action)
                check(setText(AnnotatedString(prompt))){"Text not accepted"}
            }
            await(12000,"prompt"){ui.input==prompt && hasNode("chat.send_fab")}
            SystemClock.sleep(500)

            check(!ui.chatLocalToolsEnabled && ui.params.seed == 42 && ui.activeChatSessionId == ownSession)
            val sequenceBefore = nativeRead().optLong("generationSequence", -1L)
            check(sequenceBefore >= 0) { "native generation sequence unavailable before send" }
            val start = sendTouch()
            pressed = true
            var stateMs = -1L
            var visibleMs = -1L
            var nextLog = 5000L
            var nextProbe = 0L
            fun reply() = ui.messages.lastOrNull { it.role == Role.ASSISTANT }
            while (true) {
                val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1000000
                val content = reply()?.content.orEmpty()
                check(ui.activeChatSessionId == ownSession)
                if (content.isNotBlank() && stateMs < 0) stateMs = elapsed
                if (content.isNotBlank() && visibleMs < 0 && elapsed >= nextProbe) {
                    nextProbe = elapsed + 200
                    if (visibleMatch(content,false)) visibleMs = (SystemClock.elapsedRealtimeNanos() - start) / 1000000
                }
                if (elapsed >= nextLog) {
                    log("PROGRESS ms=$elapsed n=" + ui.generationStats?.completionTokens +
                        " phase=" + ui.generationPhase + " visible=" + visibleMs)
                    nextLog += 20000
                }
                if (!ui.isGenerating && elapsed > 500 && ui.messages.any { it.role == Role.USER && it.content == prompt }) break
                check(elapsed < 1500000) { "Generation timeout" }
                SystemClock.sleep(25)
            }
            val uiEnd = (SystemClock.elapsedRealtimeNanos() - start) / 1000000
            var last = requireNotNull(reply())
            var content = last.content
            var revisions = 0
            var stable = 0
            val deadline = now() + 5000
            while (stable < 2 && now() < deadline) {
                val latch = java.util.concurrent.CountDownLatch(1)
                act.window.decorView.postOnAnimation { latch.countDown() }
                check(latch.await(3, java.util.concurrent.TimeUnit.SECONDS))
                // The terminal lifecycle flag and the accumulated text are published
                // separately. A late flush invalidates both frames, not the whole trial.
                val current = requireNotNull(reply())
                check(ui.activeChatSessionId == ownSession && ui.messages.count { it.role == Role.USER } == 1)
                last = current
                if (content != current.content) {
                    content = current.content
                    revisions++
                    stable = 0
                    continue
                }
                val metricsReady = current.generationMetrics?.let {
                    !it.completionTokensEstimated && (it.completionTokens ?: 0) > 0 &&
                        it.completionTokens == ui.stats.completionTokens
                } == true
                stable = if (metricsReady && !ui.isGenerating && visibleMatch(content,true) &&
                    reply()?.content == content) stable+1 else 0
            }
            val end = SystemClock.elapsedRealtimeNanos()
            val elapsedNs = end - start
            val elapsed = elapsedNs / 1e6
            val native = nativeRead()
            if (speedProfile || pairedPrefix) {
                val effective = native.getJSONObject("effectiveConfig")
                check(effective.getBoolean("moe_cache_elastic") == !speedProfile)
                check(effective.getInt("cache_reuse") == if (pairedPrefix) 16 else 0)
            }
            val n = native.getInt("completionTokens")
            val sequenceAfter = native.optLong("generationSequence", -1L)
            check(sequenceAfter > sequenceBefore) { "native request sequence did not advance ($sequenceBefore -> $sequenceAfter)" }
            val output = File(resultDir,"reply.txt")
            output.writeText(content)
            val metrics = last.generationMetrics
            val result = JSONObject().put("elapsedMs",elapsed).put("elapsedNs",elapsedNs).put("uiEndMs",uiEnd)
                .put("firstMs",stateMs).put("firstVisibleMs",visibleMs)
                .put("tokens",n).put("appTokens",ui.stats.completionTokens)
                .put("metricTokens",metrics?.completionTokens).put("metricEstimated",metrics?.completionTokensEstimated)
                .put("outputSha256",sha(output)).put("wallTps",1000.0*n/elapsed)
                .put("decodeTps",native.getDouble("decodeTps"))
                .put("inlineSvg",content.contains("<svg",true) && content.contains("</svg>",true))
                .put("htmlEnd",content.contains("</html>",true))
            val events = JSONObject().put("t0Ns",start).put("t1Ns",end).put("elapsedNs",elapsedNs)
                .put("stableFrames",stable).put("revisionsAfterStop", revisions)
                .put("generationSequenceBefore", sequenceBefore).put("generationSequenceAfter", sequenceAfter)
            val request = JSONObject().put("activity","MainActivity").put("backend","LOCAL")
                .put("requestId",requestId).put("draftKind",kind)
                .put("specType",spec).put("specDraftNMax",mtp).put("cap",cap).put("budget",budget)
                .put("prompt",prompt).put("systemPrompt",params.systemPrompt)
                .put("chatTemplateMode",params.chatTemplateMode).put("seed",params.seed)
                .put("nPredict",tokenLimit).put("stopWords",org.json.JSONArray())
                .put("tools",ui.chatLocalToolsEnabled).put("memory",false).put("webSearch",false)
                .put("fileContext",false).put("agent",ui.agentModeEnabled)
            val specInfo = JSONObject().put("draftKind",kind).put("specType",spec)
                .put("effectiveSpecType",effectiveSpecType).put("width",mtp).put("effectiveWidth",effectiveWidth)
                .put("cap",cap).put("budget",budget).put("limit",tokenLimit).put("nCtx",nCtx)
                .put("seed",params.seed ?: -1).put("temperature",params.temperature.toDouble())
                .put("topK",params.topK).put("topP",params.topP.toDouble()).put("minP",params.minP.toDouble())
                .put("repeatPenalty",params.repeatPenalty.toDouble())
                .put("frequencyPenalty",params.frequencyPenalty.toDouble())
                .put("mode",params.reasoningMode.name).put("systemPrompt",params.systemPrompt)
            val assets = JSONObject()
                .put("primary", JSONObject().put("asset","Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")
                    .put("path",primary.path).put("resolvedPath",first.path)
                    .put("bytes",primary.length()).put("sha256",verifiedPrimarySha))
                .put("secondary", JSONObject().put("asset","Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf")
                    .put("path",shared.path).put("resolvedPath",second.path)
                    .put("bytes",shared.length()).put("sha256",verifiedSecondarySha))
                .put("draft", JSONObject().put("kind",kind).put("asset",assetName)
                    .put("assetPath",File(source,assetName).path)
                    .put("internalName",draft.name).put("internalPath",draft.path)
                    .put("bytes",draftSize).put("sha256",draftSha).put("format",draftFormat)
                    .put("headerHex",draftHeaderHex))
            val build = buildEvidence()
            val device = deviceEvidence()
            val modelInfo = JSONObject().put("id",model.id).put("repoId",model.repoId)
                .put("revision",model.revision).put("sha256",model.sha256).put("path",model.path)
            val record = JSONObject().put("protocol","mca-q4-mobile-v1").put("trial",trial)
                .put("runId",java.util.UUID.randomUUID().toString())
                .put("requestId",requestId).put("draftKind",kind).put("specType",spec)
                .put("draftSha",draftSha).put("draftBytes",draftSize)
                .put("width",mtp).put("cap",cap).put("budget",budget).put("limit",tokenLimit)
                .put("trace",recording).put("request",request)
                .put("nativeDefaults",nativeDefaults)
                .put("speedProfile", speedProfile).put("pairedPrefix", pairedPrefix)
                .put("draftSha256",draftSha)
                .put("features",features).put("hvx",hvx).put("experts",experts)
                .put("tiles", args.getString("tiles", "0"))
                .put("tilesBytes", if (indexedTiles || prepacked) tiles.length() else 0L)
                .put("tilesAsset", when {
                    indexedTiles -> requireNotNull(indexAsset).name
                    prepacked -> parked.name
                    else -> ""
                })
                .put("tilesSha256",when {
                    indexedTiles -> requireNotNull(indexAsset).sha
                    prepacked -> tilesSha
                    else -> ""
                })
                .put("spec",specInfo).put("assets",assets).put("build",build).put("device",device)
                .put("model",modelInfo)
                .put("result",result).put("events",events).put("native",native)
                .put("before",loaded.optJSONObject("htpExecutionEvidence"))
            val runFile = File(resultDir,"run.json")
            // Written before assertions/preview so a failed trial still keeps its raw record.
            runFile.writeText(record.toString())
            log("RESULT " + result + " stable=" + stable + " prefill=" + native.optLong("prefillMs"))
            check(!ui.isGenerating && ui.messages.single { it.role == Role.USER }.content == prompt)
            check(n > 0 && n == ui.stats.completionTokens && n == metrics?.completionTokens &&
                metrics.completionTokensEstimated == false)
            check(native.getJSONObject("htpExecutionEvidence").getLong("batchesCompleted") > 0)
            check(native.getJSONObject("speculative").getBoolean("activeForRequest"))
            if (kind == "draft-mca-v3") {
                val speculative = native.getJSONObject("speculative")
                check(speculative.optLong("draftedTokens", 0L) > 0 && speculative.optLong("steps", 0L) > 0) {
                    "V3 draft was not exercised: $speculative"
                }
                check(speculative.optLong("acceptedTokens", 0L) > 0) { "No V3 draft token was accepted: $speculative" }
            }
            if (kind in downloadedKinds || kind == tunedRadixKind || kind == p2Kind) {
                val speculative = native.getJSONObject("speculative")
                check(speculative.optLong("draftedTokens", 0L) > 0 && speculative.optLong("steps", 0L) > 0) {
                    "DFlash2 draft $kind was not exercised: $speculative"
                }
            }
            check(native.getInt("maxNewTokens") == tokenLimit &&
                native.getString("generationStopReason") == "normal_finished")
            if (result.getBoolean("htmlEnd")) {
                val render = preview(content)
                record.put("render", render)
                record.put("review", JSONObject()
                    .put("method", "automated-instrumentation")
                    .put("reviewer", "Qwen4MobileFrontendTest")
                    .put("manualReviewRequired", true)
                    .put("checks", JSONObject()
                        .put("inlineSvg", result.getBoolean("inlineSvg"))
                        .put("htmlComplete", result.getBoolean("htmlEnd") && n < tokenLimit)
                        .put("normalFinished", native.getString("generationStopReason") == "normal_finished")
                        .put("stableTwoVisibleFrames", stable == 2 && visibleMs > 0)
                        .put("previewSourceMatchesAnswer", render.getBoolean("sourceMatchesAnswer"))
                        .put("previewFramesCaptured", render.getInt("frameCount"))
                        .put("previewDistinctFrames", render.getInt("distinctFrameCount"))
                        .put("previewReplayCaptured", render.getBoolean("replayCaptured"))
                        .put("pelicanRidesBike", JSONObject.NULL)
                        .put("wheelAndRiderMotion", JSONObject.NULL)))
                runFile.writeText(record.toString())
            }
            check(result.getBoolean("inlineSvg") && result.getBoolean("htmlEnd") &&
                stable == 2 && visibleMs > 0 && n < tokenLimit) { "Incomplete visible HTML/SVG" }
            if (args.getString("apiSmoke") == "1") {
                check(nativeDefaults || (createdMarker && createdTrace && !recording && !prepacked &&
                    hvx == 5 && features in setOf(168, 184) &&
                    (experts == 53 || (q40 != null && experts in setOf(55, 63))) &&
                    kind in downloadedKinds))
                val evidence = Qwen4LoopbackSmoke.checkLoadedModel(model.id, ::nativeRead)
                    .put("modelId", model.id)
                check(ui.loadedModelId == model.id && ui.activeChatSessionId == ownSession)
                if (pairedPrefix) evidence.put("cacheReuse", nativeRead().getJSONObject("cacheReuse"))
                val apiFile = File(resultDir, "api.json")
                apiFile.writeText(evidence.toString())
                record.put("api", evidence).put("apiSha256", sha(apiFile))
                runFile.writeText(record.toString())
                log("API_SMOKE $evidence")
            }
            if (q40 != null) {
                Qwen4AlignmentFixture.verifyDraft(kind, native)
                Qwen4AlignmentFixture.verifyExecution(native, indexedTiles, budget)
            }
            if (kind == jointRadixKind) {
                check(native.getJSONObject("decodeTiming").getBoolean("ioAdaptive"))
                check(native.getJSONObject("speculative").getLong("acceptedTokens") > 0)
            }
            if (kind == fixedRadixKind) {
                check(!native.getJSONObject("decodeTiming").getBoolean("ioAdaptive"))
                check(native.getJSONObject("speculative").getLong("acceptedTokens") > 0)
            }
        } finally {
            if(pressed && ui.isGenerating && ui.activeChatSessionId == ownSession)main{vm.stopGeneration()}
            await(45000,"stop"){!ui.isGenerating && !ui.busy}
            if(ui.loadedModelId==model.id) {
                main { vm.unloadModel(model) }
                await(50000,"unload"){ui.loadedModelId==null && !ui.busy}
            }
            if (prepacked && tiles.exists()) check(!parked.exists() && tiles.renameTo(parked))
            if(ui.loadedModelId==null && ui.selectedChatBackend==ChatBackend.LOCAL)main { vm.updateParams(old) }
            GenerationPreferences.persistRuntimeUserOverrideFields(context,oldAuth)
            GenerationPreferences.persistGenerationParams(context,old)
            val ownAssistant=newAssistant
            if(ownAssistant!=null && ownAssistant !in existingAssistants && ui.assistants.singleOrNull{it.id==ownAssistant}?.name==tempName) {
                cleanTestPersona(ownAssistant,oldId,setOf(prompt))
            }
            GenerationPreferences.persistRuntimeUserOverrideFields(context,oldAuth)
            GenerationPreferences.persistGenerationParams(context,old)
            log("CLEAN chats="+(ui.chatSessions.map{it.id}.toSet()==existingIds)+" assistants="+(ui.assistants.map{it.id}.toSet()==existingAssistants)+" active="+(ui.activeChatSessionId==oldId))
            main {
                if(ui.chatLocalToolsEnabled!=oldTools) vm.setChatLocalToolsEnabled(oldTools)
                vm.selectTab(originalTab)
            }
            SystemClock.sleep(600)
            log("RESTORED toolsRestored="+(ui.chatLocalToolsEnabled==oldTools)+" generating="+ui.isGenerating+" loaded="+(ui.loadedModelId!=null)+" limitsRestored="+(GenerationPreferences.loadRuntimeUserOverrideFields(context)==oldAuth))
        }
        } finally {
            if (previousProfile == null) profiles.remove(key) else profiles.save(key, previousProfile)
            check(profiles.contains(key) == (previousProfile != null))
            check(previousProfile == null || profiles.load(key, old) == previousProfile)
            log("PROFILE_RESTORED")
            fun collect(file: File, name: String) {
                val out = File(resultDir, name)
                val external = fixture
                if (external != null) external.collect(file, out)
                else check(!out.exists() && file.renameTo(out))
            }
            if (createdMarker) collect(marker, "flags.bin")
            if (createdTrace) collect(trace, "lab.bin")
        }
    }
    // Lead-operated device repair/evidence helper: create the external q4exp1217 directory as the
    // app process so the FUSE-owned asset tree is writable/stat-able by the untrusted_app domain.
    @Test fun prepareQ4LabDir() {
        org.junit.Assume.assumeTrue("Requires explicit Q4 experiment", args.getString("q4lab") == "1")
        val created = source.mkdirs()
        log("PREP source=" + source.path + " created=" + created + " exists=" + source.exists() +
            " isDir=" + source.isDirectory + " canWrite=" + source.canWrite())
    }

    @Test fun runPelicanRound() {
        org.junit.Assume.assumeTrue("Requires explicit Q4 experiment", args.getString("q4lab") == "1")
        check((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        val target=context.applicationContext as Application
        val current=java.util.concurrent.atomic.AtomicReference<MainActivity?>()
        val callbacks=object:Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a:Activity, state:Bundle?)=Unit
            override fun onActivityResumed(a:Activity) {if(a is MainActivity) current.set(a)}
            override fun onActivityStarted(a:Activity)=Unit
            override fun onActivityStopped(a:Activity)=Unit
            override fun onActivityPaused(a:Activity)=Unit
            override fun onActivitySaveInstanceState(a:Activity, state:Bundle)=Unit
            override fun onActivityDestroyed(a:Activity)=Unit
        }
        target.registerActivityLifecycleCallbacks(callbacks)
        try {
            log("STARTING")
            instrumentation.uiAutomation.executeShellCommand("am start -n com.muyuchat.mca/.MainActivity").use { d ->
                java.io.FileInputStream(d.fileDescriptor).use{it.readBytes()}
            }
            val until=now()+30000
            while(current.get()==null && now()<until) SystemClock.sleep(100L)
            act=requireNotNull(current.get()){"Did not see MainActivity resume"}
            log("RESUMED")
            val getter=MainActivity::class.java.getDeclaredMethod("getViewModel").apply {isAccessible=true}
            main { act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val bootDeadline=now()+90000L
            while(!::vm.isInitialized && now()<bootDeadline) {
                main {
                    runCatching { getter.invoke(act) as MainViewModel }.getOrNull()?.let { vm=it }
                }
                SystemClock.sleep(120)
            }
            check(::vm.isInitialized){"Startup did not publish a view model"}
            SystemClock.sleep(3000L)
            await(60000,"startup"){!ui.busy}
            performTest()
        } finally {
            target.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }
}
