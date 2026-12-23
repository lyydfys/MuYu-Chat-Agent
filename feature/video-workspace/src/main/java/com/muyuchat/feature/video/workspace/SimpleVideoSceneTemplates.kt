package com.muyuchat.feature.video.workspace

/**
 * One-tap scene starter templates for Simplified mode.
 *
 * Every template sticks strictly to realistic single-shot motion that Wan 2.2 TI2V-5B and
 * MiniMax-H3 can actually render on-device — no exaggerated 4K/60fps/multi-cut claims.
 */
data class SimpleVideoSceneTemplate(
    val id: String,
    val title: String,
    val prompt: String,
    val negativePrompt: String,
    val aspect: VideoAspectRatioPreset,
    val h3Resolution: Pair<Int, Int>,
)

object SimpleVideoSceneTemplates {
    val ALL: List<SimpleVideoSceneTemplate> = listOf(
        SimpleVideoSceneTemplate(
            id = "portrait_dance",
            title = "人像起舞",
            prompt = "A young East Asian woman with long dark wavy hair smiling warmly in soft studio lighting, gently swaying and raising her hands in a smooth natural dance move, fixed camera, shallow depth of field.",
            negativePrompt = "blurry, deformed hands, extra fingers, flickering face, distorted eyes, low quality, text, watermark",
            aspect = VideoAspectRatioPreset.PORTRAIT_9_16,
            h3Resolution = 384 to 576,
        ),
        SimpleVideoSceneTemplate(
            id = "landscape_cam",
            title = "风景运镜",
            prompt = "Golden hour coastal cliffs with slow-moving clouds and gentle ocean waves hitting the rocks, smooth slow camera push forward, natural film lighting.",
            negativePrompt = "flicker, jerky motion, warped horizon, oversaturated, text, logo",
            aspect = VideoAspectRatioPreset.LANDSCAPE_16_9,
            h3Resolution = 576 to 384,
        ),
        SimpleVideoSceneTemplate(
            id = "product_showcase",
            title = "产品展示",
            prompt = "Minimalist glass perfume bottle resting on travertine stone in warm directional sunlight, subtle caustics moving across the wall, slow turntable-style camera drift.",
            negativePrompt = "deformed bottle, illegible labels, harsh shadows, noise, watermark",
            aspect = VideoAspectRatioPreset.SQUARE_1_1,
            h3Resolution = 384 to 576,
        ),
        SimpleVideoSceneTemplate(
            id = "cinema_closeup",
            title = "电影特写",
            prompt = "Close-up of a steaming ceramic coffee cup beside a rain-speckled cafe window at dusk, warm tungsten bokeh reflecting on the surface, subtle steam rising slowly.",
            negativePrompt = "blurry, artifacts, abrupt cuts, distorted geometry, watermark",
            aspect = VideoAspectRatioPreset.PORTRAIT_9_16,
            h3Resolution = 384 to 576,
        ),
        SimpleVideoSceneTemplate(
            id = "anime_remake",
            title = "动漫二创",
            prompt = "Clean 2D cel-shaded anime girl standing on a windy hillside under cherry blossoms, petals drifting diagonally past the lens, gentle hair and scarf motion.",
            negativePrompt = "3D uncanny face, muddy colors, double limbs, text, signature",
            aspect = VideoAspectRatioPreset.LANDSCAPE_16_9,
            h3Resolution = 576 to 384,
        ),
        SimpleVideoSceneTemplate(
            id = "neon_night",
            title = "夜景霓虹",
            prompt = "Rain-wet narrow alley at night illuminated by magenta and cyan neon signs rippling in puddles, a red umbrella walking slowly away from the static camera.",
            negativePrompt = "vertical streaks, blown highlights, flicker, distorted figure, watermark",
            aspect = VideoAspectRatioPreset.PORTRAIT_9_16,
            h3Resolution = 384 to 640,
        ),
    )
}
