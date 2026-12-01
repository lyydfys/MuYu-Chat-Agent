package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生图输入体检的纯函数合同。
 *
 * 这些分支对应真实用户可见的失败：文件被删（MISSING）、权限失效（NOT_READABLE）、0 字节
 * （EMPTY）、超大（TOO_LARGE）、损坏/不支持（UNSUPPORTED_FORMAT）、尺寸非法
 * （INVALID_DIMENSIONS）。提交前命中任意一项都必须给出可操作原因，而不是等 worker 打开文件时
 * 抛出 `image_assets/... open failed: ENOENT`。
 */
class ImageAssetPreflightTest {

    private val limits = ImageAssetPreflightLimits(maxBytes = 1_024L, maxSide = 1_920)

    @Test
    fun `missing file wins over every other check`() {
        val reason = classifyImageAssetProbe(
            probe(exists = false, canRead = false, sizeBytes = 0L, header = ByteArray(0)),
            limits,
        )
        assertEquals(ImageAssetPreflightReason.MISSING, reason)
        assertEquals(
            ImageAssetPreflightMessage(
                R.string.chat_image_input_role_preflight_missing,
                ImageInputRole.INPUT,
            ),
            imageAssetPreflightReasonMessage(reason),
        )
    }

    @Test
    fun `unreadable file is not reported as missing`() {
        val reason = classifyImageAssetProbe(probe(canRead = false), limits)
        assertEquals(ImageAssetPreflightReason.NOT_READABLE, reason)
        // 不可读必须是自己的资源，不能和 MISSING 共用一句「已丢失」。
        assertEquals(
            ImageAssetPreflightMessage(
                R.string.chat_image_input_role_preflight_not_readable,
                ImageInputRole.INPUT,
            ),
            imageAssetPreflightReasonMessage(reason),
        )
    }

    @Test
    fun `empty and oversized files are rejected before decoding`() {
        assertEquals(
            ImageAssetPreflightReason.EMPTY,
            classifyImageAssetProbe(probe(sizeBytes = 0L), limits),
        )
        assertEquals(
            ImageAssetPreflightReason.TOO_LARGE,
            classifyImageAssetProbe(probe(sizeBytes = 2_048L), limits),
        )
    }

    @Test
    fun `unknown or corrupt headers are unsupported`() {
        assertEquals(
            ImageAssetPreflightReason.UNSUPPORTED_FORMAT,
            classifyImageAssetProbe(probe(header = "not-an-image".toByteArray()), limits),
        )
    }

    @Test
    fun `zero or over-limit dimensions are rejected only when known`() {
        assertEquals(
            ImageAssetPreflightReason.INVALID_DIMENSIONS,
            classifyImageAssetProbe(probe(width = 0, height = 0), limits),
        )
        assertEquals(
            ImageAssetPreflightReason.INVALID_DIMENSIONS,
            classifyImageAssetProbe(probe(width = 4_096, height = 600), limits),
        )
        // data URL 未解码时尺寸未知：只要字节数合法就可以进入显式解码阶段。
        assertEquals(
            ImageAssetPreflightReason.OK,
            classifyImageAssetProbe(
                probe(width = 0, height = 0, dimensionsKnown = false),
                limits,
            ),
        )
    }

    @Test
    fun `jpeg png and webp headers are recognised`() {
        assertEquals(ImageAssetFormat.JPEG, detectImageHeaderFormat(jpegHeader()))
        assertEquals(ImageAssetFormat.PNG, detectImageHeaderFormat(pngHeader()))
        assertEquals(ImageAssetFormat.WEBP, detectImageHeaderFormat(webpHeader()))
        assertNull(detectImageHeaderFormat(ByteArray(0)))
    }

    @Test
    fun `a valid image passes`() {
        assertEquals(ImageAssetPreflightReason.OK, classifyImageAssetProbe(probe(), limits))
        assertNull(imageAssetPreflightReasonMessage(ImageAssetPreflightReason.OK))
    }

    @Test
    fun `data url references are classified without decoding`() {
        assertEquals(
            ImageAssetPreflightReason.OK,
            classifyImageDataUrlReference("data:image/png;base64,AAAA", limits),
        )
        assertEquals(
            ImageAssetPreflightReason.UNSUPPORTED_FORMAT,
            classifyImageDataUrlReference("data:text/plain;base64,AAAA", limits),
        )
        assertEquals(
            ImageAssetPreflightReason.EMPTY,
            classifyImageDataUrlReference("data:image/png;base64,", limits),
        )
        val huge = "data:image/png;base64," + "A".repeat(2_000)
        assertEquals(
            ImageAssetPreflightReason.TOO_LARGE,
            classifyImageDataUrlReference(huge, limits),
        )
    }

    @Test
    fun `role specific messages name the field that must be re-picked`() {
        val mask = imageAssetPreflightReasonMessage(
            ImageAssetPreflightReason.MISSING,
            ImageInputRole.MASK,
        )!!
        assertEquals(R.string.chat_image_input_role_preflight_missing, mask.messageRes)
        assertEquals(ImageInputRole.MASK, mask.role)
        assertEquals(R.string.chat_image_input_role_field_mask, mask.role.fieldLabelRes)
        val control = imageAssetPreflightReasonMessage(
            ImageAssetPreflightReason.UNSUPPORTED_FORMAT,
            ImageInputRole.CONTROL,
        )!!
        assertEquals(
            R.string.chat_image_input_role_preflight_unsupported_format,
            control.messageRes,
        )
        assertEquals(ImageInputRole.CONTROL, control.role)
        assertEquals(R.string.chat_image_input_role_field_control, control.role.fieldLabelRes)
    }

    @Test
    fun `every actionable reason maps to its own resource`() {
        // 旧断言只钉一句话；改成资源 id 后要守住的是「六种失败各有独立文案」，
        // 否则复制粘贴的资源 id 会让两种不同故障显示同一句原因。
        val actionable = ImageAssetPreflightReason.values()
            .filterNot { it == ImageAssetPreflightReason.OK }
        val resources = actionable.map { reason ->
            requireNotNull(imageAssetPreflightReasonMessage(reason)) {
                "reason $reason must be actionable"
            }.messageRes
        }
        assertEquals("每个可行动原因必须有独立文案", actionable.size, resources.toSet().size)
    }

    @Test
    fun `role labels and field labels are distinct resources`() {
        // 角色短名与字段名是两组资源：合成一条会让角色行标题显示成「输入图片」这种句子片段。
        val labelResources = ImageInputRole.values().map { it.labelRes }
        val fieldResources = ImageInputRole.values().map { it.fieldLabelRes }
        assertEquals("角色短名必须互不相同", labelResources.size, labelResources.toSet().size)
        assertEquals("字段名必须互不相同", fieldResources.size, fieldResources.toSet().size)
        assertTrue(
            "短名与字段名不得共用资源",
            labelResources.toSet().intersect(fieldResources.toSet()).isEmpty(),
        )
    }

    private fun probe(
        exists: Boolean = true,
        canRead: Boolean = true,
        sizeBytes: Long = 512L,
        header: ByteArray = pngHeader(),
        width: Int = 800,
        height: Int = 600,
        dimensionsKnown: Boolean = true,
    ): ImageAssetProbe = ImageAssetProbe(
        exists = exists,
        canRead = canRead,
        sizeBytes = sizeBytes,
        header = header,
        width = width,
        height = height,
        dimensionsKnown = dimensionsKnown,
    )

    private fun pngHeader(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    private fun jpegHeader(): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
    )

    private fun webpHeader(): ByteArray = byteArrayOf(
        0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00,
        0x57, 0x45, 0x42, 0x50,
    )
}
