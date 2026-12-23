#ifndef MCA_H3_SD_API_H
#define MCA_H3_SD_API_H

/*
 * Self-contained C ABI surface of the shipped external stable-diffusion.cpp library
 * (libstable-diffusion.so, commit abd08f81 / v0.4.4-25-gabd08f8+) for MiniMax-H3 generation.
 *
 * Kept strictly isolated inside libmca_minimax_h3.so (loaded via dlopen, built with
 * -Wl,--exclude-libs,ALL) so it never collides with libmca_sd_native.so's statically-linked
 * stable-diffusion.cpp symbols or struct layouts.
 *
 * Byte-for-byte layout equivalence against upstream include/stable-diffusion.h is verified with
 * NDK arm64-v8a clang static_asserts.
 */

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct sd_ctx_t sd_ctx_t;

enum mca_h3_sample_method_t {
    MCA_H3_EULER_SAMPLE_METHOD = 0,
    MCA_H3_SAMPLE_METHOD_COUNT = 21
};

enum mca_h3_scheduler_t {
    MCA_H3_DISCRETE_SCHEDULER = 0,
    MCA_H3_SCHEDULER_COUNT    = 16
};

enum mca_h3_rng_type_t {
    MCA_H3_STD_DEFAULT_RNG = 0
};

enum mca_h3_prediction_t {
    MCA_H3_PREDICTION_COUNT = 7
};

enum mca_h3_sd_type_t {
    MCA_H3_SD_TYPE_COUNT = 45
};

enum mca_h3_lora_apply_mode_t {
    MCA_H3_LORA_APPLY_AUTO = 0
};

enum mca_h3_vae_format_t {
    MCA_H3_SD_VAE_FORMAT_AUTO = -1
};

enum mca_h3_cancel_mode_t {
    MCA_H3_SD_CANCEL_ALL = 0
};

enum mca_h3_log_level_t {
    MCA_H3_SD_LOG_DEBUG   = 0,
    MCA_H3_SD_LOG_VERBOSE = 1,
    MCA_H3_SD_LOG_INFO    = 2,
    MCA_H3_SD_LOG_WARN    = 3,
    MCA_H3_SD_LOG_ERROR   = 4
};

enum mca_h3_cache_mode_t {
    MCA_H3_SD_CACHE_DISABLED = 0
};

enum mca_h3_hires_upscaler_t {
    MCA_H3_SD_HIRES_UPSCALER_NONE = 0
};

typedef struct {
    bool        enabled;
    bool        temporal_tiling;
    int         tile_size_x;
    int         tile_size_y;
    float       target_overlap;
    float       rel_size_x;
    float       rel_size_y;
    const char* extra_tiling_args;
} mca_h3_tiling_params_t;

typedef struct {
    const char* name;
    const char* path;
} mca_h3_embedding_t;

typedef struct {
    const char*              model_path;
    const char*              clip_l_path;
    const char*              clip_g_path;
    const char*              clip_vision_path;
    const char*              t5xxl_path;
    const char*              llm_path;
    const char*              llm_vision_path;
    const char*              diffusion_model_path;
    const char*              high_noise_diffusion_model_path;
    const char*              uncond_diffusion_model_path;
    const char*              embeddings_connectors_path;
    const char*              vae_path;
    const char*              audio_vae_path;
    const char*              taesd_path;
    const char*              control_net_path;
    const char*              ip_adapter_path;
    const char*              motion_module_path;
    const mca_h3_embedding_t* embeddings;
    uint32_t                 embedding_count;
    const char*              photo_maker_path;
    const char*              pulid_weights_path;
    const char*              tensor_type_rules;
    int                      n_threads;
    int                      wtype;
    int                      rng_type;
    int                      sampler_rng_type;
    int                      prediction;
    int                      lora_apply_mode;
    bool                     enable_mmap;
    bool                     flash_attn;
    bool                     diffusion_flash_attn;
    bool                     tae_preview_only;
    bool                     diffusion_conv_direct;
    bool                     vae_conv_direct;
    bool                     force_sdxl_vae_conv_scale;
    int                      vae_format;
    const char*              max_vram;
    bool                     disable_prefetch;
    bool                     eager_load;
    const char*              backend;
    const char*              params_backend;
    const char*              split_mode;
    bool                     auto_fit;
    const char*              rpc_servers;
    const char*              model_args;
    bool                     disable_segmented_compute;
} mca_h3_ctx_params_t;

