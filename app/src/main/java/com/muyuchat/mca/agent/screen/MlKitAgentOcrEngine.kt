package com.muyuchat.mca.agent.screen

import android.graphics.BitmapFactory
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 用 ML Kit 的**中文**离线模型做 OCR 兜底。
 *
 * ## 为什么是中文模型
 *
 * 这个产品的界面与内容以中文为主。ML Kit 的 latin 模型读不出汉字；中文模型同时覆盖汉字与
 * 拉丁字母，所以只装一个就够，而且体积只付一份。
 *
 * ## 为什么是 bundled 变体
 *
 * `com.google.mlkit:text-recognition-chinese` 把模型随 APK 分发（首次使用不需要联网下载）。
 * 另一条路是 Play Services 变体（首次识别时下载模型），与本项目的「离线、可判定」原则冲突：
 * 用户在没有网络或没有 GMS 的设备上会得到一个**看起来装了、实际不可用**的兜底。
 *
 * ## 失败一律降级为空列表
 *
 * 读屏的兜底路径不允许因为 OCR 失败而整体失败：解码失败、模型未就绪、推理 OOM 都返回空列表
 * 并记一条日志。**取消例外**——取消要继续向上抛，否则协程取消会被吞成「没认出字」。
 */
internal class MlKitAgentOcrEngine : AgentOcrEngine {

    override val available: Boolean = true

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    override suspend fun recognize(pngBytes: ByteArray): List<String> {
        if (pngBytes.isEmpty()) return emptyList()
        val bitmap = try {
            BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Log.w(TAG, "decode failed: " + failure.javaClass.simpleName)
            null
        } ?: return emptyList()
        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = recognizer.process(image).awaitResult()
            flattenOcrBlocks(result.textBlocks.map { block -> block.lines.map { it.text } })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Log.w(TAG, "recognize failed: " + failure.javaClass.simpleName)
            emptyList()
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    private companion object {
        const val TAG = "MCA-OCR"
    }
}

/**
 * 把「块 → 行」的二维文本压平成按阅读顺序排列的行列表。
 *
 * 单独抽出来是为了能在 JVM 单测里验证（ML Kit 的类型进不了普通单测）。空行与纯空白行会被丢弃 ——
 * 它们对模型没有信息量，只会白占 token。
 */
internal fun flattenOcrBlocks(blocks: List<List<String>>): List<String> =
    blocks.asSequence()
        .flatten()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()

/**
 * 把 Play Services 的 [Task] 桥接成 suspend。
 *
 * 项目里没有 `kotlinx-coroutines-play-services`，为了一个 `await()` 引入整包依赖不值当；
 * 这里的实现同时处理三件事：成功、失败、以及**协程取消时取消底层任务**。
 */
private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { value -> if (cont.isActive) cont.resume(value) }
    addOnFailureListener { failure -> if (cont.isActive) cont.resumeWithException(failure) }
}
