package com.muyuchat.feature.chat

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 聊天输入区「按住说话」字幕卡片的离线渲染契约。
 *
 * ## 补的是哪个证据缺口
 *
 * 真机验证设备 98a37aa7 不在 adb 上，所以「partial 真的显示在输入区」「未安装流式模型时的提示
 * 真的出现」「提示被 partial 顶掉」这几件事此前只有 `ChatVoiceInputControl` 里的一段赋值代码，
 * 没有任何离线证据。这里用 Robolectric + Compose 在 JVM 上渲染**生产控件实际调用的**
 * [ChatVoiceLiveCaption]（`ChatVoiceInputButton` 传入的就是它，不是测试侧的复制品），
 * 然后读 `onNodeWithText` 看到的真实语义树。
 *
 * `ChatVoiceLiveCaption` 是纯渲染：会话状态、partial、宿主提示都由参数传入，不需要识别器、
 * 麦克风权限或 Android 服务，因此不依赖设备，也不依赖按住手势的时序。手势/会话状态机那一层
 * 的证据在 `ChatVoiceInputStateTest`（纯 JVM）与 `ChatVoiceInputButtonUiTest`（真实控件 +
 * 假端口）里。
 *
 * ## 钉住的五条
 *
 * 1. 按住说话中 + partial 非空 → 语义树里出现那段 words；
 * 2. partial 为空 → 回落「正在听…」，不能出现空白 Text（空行/空标签）；
 * 3. 宿主 `onHint` 给出「未安装流式模型…」→ 那句提示出现在语义树里；
 * 4. 提示为空串 → 不渲染提示，也不会留下空标签；
 * 5. partial 到达后提示被替换：一个槽位只显示一句，两者不同时出现。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "zh-rCN-w411dp-h891dp-420dpi")
public class ChatVoiceLiveCaptionUiTest {

    @get:Rule
    public val composeRule: ComposeContentTestRule = createComposeRule()

    @Before
    public fun freezeSystemAnimations() {
        // 与 :feature:settings 的 UI/golden 测试同一做法：字幕卡片本身没有动画，但宿主主题与
        // 按下反馈带 Compose 动画；把平台动画尺度归零可避免语义树在动画中途被读到。
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
    }

    @Test
    public fun `按住说话中 partial 文本出现在输入区语义树`() {
        setCaption(listening = true, partialText = PARTIAL, hintText = "")

        composeRule.onNodeWithText(PARTIAL).assertExists()
        // 第二条「上滑取消」是会话仍在录音的标志，与 partial 同屏出现。
        composeRule.onNodeWithText(CANCEL_LABEL).assertExists()
        assertEquals("不能出现空白文本节点", 0, blankTextNodeCount())
        dumpVisibleTree("partial", PARTIAL)
    }

    @Test
    public fun `partial 为空时回落正在听而不是空行`() {
        setCaption(listening = true, partialText = "", hintText = "")

        composeRule.onNodeWithText(LISTENING_LABEL).assertExists()
        composeRule.onNodeWithText(CANCEL_LABEL).assertExists()
        // 空占位的判据是「语义树里存在空串/纯空白 Text」；这里必须一个都没有。
        assertEquals("partial 为空时不能留下空标签", 0, blankTextNodeCount())
        composeRule.onNodeWithText(PARTIAL).assertDoesNotExist()
    }

    @Test
    public fun `宿主提示未安装流式模型时提示文本出现在输入区`() {
        setCaption(listening = true, partialText = "", hintText = STREAMING_HINT)

        composeRule.onNodeWithText(STREAMING_HINT).assertExists()
        // 提示占住唯一的文案槽位：「正在听…」被替换，不能两句话同时出现。
        composeRule.onNodeWithText(LISTENING_LABEL).assertDoesNotExist()
        assertEquals("提示本身不能是空白节点", 0, blankTextNodeCount())
        dumpVisibleTree("hint", STREAMING_HINT)
    }

    @Test
    public fun `提示为空串时不渲染任何提示元素`() {
        setCaption(listening = true, partialText = "", hintText = "")

        composeRule.onNodeWithText(STREAMING_HINT).assertDoesNotExist()
        // 没有提示时槽位由「正在听…」占住，不是空行。
        composeRule.onNodeWithText(LISTENING_LABEL).assertExists()
        assertEquals("空白提示不得渲染成空标签", 0, blankTextNodeCount())
    }

