package com.muyuchat.mca


/**
 * P5/S45: the built-in identity-rule catalog data (the pinned legacy fingerprint, the
 * migratable set and the per-recommendation identity rules), moved out of
 * ImageExecutionProfileResolver. The QWEN recommendation id deduplicates to the canonical
 * top-level constant in LocalImageModelStore.kt; the rule factory, `builtInTargets` and the
 * runtime catalog map stay with the resolver (tests read `builtInTargets` directly).
 */

// P5/S44: read by the manifest-migration extraction (read-only constant).
internal const val QWEN_IMAGE_21_LEGACY_VAE_PROFILE_FINGERPRINT =
    "2525485bba44d4d8176d05522fa7e8b4b1080c9e7b7df18dfde7d58e667ff055"
// P5/S44: read by the manifest-migration extraction (read-only data set).
internal val MIGRATABLE_PINNED_RECOMMENDATIONS = setOf(
    "cyberrealistic_sd15_qnn228",
    "realisticvisionhyper_sd15_qnn228",
    "dreamshaper_sd15_qnn228",
    "meinamix_sd15_qnn228",
    "qualcomm_sd15_gen5_qnn",
    "qualcomm_sd21_gen5_qnn",
    "qualcomm_controlnet_canny_gen5_qnn",
    "sdxl_base_qnn228",
    "realismsdxl_dmd2_alt_qnn228",
    "animagine_xl_v4_qnn228",
    "cyberrealisticxl_qnn228",
    "sd_turbo_512_experimental",
    QWEN_IMAGE_21_RECOMMENDATION_ID
)

