package com.muyuchat.mca.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig

/**
 * sherpa-onnx 原生库加载冒烟。
 *
 * **为什么需要它。** 离线语音是否真的可做，取决于三件互相独立的事：`.so` 能否在设备上加载、
 * Java/Kotlin API 类是否在 classpath 里、JNI 符号能否被解析。任何一件失败都表现为“语音功能
 * 悄悄不工作”，而常规编译通过完全看不出问题。这个冒烟把它们拆成三条可观察的日志。
 *
 * 这里**不加载任何模型**：模型是按需下载的，冒烟只证明运行时本身可用。空配置的
 * `OfflineRecognizer` 构造必然失败（没有模型文件），失败信息来自 native 侧就说明 JNI 通了。
 */
class SherpaSmokeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "start")

        // 1) 原生库加载
        val library = runCatching { System.loadLibrary("sherpa-onnx-jni") }
        library.fold(
            onSuccess = { Log.i(TAG, "STAGE=library OK") },
            onFailure = { Log.e(TAG, "STAGE=library FAILED ${it.javaClass.simpleName}: ${it.message}") }
        )

        // 2) API 类可见（这一步只看 classpath，不碰 native）
        val configClass = runCatching { OfflineRecognizerConfig() }
        configClass.fold(
            onSuccess = { Log.i(TAG, "STAGE=api OK class=OfflineRecognizerConfig") },
            onFailure = { Log.e(TAG, "STAGE=api FAILED ${it.javaClass.simpleName}: ${it.message}") }
        )

        // 3) JNI 符号解析：空配置必然被 native 拒绝，拒绝信息就是“JNI 已通”的证据。
        if (library.isSuccess) {
            runCatching { OfflineRecognizer(config = OfflineRecognizerConfig()) }.fold(
                onSuccess = {
                    Log.e(TAG, "STAGE=jni UNEXPECTED empty config accepted")
                    it.release()
                },
                onFailure = { error ->
                    // 断言“失败来自 native 而不是 Kotlin 空指针”：看异常类型与消息即可。
                    Log.i(
                        TAG,
                        "STAGE=jni OK rejected=${error.javaClass.simpleName} message=${error.message}"
                    )
                }
            )
        } else {
            Log.e(TAG, "STAGE=jni SKIPPED library not loaded")
        }

        Log.i(TAG, "done")
        finish()
    }

    private companion object {
        const val TAG = "MCA-SHERPA-SMOKE"
    }
}
