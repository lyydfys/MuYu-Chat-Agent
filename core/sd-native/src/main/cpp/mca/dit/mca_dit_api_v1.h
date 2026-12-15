#ifndef MCA_DIT_API_V1_H
#define MCA_DIT_API_V1_H

/*
 * Typed, versioned C ABI for the external DiT & diffusion runtime adapter (libmca_dit.so).
 *
 * Mirrors mca_wan_api_v2.h isolation rules:
 * - Zero dependency on upstream stable-diffusion.h, ggml.h, or Android Java/JNI headers.
 * - Both caller (libmca_sd_native.so) and callee (libmca_dit.so) check struct_size and version.
 * - Caller retains ownership of all request pointers; callee owns result buffers until
 *   mca_dit_free_result_v1() is called.
 */

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define MCA_DIT_ABI_VERSION 1u

#if defined(__GNUC__) || defined(__clang__)
#define MCA_DIT_EXPORT __attribute__((visibility("default")))
#else
#define MCA_DIT_EXPORT
#endif

typedef enum mca_dit_status {
    MCA_DIT_STATUS_OK          = 0,
    MCA_DIT_STATUS_CANCELLED   = 1,
    MCA_DIT_STATUS_FAILED      = 2,
    MCA_DIT_STATUS_UNSUPPORTED = 3
} mca_dit_status_t;

typedef enum mca_dit_error_code {
    MCA_DIT_ERR_NONE             = 0,
    MCA_DIT_ERR_INVALID_ARGUMENT = 1,
    MCA_DIT_ERR_ABI_MISMATCH     = 2,
    MCA_DIT_ERR_CONTEXT_CREATE   = 3,
    MCA_DIT_ERR_GENERATE         = 4,
    MCA_DIT_ERR_CANCELLED        = 5
} mca_dit_error_code_t;

typedef struct mca_dit_lora_v1 {
    const char* path;
    float       multiplier;
    int32_t     is_high_noise;
} mca_dit_lora_v1;

typedef struct mca_dit_embedding_v1 {
    const char* name;
    const char* path;
} mca_dit_embedding_v1;

typedef struct mca_dit_image_view_v1 {
    uint32_t       width;
    uint32_t       height;
    uint32_t       channel;
    const uint8_t* data;
} mca_dit_image_view_v1;

typedef struct mca_dit_image_out_v1 {
    uint32_t width;
    uint32_t height;
    uint32_t channel;
    uint8_t* data;
} mca_dit_image_out_v1;

typedef struct mca_dit_progress_v1 {
    uint32_t struct_size;
    uint32_t version;
    int32_t  phase;            /* 0 = loading, 1 = sampling, 2 = decoding, 3 = done */
    int32_t  step;
    int32_t  steps;
    float    seconds_per_step;
} mca_dit_progress_v1;

typedef void (*mca_dit_progress_fn_v1)(const mca_dit_progress_v1* progress, void* user);
typedef void (*mca_dit_preview_fn_v1)(
    int32_t step,
    int32_t frame_count,
    const mca_dit_image_view_v1* frames,
    int32_t is_noisy,
    void* user);
typedef int (*mca_dit_cancel_fn_v1)(void* user);
typedef void (*mca_dit_log_fn_v1)(int32_t level, const char* text, void* user);

typedef struct mca_dit_runtime_info_v1 {
    uint32_t struct_size;
    uint32_t version;
    int32_t  hexagon_built;
    int32_t  hexagon_available;
    int32_t  dsp_arch;
    int32_t  opencl_built;
    int32_t  opencl_available;
    int32_t  kleidiai_built;
    int32_t  supports_convrot;
    int32_t  supports_flux3;
    int32_t  supports_krea2;
    int32_t  supports_qwen21_edit;
    char     devices[512];
    char     probe_note[256];
} mca_dit_runtime_info_v1;