// P5/S44: read by the manifest-migration extraction (read-only rule table).
internal val identityRules: List<BuiltInImageProfileIdentityRule> = listOf(
    ImageExecutionProfileResolver.identityRule(
        "cyberrealistic_sd15_qnn228",
        aliases = setOf("cyberrealistic-sd15-qnn228-8gen2"),
        repositories = setOf(
            "lyydfys/MCA-QNN2.28-SD-Image-Models",
            "Mr-J-369/CyberRealistic_Final-SD1.5-qnn2.28"
        ),
        artifacts = setOf(
            "CyberRealistic_qnn2.28_8gen2.zip",
            "cyberrealistic_final_qnn2.28_min.zip",
            "cyberrealistic_final_qnn2.28_8gen2.zip"
        ),
        fingerprints = setOf(
            "4d2348e191797911584f29eb3ac4e0c827e31802061a3be3ffe2650cb94aa1cd",
            "9daf0e4d80d14ae93c774faf5366702c58b0cdb71618d5e5130b54226936bf3f"
        )
    ),
    ImageExecutionProfileResolver.identityRule(
        "realisticvisionhyper_sd15_qnn228",
        repositories = setOf(
            "lyydfys/MCA-QNN2.28-SD-Image-Models",
            "Mr-J-369/RealisticVisionHyper-SD1.5-qnn2.28"
        ),
        artifacts = setOf(
            "RealisticVisionHyper_qnn2.28_min.zip",
            "RealisticVisionHyper-qnn2.28-min.zip"
        ),
        fingerprints = setOf(
            "d297624b0fd25cc922a72fde2e7884e4b17e8ca9c7dd9e8a996a024c71407f23",
            "7f552ad7f9070f1e482d93d3785ceedd6f3fc1d437db9c5da00d81d9edd34b86"
        )
    ),
    ImageExecutionProfileResolver.identityRule(
        "dreamshaper_sd15_qnn228",
        repositories = setOf(
            "lyydfys/MCA-QNN2.28-SD-Image-Models",
            "Mr-J-369/DreamShaper-SD1.5-qnn2.28"
        ),
        artifacts = setOf(
            "DreamShaperV8_qnn2.28_min.zip",
            "DreamShaperV8-qnn2.28-min.zip"
        ),
        fingerprints = setOf(
            "0a2db50baaba8925fc68a7a087e61067b2d2eb1db92d69fa65030f50ff5d2990",
            "e4fbd2a28db64b038372d1847d82b66f2f754ed0e95d412a283104b9382ae59c"
        )
    ),
    ImageExecutionProfileResolver.identityRule(
        "meinamix_sd15_qnn228",
        repositories = setOf(
            "lyydfys/MCA-QNN2.28-SD-Image-Models",
            "Mr-J-369/MeinaMix-SD1.5-qnn2.28"
        ),
        artifacts = setOf(
            "MeinaMixV12_qnn2.28_8gen2.zip",
            "MeinaMix-qnn2.28-8gen2.zip"
        ),
        fingerprints = setOf(
            "90463ac0db6eb7424bb6c7a048c811bde2996b2321eaf58b64d02d626c333098"
        )
    ),
    ImageExecutionProfileResolver.identityRule(
        "anythingv5_qnn228",
        repositories = setOf("xororz/sd-qnn"),
        artifacts = setOf("AnythingV5_qnn2.28_min.zip"),
        fingerprints = setOf("c00225884b000fdf855ccb6a8759b477a2c732cfafd54cb86a1748ab63ff0731")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qteamix_qnn228",
        repositories = setOf("xororz/sd-qnn"),
        artifacts = setOf("QteaMix_qnn2.28_min.zip"),
        fingerprints = setOf("a62832bdaa92c62130d6dfa7e1200d7401973a2a8302a46aa02ba3a025faea20")
    ),
    ImageExecutionProfileResolver.identityRule(
        "absolutereality_qnn228",
        repositories = setOf("xororz/sd-qnn"),
        artifacts = setOf("AbsoluteReality_qnn2.28_min.zip"),
        fingerprints = setOf("c4396637a90dbd4ded0e8c0d2747e2f60925ced9c64fb286328be6478e9d6913")
    ),
    ImageExecutionProfileResolver.identityRule(
        "cuteyukimix_qnn228",
        repositories = setOf("xororz/sd-qnn"),
        artifacts = setOf("CuteYukiMix_qnn2.28_min.zip"),
        fingerprints = setOf("d165a12e9f1c004adc79030bdefa9039692449db2f8195c172138ff919875979")
    ),
    ImageExecutionProfileResolver.identityRule(
        "chilloutmix_qnn228",
        repositories = setOf("xororz/sd-qnn"),
        artifacts = setOf("ChilloutMix_qnn2.28_min.zip"),
        fingerprints = setOf("f521d77eef922dd54872b5168d562c242bda2c102664bad30ec9943ab92a2822")
    ),
    ImageExecutionProfileResolver.identityRule(
        "sdxl_base_qnn228",
        repositories = setOf("xororz/sdxl-qnn"),
        artifacts = setOf("sdxl_base_qnn2.28_8gen3.zip"),
        fingerprints = setOf("426e36987fd3b84dd05255cb12bc5463c427c8b55598bd3b2486a72291d6be7f")
    ),
    ImageExecutionProfileResolver.identityRule(
        "realismsdxl_dmd2_alt_qnn228",
        repositories = setOf(
            "lyydfys/MCA-QNN2.28-SD-Image-Models",
            "Mr-J-369/RealismByStableYogiV8.0_DMD2_ALT-SDXL-qnn2.28"
        ),
        artifacts = setOf("realismSDXLByStable_v80DMD2ALT_qnn2.28_8gen3.zip"),
        fingerprints = setOf(
            "f5cf3cc37639f2d3b194a8edadf7823525623df405d29d4c0f92fb6daf948bf8",
            "e95df91391f1f6f6f39416985ada906fec77d65496d3f52f54feb0c3da3744e8"
        )
    ),
    ImageExecutionProfileResolver.identityRule(
        "animagine_xl_v4_qnn228",
        repositories = setOf("YuuiKurata/animagineXL_qnn2.28"),
        artifacts = setOf("animagineXL40_v4Opt_qnn2.28_8gen3.zip"),
        fingerprints = setOf("a08612048ad60e834ae7f5a1b234cfb7edd299e28dc20abab1a4a9be5bf34dfc")
    ),
    ImageExecutionProfileResolver.identityRule(
        "cyberrealisticxl_qnn228",
        repositories = setOf("xororz/sdxl-qnn"),
        artifacts = setOf("cyber_realistic_v10_qnn2.28_8gen3.zip"),
        fingerprints = setOf("2af39e9c80629a27406112e91627657981b50f28b477e7adaf9415d886e08ea2")
    ),
    ImageExecutionProfileResolver.identityRule(
        "cyberrealisticxl_dmd2_qnn228",
        repositories = setOf("xororz/sdxl-qnn"),
        artifacts = setOf("cyber_realistic_v10_dmd2_qnn2.28_8gen3.zip"),
        fingerprints = setOf("14a15fe451c27fb810cf3407f183e68e97ca7a409eed2daa0a1aba86a57ebb05")
    ),
    ImageExecutionProfileResolver.identityRule(
        "illustrious_v16_qnn228",
        repositories = setOf("xororz/sdxl-qnn"),
        artifacts = setOf("illustrious_v16_qnn2.28_8gen3.zip"),
        fingerprints = setOf("dec2d0b44437141a00a23f517d940e1143fa5f6f030bb7265fb1ba6c273e7271")
    ),
    ImageExecutionProfileResolver.identityRule(
        "illustrious_v16_dmd2_qnn228",
        repositories = setOf("xororz/sdxl-qnn"),
        artifacts = setOf("illustrious_v16_dmd2_qnn2.28_8gen3.zip"),
        fingerprints = setOf("8b032c91982c40f5e3dec2e7f2dd91211df2442bb397f92cfca28e99208fa979")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qualcomm_sd15_gen5_qnn",
        repositories = setOf("qualcomm/Stable-Diffusion-v1.5"),
        artifacts = setOf("stable_diffusion_v1_5-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy.zip")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qualcomm_sd21_gen5_qnn",
        repositories = setOf("qualcomm/Stable-Diffusion-v2.1"),
        artifacts = setOf("stable_diffusion_v2_1-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy.zip")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qualcomm_controlnet_canny_gen5_qnn",
        repositories = setOf("qualcomm/ControlNet-Canny"),
        artifacts = setOf("controlnet_canny-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy.zip")
    ),
    ImageExecutionProfileResolver.identityRule(
        "sd15_mnn_512_quality",
        aliases = setOf("sd15_mnn_bundle"),
        repositories = setOf("MNN/stable-diffusion-v1-5-mnn-opencl"),
        artifacts = setOf("stable-diffusion-v1-5-mnn-opencl")
    ),
    ImageExecutionProfileResolver.identityRule(
        "anythingv5_mnn",
        aliases = setOf("anythingv5_mnn_bundle"),
        repositories = setOf("xororz/sd-mnn"),
        artifacts = setOf("AnythingV5.zip"),
        fingerprints = setOf("6183835e6b3f438a743ee16d4f929cb8bd2f20e50dc56d1a8eab0185e0734bbf")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qteamix_mnn",
        aliases = setOf("qteamix_mnn_bundle"),
        repositories = setOf("xororz/sd-mnn"),
        artifacts = setOf("QteaMix.zip"),
        fingerprints = setOf("b00654c8ddab20a699cf851e8ce13a17da7f19e4ed9e2dc40247595313c86761")
    ),
    ImageExecutionProfileResolver.identityRule(
        "absolutereality_mnn",
        aliases = setOf("absolutereality_mnn_bundle"),
        repositories = setOf("xororz/sd-mnn"),
        artifacts = setOf("AbsoluteReality.zip"),
        fingerprints = setOf("ef619a92e0efcca78c369aad46f9764a7ae3288ca66537a2a2c9cb2903fe0b30")
    ),
    ImageExecutionProfileResolver.identityRule(
        "cuteyukimix_mnn",
        aliases = setOf("cuteyukimix_mnn_bundle"),
        repositories = setOf("xororz/sd-mnn"),
        artifacts = setOf("CuteYukiMix.zip"),
        fingerprints = setOf("32715edb416d32d65b8126799f229e972f5c905f68cab5081101b304725889fb")
    ),
    ImageExecutionProfileResolver.identityRule(
        "chilloutmix_mnn",
        aliases = setOf("chilloutmix_mnn_bundle"),
        repositories = setOf("xororz/sd-mnn"),
        artifacts = setOf("ChilloutMix.zip"),
        fingerprints = setOf("1fbd028a5e08dca3dde9ab8dc1b3922eb91962fa2599f1c0fcb6d44bdccd737b")
    ),
    ImageExecutionProfileResolver.identityRule(
        "mnn_sana_edit_v2",
        repositories = setOf("MNN/MNN-Sana-Edit-V2"),
        artifacts = setOf("MNN-Sana-Edit-V2")
    ),
    ImageExecutionProfileResolver.identityRule(
        "sd_turbo_512_experimental",
        repositories = setOf("AI-ModelScope/sd-turbo"),
        artifacts = setOf("sd_turbo.safetensors"),
        fingerprints = setOf("3f067a1b943cf162f2b8f8588f6cf5824bd5b4c7d1d88d87164b9ca123616549")
    ),
    ImageExecutionProfileResolver.identityRule(
        "z_image_turbo_q4",
        aliases = setOf("z_image_turbo_q2_bundle"),
        repositories = setOf("hf/leejet-Z-Image-Turbo-GGUF"),
        artifacts = setOf("z_image_turbo-Q2_K.gguf"),
        fingerprints = setOf("a9cf1b0368e24c2f9d542d2951c01f6f7fc85ed8c9ed39b5b37b15375508d58a")
    ),
    ImageExecutionProfileResolver.identityRule(
        "z_image_turbo_fp8",
        aliases = setOf("z_image_turbo_fp8_bundle"),
        repositories = setOf("Kijai/Z-Image_comfy_fp8_scaled"),
        artifacts = setOf("z-image-turbo_fp8_scaled_e4m3fn_KJ.safetensors"),
        fingerprints = setOf("59610861d46ae8d5d1d371ab7b2532ce64c0835052b395551a8550fa0e3eb3cf")
    ),
    ImageExecutionProfileResolver.identityRule(
        "flux2_klein_4b_q4",
        repositories = setOf("hf/leejet-FLUX.2-klein-4B-GGUF"),
        artifacts = setOf("flux-2-klein-4b-Q4_0.gguf")
    ),
    ImageExecutionProfileResolver.identityRule(
        "flux2_klein_9b_q4",
        repositories = setOf("leejet/FLUX.2-klein-9B-GGUF"),
        artifacts = setOf("flux-2-klein-9b-Q4_0.gguf"),
        fingerprints = setOf("a7e77afa96871d16679ff7b949bd25f20c8179f219c4b662cac91e81ed99b944")
    ),
    ImageExecutionProfileResolver.identityRule(
        "flux3_klein",
        repositories = setOf("unsloth/flux-3-image-klein"),
        artifacts = setOf("variants/fp8r/model.safetensors", "flux3_image_klein_sd_int4_convrot.safetensors"),
        fingerprints = setOf("30054053f630725b488aead9a81b422793cee18027856a16bd17b902ad612018")
    ),
    ImageExecutionProfileResolver.identityRule(
        "krea2_turbo",
        repositories = setOf("gguf-org/krea-2-gguf"),
        artifacts = setOf("krea2_turbo-mxfp4_moe.gguf", "krea2_turbo_int4.safetensors"),
        fingerprints = setOf("902c89a3de295eaeedd5841b2335de838d9b883b3e38b92026ea269f77de0e55")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_2512_q2",
        repositories = setOf("unsloth/Qwen-Image-2512-GGUF"),
        artifacts = setOf("qwen-image-2512-Q2_K.gguf"),
        fingerprints = setOf("176678f0d4e6c613c5a318014f16d829438b8feec9454bde7b3070a520bf1728")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_21_q4_k_m",
        repositories = setOf("unsloth/Qwen-Image-2.1-GGUF"),
        artifacts = setOf("qwen-image-2.1-Q4_K_M.gguf"),
        fingerprints = setOf("631d532e7ca71e8d90a87c71d3699761a812039d22e3370e87498d87754660fe")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_21_turbo",
        repositories = setOf("unsloth/Qwen-Image-2.1-Turbo-FP8"),
        artifacts = setOf("Qwen-Image-2.1-Turbo-FP8.safetensors", "qwen_image_2.1_turbo_int4_convrot.safetensors"),
        fingerprints = setOf("e76adc43f2b3e9bd70455583d717bbdba2670c78bfd7421cf155b779e340cbac")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_21_fp8",
        repositories = setOf("unsloth/Qwen-Image-2.1-FP8"),
        artifacts = setOf("Qwen-Image-2.1-FP8.safetensors", "qwen_image_2.1-int4_convrot.safetensors"),
        fingerprints = setOf("70e151cfbedd37de7f4a11bda8f58180965c85f4960584c3d10acff599fcd205")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_21_dmd2_2step_q4",
        repositories = setOf("evankuo/Qwen-Image-2.1-MNN"),
        artifacts = setOf("dit_dmd2_2step.qi21"),
        fingerprints = setOf("4c2141fdcdfb1ce9ec7d9c4e99e45479cddb417365a41d124a5026a5076fff0e")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_21_dmd2_2step_q8",
        repositories = setOf("evankuo/Qwen-Image-2.1-MNN"),
        artifacts = setOf("dit_dmd2_2step_q8.qi21"),
        fingerprints = setOf("c7ede9f7b22735d7ef672d887d0d646c1c7dd05c47ab70cb8ffa80d0cb6c7f59")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_21_mnn_opencl",
        repositories = setOf("evankuo/Qwen-Image-2.1-MNN")
    ),
    ImageExecutionProfileResolver.identityRule(
        "longcat_image_q4",
        repositories = setOf("vantagewithai/LongCat-Image-GGUF"),
        artifacts = setOf("LongCat-Image-Q4_0.gguf"),
        fingerprints = setOf("d494513ea95e82fb7069cdb914738f22dfc940fc770000fbbc8ad0a7a445f601")
    ),
    ImageExecutionProfileResolver.identityRule(
        "ernie_image_turbo_q3",
        repositories = setOf("unsloth/ERNIE-Image-Turbo-GGUF"),
        artifacts = setOf("ernie-image-turbo-Q3_K_M.gguf"),
        fingerprints = setOf("3c1813fc1e0e904cc342e7b6791d0165e6dbb6aac30ad2924747b198bc435857")
    ),
    ImageExecutionProfileResolver.identityRule(
        "ernie_image_q3",
        repositories = setOf("unsloth/ERNIE-Image-GGUF"),
        artifacts = setOf("ernie-image-Q3_K_M.gguf"),
        fingerprints = setOf("e3db3088eb5645d9c65f5f8e7e5672c3a262905ce72e6f9fa6f2d2819cc7e832")
    ),
    ImageExecutionProfileResolver.identityRule(
        "hidream_o1_image_q4",
        repositories = setOf("moonbox-dev/HiDream-O1-Image-GGUF"),
        artifacts = setOf("hidream-o1-image-Q4_K_M.gguf"),
        fingerprints = setOf("fdeddf33607b3ae40f49a0df27972e983df0be8b7055edd4bd993ca63a541c01")
    ),
    ImageExecutionProfileResolver.identityRule(
        "ovis_image_7b_q4",
        repositories = setOf("leejet/Ovis-Image-7B-GGUF"),
        artifacts = setOf("ovis_image-Q4_0.gguf"),
        fingerprints = setOf("59832ca60a34671579fdc95b48dd772c6014b793b497b4bdadf1f3017d1a0125")
    ),
    ImageExecutionProfileResolver.identityRule(
        "chroma1_hd_q4",
        repositories = setOf("silveroxides/Chroma1-HD-GGUF"),
        artifacts = setOf("Chroma1-HD-Q4_0.gguf"),
        fingerprints = setOf("1aa9f3c059a415320bb9b8b6231ea14e118df26653b5bb937c92e00cf0cc127e")
    ),
    ImageExecutionProfileResolver.identityRule(
        "chroma1_radiance_q4",
        repositories = setOf("silveroxides/Chroma1-Radiance-GGUF"),
        artifacts = setOf("Chroma1-Radiance-v0.3-Q4_K_S.gguf"),
        fingerprints = setOf("5025168a163fdb53d44adc29139f364e306cc4ba429f215eb9fd2fad3c1fda0e")
    ),
    ImageExecutionProfileResolver.identityRule(
        "z_image_base_q4",
        repositories = setOf("unsloth/Z-Image-GGUF"),
        artifacts = setOf("z-image-Q4_K_M.gguf"),
        fingerprints = setOf("e7fe0cd70917d8f266df936672210b5397bca8092a22608cf2c1fdc266f78a8c")
    ),
    ImageExecutionProfileResolver.identityRule(
        "qwen_image_edit_2511_q2",
        repositories = setOf("unsloth/Qwen-Image-Edit-2511-GGUF"),
        artifacts = setOf("qwen-image-edit-2511-Q2_K.gguf"),
        fingerprints = setOf("088f48caa6a6a6049f30949579f0fe0a9ec98a95170c3bb5d5c0cd04e6610999")
    ),
    ImageExecutionProfileResolver.identityRule(
        "flux1_schnell_q4",
        repositories = setOf("city96/FLUX.1-schnell-gguf"),
        artifacts = setOf("flux1-schnell-Q4_0.gguf"),
        fingerprints = setOf("90a393d3a44bec691c707003f434fdde06064b870bb3c206eb7a4f109b25ff4e")
    ),
    ImageExecutionProfileResolver.identityRule(
        "flux1_dev_q4",
        repositories = setOf("unsloth/FLUX.1-dev-GGUF"),
        artifacts = setOf("flux1-dev-Q4_0.gguf"),
        fingerprints = setOf("0e69aa3f9714999904552b5c4788fba5dbb88618c56b28155b03164cd824beb8")
    ),
    ImageExecutionProfileResolver.identityRule(
        "flux1_krea_dev_q4",
        repositories = setOf("QuantStack/FLUX.1-Krea-dev-GGUF"),
        artifacts = setOf("flux1-krea-dev-Q4_0.gguf"),
        fingerprints = setOf("d3c279be141390e22732656514df4cb59afa959021a6d8188e72c1829e5986ac")
    ),
    ImageExecutionProfileResolver.identityRule(
        "flux1_kontext_dev_q4",
        repositories = setOf("QuantStack/FLUX.1-Kontext-dev-GGUF"),
        artifacts = setOf("flux1-kontext-dev-Q4_0.gguf"),
        fingerprints = setOf("859f06ce2b492a2a88b675ed55fed97a2d57d43b9d9aeffb5b6d4ce3b155259e")
    ),
    ImageExecutionProfileResolver.identityRule(
        "sd35_medium_q4",
        repositories = setOf("calcuis/sd3.5-medium-gguf"),
        artifacts = setOf("sd3.5_medium-q4_0.gguf"),
        fingerprints = setOf("f7a0ea3c93df480dd540de7ae43baed723c8bc1f36f43a55eb4a089ba39dabe9")
    ),
    ImageExecutionProfileResolver.identityRule(
        "sd35_large_turbo_q4",
        repositories = setOf("city96/stable-diffusion-3.5-large-turbo-gguf"),
        artifacts = setOf("sd3.5_large_turbo-Q4_0.gguf"),
        fingerprints = setOf("ac5e330d0e37a95771cee03efe50370dce79bf08119b6a74c5739196b9906678")
    ),
    ImageExecutionProfileResolver.identityRule(
        "anima_preview_q4",
        repositories = setOf("Bedovyy/Anima-GGUF", "circlestone-labs/Anima"),
        artifacts = setOf(
            "anima-preview-Q4_K_M.gguf",
            "qwen_image_vae.safetensors",
            "qwen_3_06b_base.safetensors"
        ),
        fingerprints = setOf("219ff28288177b526ec3197309045ab0c11ede88ed7d6f6a27d0148033a8de00")
    )
)
