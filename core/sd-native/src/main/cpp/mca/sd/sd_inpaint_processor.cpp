#include "mca/sd/sd_inpaint_processor.hpp"

#include <algorithm>
#include <cmath>

namespace mca {
namespace sd {

bool load_and_validate_inpaint_mask(
    const StableDiffusionExecutionContract &contract,
    const LoadedInputImage &input_image,
    LoadedInputImage &mask_image,
    std::string &error_code,
    std::string &error_message) {
    if (contract.mask_image_path.empty()) {
        return true;
    }
    std::string input_error;
    if (!load_canonical_input_image(
            contract.mask_image_path,
            contract.mask_image_sha256,
            1,
            mask_image,
            input_error)) {
        error_code = "MASK_IMAGE_INVALID";
        error_message = input_error;
        return false;
    }
    if (!input_image.pixels.empty() && !mask_image.pixels.empty() &&
        (input_image.width != mask_image.width || input_image.height != mask_image.height)) {
        error_code = "MASK_IMAGE_SHAPE_MISMATCH";
        error_message = "inpaint mask dimensions must match the input image dimensions";
        return false;
    }
    return true;
}

void configure_inpaint_params(
    const LoadedInputImage &mask_image,
    sd_img_gen_params_t &gen) {
    if (!mask_image.pixels.empty()) {
        gen.mask_image = mask_image.view();
    }
}

bool verify_inpaint_wiring(
    const StableDiffusionExecutionContract &contract,
    const sd_img_gen_params_t &gen,
    bool &mask_image_wired_out,
    std::string &error_field,
    std::string &error_message) {
    const bool uses_mask = task_uses_mask_image(contract);
    mask_image_wired_out = uses_mask &&
            gen.mask_image.data != nullptr &&
            gen.mask_image.width > 0u &&
            gen.mask_image.height > 0u;
    if (uses_mask != mask_image_wired_out) {
        error_field = "maskImagePath";
        error_message = "the prepared mask image was not wired into native denoise-mask generation";
        return false;
    }
    return true;
}

void populate_inpaint_effective_json(
    nlohmann::json &native_effective,
    bool mask_image_wired,
    const LoadedInputImage &mask_image) {
    native_effective["maskImagePath"] = mask_image_wired ? mask_image.canonical_path : "";
    native_effective["maskImageExecutionCount"] = mask_image_wired ? 1 : 0;
    native_effective["maskImageSha256"] = mask_image.sha256;
}

void populate_inpaint_response_json(
    nlohmann::json &out,
    bool mask_image_wired,
    const LoadedInputImage &mask_image) {
    out["maskImagePath"] = mask_image_wired ? mask_image.canonical_path : "";
    out["maskImageExecutionCount"] = mask_image_wired ? 1 : 0;
    out["maskImageSha256"] = mask_image.sha256;
    out["maskImageSourceWidth"] = mask_image.source_width;
    out["maskImageSourceHeight"] = mask_image.source_height;
    out["maskImageSourceChannels"] = mask_image.source_channels;
    out["maskImageWidth"] = mask_image.width;
    out["maskImageHeight"] = mask_image.height;
    out["maskImageChannels"] = mask_image.channels;
    out["maskImageExifOrientation"] = mask_image.exif_orientation;
}

void expand_mask_region(std::vector<uint8_t> &mask,
                        uint32_t width,
                        uint32_t height,
                        int radius) {
    if (mask.empty() || radius <= 0 || width == 0u || height == 0u) {
        return;
    }
    const std::vector<uint8_t> original = mask;
    const int w = static_cast<int>(width);
    const int h = static_cast<int>(height);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            if (original[static_cast<size_t>(y * w + x)] > 128u) {
                const int y_min = std::max(0, y - radius);
                const int y_max = std::min(h - 1, y + radius);
                const int x_min = std::max(0, x - radius);
                const int x_max = std::min(w - 1, x + radius);
                for (int ny = y_min; ny <= y_max; ++ny) {
                    for (int nx = x_min; nx <= x_max; ++nx) {
                        mask[static_cast<size_t>(ny * w + nx)] = 255u;
                    }
                }
            }
        }
    }
}

