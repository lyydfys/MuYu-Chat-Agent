package com.muyuchat.feature.chat
import org.junit.Assert.*
import org.junit.Test
import com.muyuchat.core.engine.contract.error.StableErrorCode
class UserGuidanceTest {
 @Test fun successIsNotError() { assertNull(userNotice("正在加载模型")); assertNull(userNotice("图片生成完成")) }
 @Test fun missingModel() { assertEquals(GuidanceAction.MODELS, userNotice("请先在模型管理的本地页导入并选择图像生成引擎。")?.action) }
 @Test fun badParameters() { assertEquals(GuidanceAction.EDIT, userNotice("图片采样器不可用")?.action); assertEquals(GuidanceAction.EDIT, userNotice("CFG 必须为 0-30 的有限数值")?.action) }
 @Test fun unknownFailureKeepsDetails() { assertEquals(GuidanceAction.DETAILS, userNotice("图片生成失败：native internal error")?.action); assertTrue(userNotice("worker decode 超时")!!.problem.contains("推理进程")) }
 @Test fun workerCrashSuggestingPossibleOomOrPackageCheckStaysLocalProcess() {
     assertEquals(
         GuidanceFailure.LOCAL_PROCESS,
         guidanceFailureOf("本地图像生成 worker 进程异常退出，本次请求未完成，可能是模型包不完整或可用内存不足。")
     )
 }
 @Test fun incompletePackage() { assertEquals(GuidanceAction.MODELS, userNotice("模型文件不完整")?.action) }
 @Test fun englishAdviceDoesNotHideModelFailure() {
     assertEquals(GuidanceAction.MODELS, userNotice("模型组件校验失败\n建议使用英文提示词重试：a cat")?.action)
     assertEquals(GuidanceAction.DETAILS, userNotice("图片生成失败：native internal error\n建议使用英文提示词重试：a cat")?.action)
 }
 @Test fun explicitPromptRequirementOffersEdit() {
     assertEquals(GuidanceAction.EDIT, userNotice("请使用英文提示词")?.action)
 }

 // 以下断言钉住修复后的判据：结论来自 StableErrorCode / wire 码，不来自文案语种。
 @Test fun sameCodeClassifiesBothLocalesIdentically() {
     val zh = userNotice("模型文件不完整", StableErrorCode.MDL_MISSING_REQUIRED_BINARY)
     val en = userNotice("A required binary is missing from the bundle", StableErrorCode.MDL_MISSING_REQUIRED_BINARY)
     assertEquals(GuidanceAction.MODELS, zh?.action)
     assertEquals(zh, en)
 }

 @Test fun codeOutranksLocalizedWording() {
     assertEquals(GuidanceAction.MODELS, userNotice("模型组件校验失败", StableErrorCode.MDL_CORRUPT_BUNDLE)?.action)
     assertEquals(GuidanceAction.EDIT, userNotice("模型组件校验失败", StableErrorCode.VAL_INVALID_INPUT)?.action)
 }

 @Test fun wireCodeInsideTextIsEnoughWithoutAnyChinese() {
     assertEquals(GuidanceAction.MODELS, userNotice("Generation failed (MDL_CORRUPT_BUNDLE)")?.action)
     assertEquals(GuidanceAction.DETAILS, userNotice("Generation failed (TIM_EXECUTION_TIMEOUT)")?.action)
     assertEquals(GuidanceAction.DETAILS, userNotice("Cloud request failed: HTTP 429")?.action)
 }

 @Test fun cancellationNeverShowsAFailureNotice() {
     assertNull(userNotice("REQUEST_CANCELLED", StableErrorCode.CNC_USER_CANCELLED))
     assertNull(userNotice("Stopped by the user: CNC_USER_CANCELLED"))
 }

 @Test fun classificationIsExposedWithoutTheCopy() {
     assertEquals(GuidanceFailure.MODEL_INTEGRITY, guidanceFailureOf("模型文件不完整"))
     assertEquals(GuidanceFailure.LOCAL_PROCESS, guidanceFailureOf("Stopped (TIM_LOAD_TIMEOUT)"))
     assertEquals(GuidanceFailure.GENERATION_SETTINGS, guidanceFailureOf("x", StableErrorCode.VAL_ILLEGAL_ARGUMENT))
     assertNull(guidanceFailureOf("正在加载模型"))
 }
}
