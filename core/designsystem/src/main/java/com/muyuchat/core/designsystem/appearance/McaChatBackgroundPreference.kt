package com.muyuchat.core.designsystem.appearance

import androidx.compose.runtime.Immutable

// 阅读/外观类共享偏好的纯数据契约（A2）：
// ChatBackgroundPreferences 的原始实现位于 feature:chat，A2 之后设置页在共享模块，
// app 层需要同时看到页面与聊天画布渲染器，因此类型落在设计系统。
// 这里只放数据形状与默认值，不引入任何持久化或 Android 实现。

/** 一段聊天画布背景偏好；URI 由宿主复制到应用私有目录。 */
@Immutable
data class McaChatBackgroundState(
    val imageUri: String? = null,
    val scrimAlpha: Float = 0.22f,
    val blurRadius: Float = 0f,
    val scaleMode: McaChatBackgroundScaleMode = McaChatBackgroundScaleMode.CROP
)

/** 图片填充方式：裁剪/完整显示/居中。 */
enum class McaChatBackgroundScaleMode { CROP, FIT, CENTER }

/** 背景偏好的作用范围：全局 / 当前角色 / 当前会话。 */
enum class McaChatBackgroundScope { GLOBAL, ASSISTANT, SESSION }