void feather_mask_edges(std::vector<uint8_t> &mask,
                        uint32_t width,
                        uint32_t height,
                        int radius) {
    if (mask.empty() || radius <= 0 || width == 0u || height == 0u) {
        return;
    }
    const int w = static_cast<int>(width);
    const int h = static_cast<int>(height);
    std::vector<uint8_t> temp = mask;

    // Horizontal box pass
    for (int y = 0; y < h; ++y) {
        int sum = 0;
        int count = 0;
        for (int x = 0; x <= std::min(radius, w - 1); ++x) {
            sum += mask[static_cast<size_t>(y * w + x)];
            count++;
        }
        for (int x = 0; x < w; ++x) {
            temp[static_cast<size_t>(y * w + x)] = static_cast<uint8_t>(sum / count);
            const int next_add = x + radius + 1;
            if (next_add < w) {
                sum += mask[static_cast<size_t>(y * w + next_add)];
                count++;
            }
            const int prev_sub = x - radius;
            if (prev_sub >= 0) {
                sum -= mask[static_cast<size_t>(y * w + prev_sub)];
                count--;
            }
        }
    }

    // Vertical box pass
    for (int x = 0; x < w; ++x) {
        int sum = 0;
        int count = 0;
        for (int y = 0; y <= std::min(radius, h - 1); ++y) {
            sum += temp[static_cast<size_t>(y * w + x)];
            count++;
        }
        for (int y = 0; y < h; ++y) {
            mask[static_cast<size_t>(y * w + x)] = static_cast<uint8_t>(sum / count);
            const int next_add = y + radius + 1;
            if (next_add < h) {
                sum += temp[static_cast<size_t>(next_add * w + x)];
                count++;
            }
            const int prev_sub = y - radius;
            if (prev_sub >= 0) {
                sum -= temp[static_cast<size_t>(prev_sub * w + x)];
                count--;
            }
        }
    }
}

void blend_inpaint_composite(uint8_t *target,
                             const uint8_t *original,
                             const uint8_t *inpaint,
                             const uint8_t *mask,
                             uint32_t width,
                             uint32_t height,
                             uint32_t channels) {
    if (target == nullptr || original == nullptr || inpaint == nullptr || mask == nullptr) {
        return;
    }
    const size_t total_pixels = static_cast<size_t>(width) * static_cast<size_t>(height);
    for (size_t i = 0; i < total_pixels; ++i) {
        const float alpha = static_cast<float>(mask[i]) / 255.0f;
        const float inv_alpha = 1.0f - alpha;
        const size_t pixel_offset = i * channels;
        for (uint32_t c = 0; c < channels; ++c) {
            const float blended = inv_alpha * static_cast<float>(original[pixel_offset + c]) +
                                  alpha * static_cast<float>(inpaint[pixel_offset + c]);
            target[pixel_offset + c] = static_cast<uint8_t>(std::clamp(blended, 0.0f, 255.0f));
        }
    }
}