typedef struct mca_dit_request_v1 {
    uint32_t struct_size;
    uint32_t version;

    /* Component & checkpoint paths (nullptr/empty when unused). */
    const char* model_path;
    const char* diffusion_model_path;
    const char* clip_l_path;
    const char* clip_g_path;
    const char* t5xxl_path;
    const char* llm_path;
    const char* llm_vision_path;
    const char* vae_path;
    const char* taesd_path;
    const char* control_net_path;
    const char* tensor_type_rules;

    /* Backend & memory residency parameters. */
    const char* backend_mode;   /* "auto", "hexagon", "opencl", "cpu", or explicit spec */
    const char* params_backend; /* "", "te=disk", "all=disk", or "auto" */
    int32_t     n_threads;
    int32_t     wtype;          /* -1 = auto/checkpoint native */
    int32_t     enable_mmap;
    int32_t     flash_attn;
    int32_t     diffusion_flash_attn;
    int32_t     diffusion_conv_direct;
    int32_t     vae_conv_direct;
    int32_t     auto_fit;
    int32_t     allow_fallback;
    int32_t     is_convrot;     /* 1 = force te=disk + HTP ConvRot defaults */

    /* Generation & sampling inputs. */
    const char* prompt;
    const char* negative_prompt;
    int32_t     clip_skip;
    int32_t     width;
    int32_t     height;
    int32_t     steps;
    float       cfg_scale;
    float       distilled_guidance;
    int64_t     seed;
    int32_t     batch_count;
    float       strength;
    float       control_strength;
    float       flow_shift;     /* < 0 = auto / unset */
    const float* custom_sigmas;
    int32_t     custom_sigmas_count;

    const char* sampler_name;   /* "euler", "euler_a", "dpmpp2m", "dpmpp2m_sde", "lcm", "ddim", ... */
    const char* scheduler_name; /* "default", "discrete", "karras", "exponential", "ays", "gits", "flux", "flux2", ... */
    const char* prediction_name;

    /* Conditioning images (all borrowed). */
    mca_dit_image_view_v1        init_image;
    mca_dit_image_view_v1        mask_image;
    mca_dit_image_view_v1        control_image;
    const mca_dit_image_view_v1* ref_images;
    int32_t                      ref_images_count;
    const char*                  ref_image_args; /* nullptr = engine preset auto, e.g. "ref_index_mode=increase" */

    /* VAE tiling. */
    int32_t vae_tiling_enabled;
    int32_t vae_tile_size;
    float   vae_tile_overlap;

    /* Preview & LoRAs & embeddings. */
    int32_t                    preview_mode; /* 0 = none, 1 = proj, 2 = tae, 3 = vae */
    int32_t                    preview_interval;
    const mca_dit_lora_v1*     loras;
    int32_t                    lora_count;
    const mca_dit_embedding_v1* embeddings;
    int32_t                    embedding_count;

    mca_dit_progress_fn_v1 progress;
    void*                  progress_user;
    mca_dit_preview_fn_v1  preview;
    void*                  preview_user;
    mca_dit_cancel_fn_v1   is_cancelled;
    void*                  cancel_user;
    mca_dit_log_fn_v1      log;
    void*                  log_user;
} mca_dit_request_v1;

typedef struct mca_dit_result_v1 {
    uint32_t struct_size;
    uint32_t version;

    int32_t ok;
    int32_t status;
    int32_t error_code;

    char model_version[64];
    char actual_backend[128];
    char actual_params_backend[64];
    char observed_prediction[64];
    char resolved_sampler[64];
    char resolved_scheduler[64];
    int32_t fallback_applied;
    char fallback_reason[256];

    int64_t load_ms;
    int64_t sample_ms;
    int64_t total_ms;

    int32_t image_count;
    mca_dit_image_out_v1* images;

    char error[512];
} mca_dit_result_v1;

MCA_DIT_EXPORT uint32_t mca_dit_abi_version(void);
MCA_DIT_EXPORT int mca_dit_probe_runtime_v1(mca_dit_runtime_info_v1* info);
MCA_DIT_EXPORT int mca_dit_generate_v1(const mca_dit_request_v1* request, mca_dit_result_v1* result);
MCA_DIT_EXPORT void mca_dit_free_result_v1(mca_dit_result_v1* result);
MCA_DIT_EXPORT void mca_dit_evict_context_v1(void);

#ifdef __cplusplus
}
#endif

#endif /* MCA_DIT_API_V1_H */