typedef struct {
    uint32_t sample_rate;
    uint32_t channels;
    uint64_t sample_count;
    float*   data;
} mca_h3_audio_t;

typedef struct {
    uint32_t width;
    uint32_t height;
    uint32_t channel;
    uint8_t* data;
} mca_h3_image_t;

typedef struct {
    mca_h3_image_t* frames;
    int             frame_count;
    int             fps;
    mca_h3_audio_t  audio;
} mca_h3_ref_video_t;

typedef struct {
    int*   layers;
    size_t layer_count;
    float  layer_start;
    float  layer_end;
    float  scale;
} mca_h3_slg_params_t;

typedef struct {
    float               txt_cfg;
    float               img_cfg;
    float               distilled_guidance;
    mca_h3_slg_params_t slg;
} mca_h3_guidance_params_t;

typedef struct {
    mca_h3_guidance_params_t guidance;
    int                      scheduler;
    int                      sample_method;
    int                      sample_steps;
    float                    eta;
    int                      shifted_timestep;
    float*                   custom_sigmas;
    int                      custom_sigmas_count;
    float                    flow_shift;
    const char*              extra_sample_args;
} mca_h3_sample_params_t;

typedef struct {
    int         mode;
    float       reuse_threshold;
    float       start_percent;
    float       end_percent;
    float       error_decay_rate;
    bool        use_relative_threshold;
    bool        reset_error_on_compute;
    int         Fn_compute_blocks;
    int         Bn_compute_blocks;
    float       residual_diff_threshold;
    int         max_warmup_steps;
    int         max_cached_steps;
    int         max_continuous_cached_steps;
    int         taylorseer_n_derivatives;
    int         taylorseer_skip_interval;
    const char* scm_mask;
    bool        scm_policy_dynamic;
    float       spectrum_w;
    int         spectrum_m;
    float       spectrum_lam;
    int         spectrum_window_size;
    float       spectrum_flex_window;
    int         spectrum_warmup_steps;
    float       spectrum_stop_percent;
} mca_h3_cache_params_t;

typedef struct {
    bool        is_high_noise;
    float       multiplier;
    const char* path;
} mca_h3_lora_t;

typedef struct {
    bool        enabled;
    int         upscaler;
    const char* model_path;
    float       scale;
    int         target_width;
    int         target_height;
    int         steps;
    float       denoising_strength;
    int         upscale_tile_size;
    float*      custom_sigmas;
    int         custom_sigmas_count;
} mca_h3_hires_params_t;

typedef struct {
    const mca_h3_lora_t*   loras;
    uint32_t               lora_count;
    const char*            prompt;
    const char*            negative_prompt;
    int                    clip_skip;
    mca_h3_image_t         init_image;
    mca_h3_image_t         end_image;
    mca_h3_image_t*        ref_images;
    int                    ref_images_count;
    mca_h3_ref_video_t*    ref_videos;
    int                    ref_videos_count;
    mca_h3_audio_t*        ref_audios;
    int                    ref_audios_count;
    mca_h3_image_t*        control_frames;
    int                    control_frames_size;
    int                    width;
    int                    height;
    mca_h3_sample_params_t sample_params;
    mca_h3_sample_params_t high_noise_sample_params;
    float                  moe_boundary;
    float                  strength;
    int64_t                seed;
    int                    video_frames;
    int                    fps;
    float                  vace_strength;
    mca_h3_tiling_params_t vae_tiling_params;
    mca_h3_cache_params_t  cache;
    mca_h3_hires_params_t  hires;
    bool                   circular_x;
    bool                   circular_y;
} mca_h3_vid_gen_params_t;

typedef void (*mca_h3_log_cb_t)(int level, const char* text, void* data);
typedef void (*mca_h3_progress_cb_t)(int step, int steps, float time, void* data);

#ifdef __cplusplus
}
#endif

#endif /* MCA_H3_SD_API_H */