namespace {

struct FloatPlane {
    uint32_t channels = 0u;
    uint32_t width = 0u;
    uint32_t height = 0u;
    std::vector<float> data;
};

FloatPlane pyr_downsample(const FloatPlane &input) {
    static constexpr float kKernel[5] = {
        1.0f / 16.0f, 4.0f / 16.0f, 6.0f / 16.0f, 4.0f / 16.0f, 1.0f / 16.0f
    };
    const uint32_t out_w = std::max(1u, input.width / 2u);
    const uint32_t out_h = std::max(1u, input.height / 2u);
    FloatPlane horiz{input.channels, out_w, input.height,
                     std::vector<float>(static_cast<size_t>(input.channels) * out_w * input.height, 0.0f)};
    FloatPlane out{input.channels, out_w, out_h,
                   std::vector<float>(static_cast<size_t>(input.channels) * out_w * out_h, 0.0f)};
    const size_t in_plane = static_cast<size_t>(input.width) * input.height;
    const size_t h_plane = static_cast<size_t>(out_w) * input.height;
    const size_t out_plane = static_cast<size_t>(out_w) * out_h;
    for (uint32_t c = 0u; c < input.channels; ++c) {
        const float *in_c = input.data.data() + static_cast<size_t>(c) * in_plane;
        float *h_c = horiz.data.data() + static_cast<size_t>(c) * h_plane;
        float *out_c = out.data.data() + static_cast<size_t>(c) * out_plane;
        for (uint32_t y = 0u; y < input.height; ++y) {
            const float *row = in_c + static_cast<size_t>(y) * input.width;
            float *hrow = h_c + static_cast<size_t>(y) * out_w;
            for (uint32_t x = 0u; x < out_w; ++x) {
                float sum = 0.0f;
                const int cx = static_cast<int>(x * 2u);
                for (int k = -2; k <= 2; ++k) {
                    const int sx = std::clamp(cx + k, 0, static_cast<int>(input.width) - 1);
                    sum += row[sx] * kKernel[k + 2];
                }
                hrow[x] = sum;
            }
        }
        for (uint32_t y = 0u; y < out_h; ++y) {
            const int cy = static_cast<int>(y * 2u);
            float *orow = out_c + static_cast<size_t>(y) * out_w;
            for (uint32_t x = 0u; x < out_w; ++x) {
                float sum = 0.0f;
                for (int k = -2; k <= 2; ++k) {
                    const int sy = std::clamp(cy + k, 0, static_cast<int>(input.height) - 1);
                    sum += h_c[static_cast<size_t>(sy) * out_w + x] * kKernel[k + 2];
                }
                orow[x] = sum;
            }
        }
    }
    return out;
}

FloatPlane pyr_upsample(const FloatPlane &input, uint32_t dst_w, uint32_t dst_h) {
    static constexpr float kKernel[5] = {
        1.0f / 16.0f, 4.0f / 16.0f, 6.0f / 16.0f, 4.0f / 16.0f, 1.0f / 16.0f
    };
    FloatPlane horiz{input.channels, dst_w, input.height,
                     std::vector<float>(static_cast<size_t>(input.channels) * dst_w * input.height, 0.0f)};
    FloatPlane out{input.channels, dst_w, dst_h,
                   std::vector<float>(static_cast<size_t>(input.channels) * dst_w * dst_h, 0.0f)};
    const size_t in_plane = static_cast<size_t>(input.width) * input.height;
    const size_t h_plane = static_cast<size_t>(dst_w) * input.height;
    const size_t out_plane = static_cast<size_t>(dst_w) * dst_h;
    for (uint32_t c = 0u; c < input.channels; ++c) {
        const float *in_c = input.data.data() + static_cast<size_t>(c) * in_plane;
        float *h_c = horiz.data.data() + static_cast<size_t>(c) * h_plane;
        float *out_c = out.data.data() + static_cast<size_t>(c) * out_plane;
        for (uint32_t y = 0u; y < input.height; ++y) {
            const float *row = in_c + static_cast<size_t>(y) * input.width;
            float *hrow = h_c + static_cast<size_t>(y) * dst_w;
            for (uint32_t x = 0u; x < dst_w; ++x) {
                float sum = 0.0f;
                for (int k = -2; k <= 2; ++k) {
                    const int num = static_cast<int>(x) - k;
                    if ((num & 1) == 0) {
                        const int sx = std::clamp(num / 2, 0, static_cast<int>(input.width) - 1);
                        sum += row[sx] * (kKernel[k + 2] * 2.0f);
                    }
                }
                hrow[x] = sum;
            }
        }
        for (uint32_t y = 0u; y < dst_h; ++y) {
            float *orow = out_c + static_cast<size_t>(y) * dst_w;
            for (uint32_t x = 0u; x < dst_w; ++x) {
                float sum = 0.0f;
                for (int k = -2; k <= 2; ++k) {
                    const int num = static_cast<int>(y) - k;
                    if ((num & 1) == 0) {
                        const int sy = std::clamp(num / 2, 0, static_cast<int>(input.height) - 1);
                        sum += h_c[static_cast<size_t>(sy) * dst_w + x] * (kKernel[k + 2] * 2.0f);
                    }
                }
                orow[x] = sum;
            }
        }
    }
    return out;
}

} // namespace