    @Test
    public fun `partial 到达后替换提示且两者不同时出现`() {
        val partial = mutableStateOf("")
        val hint = mutableStateOf(STREAMING_HINT)
        composeRule.setContent {
            McaTheme(darkTheme = false) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    ChatVoiceLiveCaption(
                        visible = true,
                        listening = true,
                        partialText = partial.value,
                        hintText = hint.value,
                        noticeLabel = null,
                        listeningLabel = LISTENING_LABEL,
                        cancelLabel = CANCEL_LABEL
                    )
                }
            }
        }

        // 一开始只有提示。
        composeRule.onNodeWithText(STREAMING_HINT).assertExists()
        composeRule.onNodeWithText(PARTIAL).assertDoesNotExist()

        // 识别器送来 partial；宿主提示仍在 state 里（生产代码也不会清它），但必须被 partial 顶掉。
        composeRule.runOnIdle { partial.value = PARTIAL }

        composeRule.onNodeWithText(PARTIAL).assertExists()
        composeRule.onNodeWithText(STREAMING_HINT).assertDoesNotExist()
        composeRule.onNodeWithText(LISTENING_LABEL).assertDoesNotExist()
        assertEquals("一个槽位只能有一句文案", 0, blankTextNodeCount())
    }

    @Test
    public fun `没有会话也没有错误提示时整张卡片不存在`() {
        setCaption(visible = false, listening = false, partialText = "", hintText = "")

        composeRule.onNodeWithText(LISTENING_LABEL).assertDoesNotExist()
        composeRule.onNodeWithText(CANCEL_LABEL).assertDoesNotExist()
        assertEquals(0, blankTextNodeCount())
    }

    @Test
    public fun `失败提示在会话结束后仍然显示且顶掉文案槽位`() {
        setCaption(
            visible = true,
            listening = false,
            partialText = PARTIAL,
            hintText = STREAMING_HINT,
            noticeLabel = NOTICE_LABEL
        )

        composeRule.onNodeWithText(NOTICE_LABEL).assertExists()
        // 会话已结束：没有「上滑取消」，也不显示 partial/hint。
        composeRule.onNodeWithText(CANCEL_LABEL).assertDoesNotExist()
        composeRule.onNodeWithText(PARTIAL).assertDoesNotExist()
        composeRule.onNodeWithText(STREAMING_HINT).assertDoesNotExist()
    }

    /** 渲染生产控件实际调用的那个函数，参数与 `ChatVoiceInputButton` 的调用点一一对应。 */
    private fun setCaption(
        visible: Boolean = true,
        listening: Boolean = true,
        partialText: String,
        hintText: String,
        noticeLabel: String? = null
    ) {
        composeRule.setContent {
            McaTheme(darkTheme = false) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    ChatVoiceLiveCaption(
                        visible = visible,
                        listening = listening,
                        partialText = partialText,
                        hintText = hintText,
                        noticeLabel = noticeLabel,
                        listeningLabel = LISTENING_LABEL,
                        cancelLabel = CANCEL_LABEL
                    )
                }
            }
        }
    }

    /**
     * 把实际渲染出的语义树打到测试 stdout。
     *
     * 断言只证明「某个文本存在/为空」；这段输出是给人看的原始证据：报告里引用的
     * 「实际看到的内容」就是这几行，不需要真机截图（真机 98a37aa7 不在 adb）。
     */
    private fun dumpVisibleTree(label: String, text: String) {
        // 字幕卡片在 Popup 窗口里，语义树因此有不止一个 root；onRoot() 会因“找到多个 root”失败。
        // 直接打印命中文本的节点：会带上它的祖先链与子树，正好是「卡片里实际有什么」的原始证据。
        println("[voice-caption:$label] " + composeRule.onNodeWithText(text).printToString())
    }

    /**
     * 语义树里「Text 为空串或纯空白」的节点数。
     *
     * [composeRule.onNodeWithText] 匹配不到空串，所以空占位必须用语义属性直接数，否则
     * 「留了一个空 Text」会与「根本没有 Text」看起来一样。
     */
    private fun blankTextNodeCount(): Int = composeRule.onAllNodes(
        SemanticsMatcher("has a blank text") { node ->
            node.config.getOrNull(SemanticsProperties.Text)
                ?.any { text -> text.text.isBlank() } == true
        }
    ).fetchSemanticsNodes().size

    private companion object {
        /** 与 `res/values/strings_chat_voice_input.xml` 的默认文案一致。 */
        const val LISTENING_LABEL: String = "正在听…"
        const val CANCEL_LABEL: String = "上滑取消"

        /** 宿主（`:app`）在未安装流式模型时经 `onHint` 传入的一句说明。 */
        const val STREAMING_HINT: String = "未安装流式模型，本次使用整段识别"

        /** 失败类提示，与 `voiceNoticeLabel` 的默认中文一致。 */
        const val NOTICE_LABEL: String = "这台设备没有可用的语音识别"

        /** 模拟识别器 partial 的一句话。 */
        const val PARTIAL: String = "今天天气不错"
    }
}