bool blend_inpaint_laplacian(std::vector<uint8_t> &generated,
                             uint32_t width,
                             uint32_t height,
                             uint32_t gen_channels,
                             const uint8_t *original,
                             uint32_t orig_channels,
                             const uint8_t *mask_gray) {
    if (width == 0u || height == 0u ||
        (gen_channels != 3u && gen_channels != 4u) ||
        (orig_channels != 3u && orig_channels != 4u) ||
        original == nullptr || mask_gray == nullptr) {
        return false;
    }
    const size_t plane = static_cast<size_t>(width) * static_cast<size_t>(height);
    if (generated.size() != plane * gen_channels) {
        return false;
    }

    FloatPlane gen_base{3u, width, height, std::vector<float>(3u * plane)};
    FloatPlane orig_base{3u, width, height, std::vector<float>(3u * plane)};
    FloatPlane mask_base{1u, width, height, std::vector<float>(plane)};
    for (size_t i = 0; i < plane; ++i) {
        mask_base.data[i] = std::clamp(static_cast<float>(mask_gray[i]) / 255.0f, 0.0f, 1.0f);
        for (uint32_t c = 0u; c < 3u; ++c) {
            gen_base.data[static_cast<size_t>(c) * plane + i] =
                static_cast<float>(generated[i * gen_channels + c]) / 127.5f - 1.0f;
            orig_base.data[static_cast<size_t>(c) * plane + i] =
                static_cast<float>(original[i * orig_channels + c]) / 127.5f - 1.0f;
        }
    }

    const int min_side = static_cast<int>(std::min(width, height));
    const int levels = (min_side >= 8)
        ? std::clamp(static_cast<int>(std::floor(std::log2(static_cast<double>(min_side)))) - 3, 2, 4)
        : 1;
    if (levels <= 1) {
        for (size_t i = 0; i < plane; ++i) {
            const float m = mask_base.data[i];
            const float inv_m = 1.0f - m;
            for (uint32_t c = 0u; c < 3u; ++c) {
                const float v = (orig_base.data[c * plane + i] * inv_m +
                                 gen_base.data[c * plane + i] * m + 1.0f) * 127.5f;
                generated[i * gen_channels + c] =
                    static_cast<uint8_t>(std::clamp(std::lround(v), 0L, 255L));
            }
            if (gen_channels == 4u) {
                const float orig_a = orig_channels == 4u ? static_cast<float>(original[i * 4u + 3u]) : 255.0f;
                const float a = m * static_cast<float>(generated[i * 4u + 3u]) + inv_m * orig_a;
                generated[i * 4u + 3u] = static_cast<uint8_t>(std::clamp(std::lround(a), 0L, 255L));
            }
        }
        return true;
    }

    std::vector<FloatPlane> gen_pyr;
    std::vector<FloatPlane> orig_pyr;
    std::vector<FloatPlane> mask_pyr;
    gen_pyr.reserve(static_cast<size_t>(levels));
    orig_pyr.reserve(static_cast<size_t>(levels));
    mask_pyr.reserve(static_cast<size_t>(levels));
    gen_pyr.push_back(std::move(gen_base));
    orig_pyr.push_back(std::move(orig_base));
    mask_pyr.push_back(std::move(mask_base));
    for (int lvl = 1; lvl < levels; ++lvl) {
        gen_pyr.push_back(pyr_downsample(gen_pyr.back()));
        orig_pyr.push_back(pyr_downsample(orig_pyr.back()));
        mask_pyr.push_back(pyr_downsample(mask_pyr.back()));
    }

    FloatPlane blended = orig_pyr.back();
    {
        const FloatPlane &gt = gen_pyr.back();
        const FloatPlane &mt = mask_pyr.back();
        const size_t top_plane = static_cast<size_t>(blended.width) * blended.height;
        for (uint32_t c = 0u; c < 3u; ++c) {
            for (size_t i = 0; i < top_plane; ++i) {
                const float m = std::clamp(mt.data[i], 0.0f, 1.0f);
                const size_t idx = static_cast<size_t>(c) * top_plane + i;
                blended.data[idx] = blended.data[idx] * (1.0f - m) + gt.data[idx] * m;
            }
        }
    }

    for (int lvl = levels - 2; lvl >= 0; --lvl) {
        const FloatPlane &g_cur = gen_pyr[static_cast<size_t>(lvl)];
        const FloatPlane &o_cur = orig_pyr[static_cast<size_t>(lvl)];
        const FloatPlane &m_cur = mask_pyr[static_cast<size_t>(lvl)];
        FloatPlane up_acc = pyr_upsample(blended, g_cur.width, g_cur.height);
        FloatPlane up_gen = pyr_upsample(gen_pyr[static_cast<size_t>(lvl + 1)], g_cur.width, g_cur.height);
        FloatPlane up_orig = pyr_upsample(orig_pyr[static_cast<size_t>(lvl + 1)], o_cur.width, o_cur.height);
        const size_t cur_plane = static_cast<size_t>(g_cur.width) * g_cur.height;
        for (uint32_t c = 0u; c < 3u; ++c) {
            for (size_t i = 0; i < cur_plane; ++i) {
                const float m = std::clamp(m_cur.data[i], 0.0f, 1.0f);
                const size_t idx = static_cast<size_t>(c) * cur_plane + i;
                const float lap_gen = g_cur.data[idx] - up_gen.data[idx];
                const float lap_orig = o_cur.data[idx] - up_orig.data[idx];
                up_acc.data[idx] += lap_orig * (1.0f - m) + lap_gen * m;
            }
        }
        blended = std::move(up_acc);
    }

    for (size_t i = 0; i < plane; ++i) {
        for (uint32_t c = 0u; c < 3u; ++c) {
            const float v = (blended.data[static_cast<size_t>(c) * plane + i] + 1.0f) * 127.5f;
            generated[i * gen_channels + c] =
                static_cast<uint8_t>(std::clamp(std::lround(v), 0L, 255L));
        }
        if (gen_channels == 4u) {
            const float m = std::clamp(mask_pyr.front().data[i], 0.0f, 1.0f);
            const float orig_a = orig_channels == 4u ? static_cast<float>(original[i * 4u + 3u]) : 255.0f;
            const float a = m * static_cast<float>(generated[i * 4u + 3u]) + (1.0f - m) * orig_a;
            generated[i * 4u + 3u] = static_cast<uint8_t>(std::clamp(std::lround(a), 0L, 255L));
        }
    }
    return true;
}

} // namespace sd
} // namespace mca
