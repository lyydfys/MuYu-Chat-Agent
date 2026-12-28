#!/usr/bin/env bash
# Reproducible ARM64 engine build script for MCA:
#   - MIT happyyzy/stable-diffusion.cpp @ 417f7cc2c630f6034e3944f8f95289b1c8cae238
#   - MIT happyyzy/ggml                 @ d511d8b00e59fb42e11ead7f630605ed33fb8c40
#   - Builds stripped libstable-diffusion.so (Hexagon HTP + Adreno OpenCL + KleidiAI CPU),
#     libmca_wan.so, libmca_dit.so, and HTP skels libggml-htp-mca-v{73,75,79,81,85}.so,
#     plus libggml-htp-sd-v85.so for legacy core:sd-native Hexagon fallback.
set -euo pipefail
export PATH="/root/.local/bin:$HOME/.local/bin:$PATH"

REPO_ROOT="${REPO_ROOT:-/mnt/e/MAC}"
UPSTREAM_CACHE="${UPSTREAM_CACHE:-$REPO_ROOT/.dsh-tmp/upstream-hy}"
NDK_ROOT="${NDK_ROOT:-/mnt/e/tools/ndk-linux/android-ndk-r29}"
HEXAGON_SDK_REAL="${HEXAGON_SDK_REAL:-/mnt/e/tools/hexagon-sdk-extract/6.7.0.0}"
HEXAGON_TOOLS_VER="${HEXAGON_TOOLS_VER:-21.0.04}"
WORK_DIR="${WORK_DIR:-$HOME/mca-dit-wan-build}"
JOBS="${JOBS:-4}"

SDCPP_SRC="$UPSTREAM_CACHE/sdcpp-417f7cc"
GGML_SRC="$UPSTREAM_CACHE/ggml-d511d8b0"

if [[ ! -d "$NDK_ROOT/toolchains" ]]; then
  echo "ERROR: Missing Android NDK at $NDK_ROOT" >&2
  exit 1
fi
if [[ ! -x "$HEXAGON_SDK_REAL/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VER/Tools/bin/hexagon-clang" ]]; then
  echo "ERROR: Missing Hexagon compiler $HEXAGON_TOOLS_VER under $HEXAGON_SDK_REAL" >&2
  exit 1
fi

if [[ "${REUSE_SDCPP_BUILD:-0}" != "1" || ! -f "$WORK_DIR/build-sdcpp/bin/libstable-diffusion.so" || ! -f "$WORK_DIR/src/sdcpp/include/stable-diffusion.h" ]]; then
  if [[ ! -d "$SDCPP_SRC/src" || ! -d "$GGML_SRC/src" ]]; then
    echo "ERROR: Missing cached MIT upstream sources under $UPSTREAM_CACHE" >&2
    exit 1
  fi
  rm -rf "$WORK_DIR"
  mkdir -p "$WORK_DIR/src" "$WORK_DIR/build-sdcpp" "$WORK_DIR/build-dit" "$WORK_DIR/out/arm64-v8a" "$WORK_DIR/shadow-sdk"

  echo "[1/7] Copying upstream MIT sources to fast build volume..."
cp -a "$SDCPP_SRC" "$WORK_DIR/src/sdcpp"
rm -rf "$WORK_DIR/src/sdcpp/ggml"
cp -a "$GGML_SRC" "$WORK_DIR/src/sdcpp/ggml"

# Remove any stale git metadata before patching deterministically
rm -rf "$WORK_DIR/src/sdcpp/.git" "$WORK_DIR/src/sdcpp/ggml/.git"

echo "[2/7] Setting up fast Hexagon SDK shadow root (19.0.04 -> $HEXAGON_TOOLS_VER, native qaic)..."
for entry in "$HEXAGON_SDK_REAL/"*; do
  base=$(basename "$entry")
  if [[ "$base" != "tools" ]]; then
    ln -sf "$entry" "$WORK_DIR/shadow-sdk/$base"
  fi
done
mkdir -p "$WORK_DIR/shadow-sdk/tools/HEXAGON_Tools"
for entry in "$HEXAGON_SDK_REAL/tools/"*; do
  base=$(basename "$entry")
  if [[ "$base" != "HEXAGON_Tools" ]]; then
    ln -sf "$entry" "$WORK_DIR/shadow-sdk/tools/$base"
  fi
done
ln -sf "$HEXAGON_SDK_REAL/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VER" "$WORK_DIR/shadow-sdk/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VER"
ln -sf "$HEXAGON_SDK_REAL/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VER" "$WORK_DIR/shadow-sdk/tools/HEXAGON_Tools/19.0.04"
chmod +x "$HEXAGON_SDK_REAL/ipc/fastrpc/qaic/bin/qaic" || true

export HEXAGON_SDK_ROOT="$WORK_DIR/shadow-sdk"
export HEXAGON_TOOLS_ROOT="$HEXAGON_SDK_REAL/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VER"

echo "[3/7] Applying MCA Wan + DiT + Hexagon + OpenCL patches cleanly..."
PATCH_DIR="$REPO_ROOT/docs/proposals/mca-native-video-workflow-v1/patches"
cd "$WORK_DIR/src/sdcpp"

for p in \
  0003-vae-temporal-tile-sink-interface.patch \
  0004-wan-vae-chunk-streaming-decode.patch \
  0005-engine-decode-first-stage-sink.patch \
  0006-video-pipeline-streaming-sink.patch \
  0007-public-generate-video-streaming.patch \
  0009-dump-final-latent.patch \
  0010-tensor-stage-probe.patch \
  0014-sampling-progress-every-step.patch \
  0016-wan-vae-cache-carry.patch \
  0018-umt5-embedding-cache.patch \
  0019-release-dit-before-vae-decode.patch \
  0020-htp-drv-quiet-rpcmem2-log.patch \
  0021-sd-cache-env-override.patch \
  0029-qwen21-mark-graph-cut.patch; do
  if patch -p1 --dry-run -s < "$PATCH_DIR/$p" >/dev/null 2>&1; then
    patch -p1 -s < "$PATCH_DIR/$p"
    echo "  applied $p"
  fi
done

python3 - "$WORK_DIR/src/sdcpp" "$REPO_ROOT" << 'PYEOF'
import pathlib, sys

sdcpp = pathlib.Path(sys.argv[1])
repo = pathlib.Path(sys.argv[2])
ggml = sdcpp / "ggml"

# 1. ggml 5D GGUF patch (0001)
gguf_path = ggml / "src/gguf.cpp"
gguf = gguf_path.read_text()
old_gguf = """            uint32_t n_dims = 0;
            ok = ok && gr.read(n_dims);
            if (n_dims > GGML_MAX_DIMS) {
                GGML_LOG_ERROR("%s: tensor '%s' has invalid number of dimensions: %" PRIu32 " > %" PRIu32 "\\n",
                    __func__, info.t.name, n_dims, GGML_MAX_DIMS);
                ok = false;
                break;
            }
            for (uint32_t j = 0; ok && j < GGML_MAX_DIMS; ++j) {
                info.t.ne[j] = 1;
                if (j < n_dims) {
                    ok = ok && gr.read(info.t.ne[j]);
                }

                // check that all ne are non-negative
                if (info.t.ne[j] < 0) {
                    GGML_LOG_ERROR("%s: tensor '%s' dimension %" PRIu32 " has invalid number of elements: %" PRIi64 " < 0\\n",
                        __func__, info.t.name, j, info.t.ne[j]);
                    ok = false;
                    break;
                }
            }"""
new_gguf = """            uint32_t n_dims = 0;
            ok = ok && gr.read(n_dims);
            {
                const uint32_t n_dims_raw = n_dims;
                uint64_t raw[8] = {1,1,1,1,1,1,1,1};
                if (n_dims_raw > 8) {
                    GGML_LOG_ERROR("%s: tensor '%s' has unsupported number of dimensions: %u\\n", __func__, info.t.name, n_dims_raw);
                    ok = false;
                    break;
                }
                for (uint32_t j = 0; ok && j < n_dims_raw; ++j) {
                    ok = ok && gr.read(raw[j]);
                }
                if (!ok) { break; }
                for (int j = 0; j < GGML_MAX_DIMS; ++j) { info.t.ne[j] = 1; }
                for (uint32_t j = 0; j < n_dims_raw; ++j) {
                    if (j < (uint32_t)(GGML_MAX_DIMS - 1)) { info.t.ne[j] = (int64_t) raw[j]; }
                    else { info.t.ne[GGML_MAX_DIMS - 1] *= (int64_t) raw[j]; }
                }
                for (int j = 0; j < GGML_MAX_DIMS; ++j) {
                    if (info.t.ne[j] < 0) {
                        GGML_LOG_ERROR("%s: tensor '%s' dimension %d has invalid number of elements: %" PRIi64 " < 0\\n",
                            __func__, info.t.name, j, info.t.ne[j]);
                        ok = false;
                        break;
                    }
                }
            }"""
assert old_gguf in gguf, "gguf.cpp anchor missing"
gguf_path.write_text(gguf.replace(old_gguf, new_gguf, 1))
print("  patched gguf.cpp (5D GGUF support)")

# 2. ggml-hexagon.cpp: MCA_HTP_SKEL_NAME + opt_arch > 85 + partial broadcast rejection (0011)
hex_cpp_path = ggml / "src/ggml-hexagon/ggml-hexagon.cpp"
hex_cpp = hex_cpp_path.read_text()
old_uri = 'snprintf(htp_uri, sizeof(htp_uri), "file:///libggml-htp-v%u.so?htp_iface_skel_handle_invoke&_modver=1.0", opt_arch);'
new_uri = '''const char * skel_base_env = getenv("MCA_HTP_SKEL_NAME");
        const char * skel_base = (skel_base_env != nullptr && skel_base_env[0] != '\\0') ? skel_base_env : "libggml-htp-mca";
        snprintf(htp_uri, sizeof(htp_uri), "file:///%s-v%u.so?htp_iface_skel_handle_invoke&_modver=1.0", skel_base, opt_arch);'''
assert old_uri in hex_cpp, "htp_uri anchor missing"
hex_cpp = hex_cpp.replace(old_uri, new_uri, 1)

old_cap = """            } else if (opt_arch > 81) {
                GGML_LOG_WARN("ggml-hex: Hexagon arch v%d is over supported range, capping at v81\\n", opt_arch);
                opt_arch = 81;"""
new_cap = """            } else if (opt_arch > 85) {
                GGML_LOG_WARN("ggml-hex: Hexagon arch v%d is over supported range, capping at v85\\n", opt_arch);
                opt_arch = 85;"""
assert old_cap in hex_cpp, "opt_arch cap anchor missing"
hex_cpp = hex_cpp.replace(old_cap, new_cap, 1)

old_bcast = """    if (!ggml_are_same_shape(src0, dst)) {
        return false;
    }
    if (!ggml_can_repeat(src1, src0) ||
        (ggml_is_permuted(src1) && !ggml_is_contiguous(src1))) {
        return false;
    }

    return true;

    GGML_UNUSED(sess);"""
new_bcast = """    if (!ggml_are_same_shape(src0, dst)) {
        return false;
    }
    if (!ggml_can_repeat(src1, src0) ||
        (ggml_is_permuted(src1) && !ggml_is_contiguous(src1))) {
        return false;
    }
    if (!ggml_are_same_shape(src0, src1) &&
        !(src1->ne[1] == 1 && src1->ne[2] == 1 && src1->ne[3] == 1)) {
        return false;
    }

    return true;

    GGML_UNUSED(sess);"""
assert old_bcast in hex_cpp, "partial broadcast anchor missing"
hex_cpp = hex_cpp.replace(old_bcast, new_bcast, 1)
hex_cpp_path.write_text(hex_cpp)
print("  patched ggml-hexagon.cpp (MCA_HTP_SKEL_NAME + v85 + partial broadcast)")

# 3. ggml-hexagon CMakeLists.txt + htp/CMakeLists.txt (toolv21 + v85 + SONAME)
hex_cm_path = ggml / "src/ggml-hexagon/CMakeLists.txt"
hex_cm = hex_cm_path.read_text()
hex_cm = hex_cm.replace("libggml-htp-${V}.so", "libggml-htp-mca-${V}.so")
hex_cm = hex_cm.replace('-DPREBUILT_LIB_DIR="toolv19_${V}"', '-DPREBUILT_LIB_DIR="toolv21_${V}"')
hex_cm = hex_cm.replace("build_htp_skel(v81)\n", "build_htp_skel(v81)\nbuild_htp_skel(v85)\n")
assert "libggml-htp-mca-${V}.so" in hex_cm, "hex_cm soname anchor missing"
assert "build_htp_skel(v85)" in hex_cm, "hex_cm v85 anchor missing"
hex_cm_path.write_text(hex_cm)

htp_cm_path = ggml / "src/ggml-hexagon/htp/CMakeLists.txt"
htp_cm = htp_cm_path.read_text()
htp_cm = htp_cm.replace("set(HTP_LIB ggml-htp-${DSP_VERSION})", "set(HTP_LIB ggml-htp-mca-${DSP_VERSION})")
assert "ggml-htp-mca-${DSP_VERSION}" in htp_cm, "htp_cm lib name anchor missing"
htp_cm_path.write_text(htp_cm)

# 4. htp/cpy-ops.c hex_l2flush
cpy_path = ggml / "src/ggml-hexagon/htp/cpy-ops.c"
cpy = cpy_path.read_text()
old_cpy = "    dma_queue * q = octx->ctx->dma[0];"
new_cpy = "    hex_l2flush((void *) src0->data, src0->size);\n    hex_l2flush((void *) dst->data, dst->size);\n\n    dma_queue * q = octx->ctx->dma[0];"
assert old_cpy in cpy, "cpy-ops anchor missing"
cpy_path.write_text(cpy.replace(old_cpy, new_cpy, 1))
print("  patched ggml-hexagon CMake & cpy-ops hex_l2flush")

# 5. OpenCL runtime dlopen dispatch inside ggml-opencl
ocl_cm_path = ggml / "src/ggml-opencl/CMakeLists.txt"
ocl_cm = ocl_cm_path.read_text()
# Copy mca_opencl_dispatch.cpp + mca_opencl_driver.hpp + sd_opencl_compat.h
for fn in ["mca_opencl_dispatch.cpp", "mca_opencl_driver.hpp"]:
    (ggml / "src/ggml-opencl" / fn).write_text((repo / "core/native/src/main/cpp" / fn).read_text())
(ggml / "src/ggml-opencl/sd_opencl_compat.h").write_text((repo / "core/sd-native/src/main/cpp/mca/sd/sd_opencl_compat.h").read_text())
old_ocl_target = """ggml_add_backend_library(${TARGET_NAME}
                         ggml-opencl.cpp
                         cl-program-cache.cpp
                         cl-program-cache.h
                         ../../include/ggml-opencl.h)"""
new_ocl_target = """ggml_add_backend_library(${TARGET_NAME}
                         ggml-opencl.cpp
                         cl-program-cache.cpp
                         cl-program-cache.h
                         mca_opencl_dispatch.cpp
                         ../../include/ggml-opencl.h)
set_source_files_properties(ggml-opencl.cpp PROPERTIES COMPILE_OPTIONS "-include;${CMAKE_CURRENT_SOURCE_DIR}/sd_opencl_compat.h")
target_link_libraries(${TARGET_NAME} PRIVATE dl)
target_link_options(${TARGET_NAME} PRIVATE "-Wl,-Bsymbolic-functions")"""
assert old_ocl_target in ocl_cm, "ggml-opencl target anchor missing"
ocl_cm_path.write_text(ocl_cm.replace(old_ocl_target, new_ocl_target, 1))
print("  patched ggml-opencl for dynamic Android OpenCL dispatch")

# 6. Legacy SD-native HTP v85 skel source preparation happens directly below in step [6/7].

# 7. sdcpp downsample2 + HMX warning + wan_vae tile memory release (0012/0013)
block_hpp_path = sdcpp / "src/model/common/block.hpp"
block_hpp = block_hpp_path.read_text()
old_ds = """        if (vae_downsample) {
            auto conv = std::dynamic_pointer_cast<Conv2d>(blocks["conv"]);

            x = ggml_ext_pad(ctx->ggml_ctx, x, 1, 1, 0, 0, ctx->circular_x_enabled, ctx->circular_y_enabled);
            x = conv->forward(ctx, x);"""
new_ds = """        if (vae_downsample) {
            auto conv = std::dynamic_pointer_cast<Conv2d>(blocks["conv"]);
            if (ggml_tensor* out = conv->try_forward_downsample2(ctx, x)) {
                return out;
            }
            x = ggml_ext_pad(ctx->ggml_ctx, x, 1, 1, 0, 0, ctx->circular_x_enabled, ctx->circular_y_enabled);
            x = conv->forward(ctx, x);"""
assert old_ds in block_hpp, "block.hpp downsample anchor missing"
block_hpp_path.write_text(block_hpp.replace(old_ds, new_ds, 1))

ggml_blk_path = sdcpp / "src/model/common/ggml_block.hpp"
ggml_blk = ggml_blk_path.read_text()
old_conv_fb = """        return ggml_ext_conv_2d(ctx->ggml_ctx,
                                x,
                                w,"""
new_conv_fb = """        warn_if_hmx_weight_fallback(ctx);
        return ggml_ext_conv_2d(ctx->ggml_ctx,
                                x,
                                w,"""
assert old_conv_fb in ggml_blk, "ggml_block conv fallback anchor missing"
ggml_blk = ggml_blk.replace(old_conv_fb, new_conv_fb, 1)

old_upscale_check = """    bool supports_upscale(GGMLRunnerContext* ctx,
                          ggml_tensor* x,
                          int upscale_factor) {
        return try_forward_upscale(ctx, x, upscale_factor) != nullptr;
    }"""
new_upscale_check = """    bool supports_upscale(GGMLRunnerContext* ctx,
                          ggml_tensor* x,
                          int upscale_factor) {
        return try_forward_upscale(ctx, x, upscale_factor) != nullptr;
    }

    ggml_tensor* try_forward_downsample2(GGMLRunnerContext* ctx, ggml_tensor* x) {
        const int64_t W = x->ne[0];
        const int64_t H = x->ne[1];
        if (!bias || !ctx->conv2d_direct_enabled || ctx->backend == nullptr ||
            ctx->weight_adapter || ctx->circular_x_enabled ||
            ctx->circular_y_enabled || scale != 1.f ||
            kernel_size != std::make_pair(3, 3) || stride != std::make_pair(2, 2) ||
            padding != std::make_pair(0, 0) || dilation != std::make_pair(1, 1) ||
            W % 2 != 0 || H % 2 != 0) {
            return nullptr;
        }
        ggml_tensor* full = ggml_conv_2d_direct_bias(
            ctx->ggml_ctx, params["weight"], x, params["bias"], 1, 1, 1, 1, 1, 1);
        if (!ggml_backend_supports_op(ctx->backend, full)) {
            return nullptr;
        }
        const int64_t C = full->ne[2];
        const int64_t N = full->ne[3];
        const size_t es = ggml_element_size(full);
        full = ggml_reshape_4d(ctx->ggml_ctx, full, 2, W / 2, 2, (H / 2) * C * N);
        ggml_tensor* out = ggml_view_4d(ctx->ggml_ctx, full,
                                        1, W / 2, 1, (H / 2) * C * N,
                                        2 * es, W * es, 2 * W * es, es + W * es);
        out = ggml_cont(ctx->ggml_ctx, out);
        return ggml_reshape_4d(ctx->ggml_ctx, out, W / 2, H / 2, C, N);
    }"""
assert old_upscale_check in ggml_blk, "ggml_block supports_upscale anchor missing"
ggml_blk = ggml_blk.replace(old_upscale_check, new_upscale_check, 1)

old_priv = """private:
    ggml_tensor* try_forward_upscale(GGMLRunnerContext* ctx,"""
new_priv = """private:
    void warn_if_hmx_weight_fallback(GGMLRunnerContext* ctx) {
        static bool warned = false;
        if (warned || ctx->backend == nullptr) return;
        const bool hmx_shape = (kernel_size == std::make_pair(1, 1) || kernel_size == std::make_pair(3, 3)) &&
            in_channels % 32 == 0;
        const char* name = ggml_backend_name(ctx->backend);
        if (hmx_shape && name != nullptr && std::string(name).rfind("HTP", 0) == 0) {
            warned = true;
            LOG_ERROR("%s: conv (k=%dx%d s=%dx%d p=%dx%d) falls back from HMX direct kernel; weights are repacked",
                      prefix.c_str(), kernel_size.first, kernel_size.second,
                      stride.first, stride.second, padding.first, padding.second);
        }
    }

    ggml_tensor* try_forward_upscale(GGMLRunnerContext* ctx,"""
assert old_priv in ggml_blk, "ggml_block private anchor missing"
ggml_blk = ggml_blk.replace(old_priv, new_priv, 1)
ggml_blk_path.write_text(ggml_blk)
print("  patched block.hpp + ggml_block.hpp (try_forward_downsample2)")
PYEOF

if [[ -f "$UPSTREAM_CACHE/kleidiai-v1.24.0-src.tar.gz" ]]; then
  echo "  extracting cached offline KleidiAI v1.24.0..."
  mkdir -p "$WORK_DIR/kleidiai-src"
  tar -xzf "$UPSTREAM_CACHE/kleidiai-v1.24.0-src.tar.gz" -C "$WORK_DIR/kleidiai-src" --strip-components=1
fi

echo "[4/7] Building libstable-diffusion.so + HTP skels v73..v85..."
KLEIDIAI_CMAKE_ARG=""
if [[ -f "$WORK_DIR/kleidiai-src/CMakeLists.txt" ]]; then
  KLEIDIAI_CMAKE_ARG="-DFETCHCONTENT_SOURCE_DIR_KLEIDIAI=$WORK_DIR/kleidiai-src"
fi
cmake -S "$WORK_DIR/src/sdcpp" -B "$WORK_DIR/build-sdcpp" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_ROOT/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-29 \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_MODULE_PATH="$REPO_ROOT/core/native/src/main/cpp/cmake" \
  -DMCA_OPENCL_HEADERS_ROOT="$REPO_ROOT/third_party/MNN/3rd_party/OpenCLHeaders" \
  ${KLEIDIAI_CMAKE_ARG} \
  -DSD_BUILD_SHARED_LIBS=ON \
  -DSD_BUILD_EXAMPLES=OFF \
  -DSD_WEBP=OFF \
  -DSD_WEBM=OFF \
  -DSD_OPENCL=ON \
  -DGGML_OPENCL=ON \
  -DGGML_OPENCL_EMBED_KERNELS=ON \
  -DGGML_OPENCL_USE_ADRENO_KERNELS=ON \
  -DGGML_OPENCL_TARGET_VERSION=220 \
  -DGGML_HEXAGON=ON \
  -DPREBUILT_LIB_DIR=android_aarch64 \
  -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" \
  -DHEXAGON_TOOLS_ROOT="$HEXAGON_TOOLS_ROOT" \
  -DGGML_CPU_KLEIDIAI=ON \
  -DGGML_OPENMP=ON \
  -DGGML_LLAMAFILE=OFF \
  -DCMAKE_SHARED_LINKER_FLAGS="-Wl,-s -Wl,--gc-sections"

cmake --build "$WORK_DIR/build-sdcpp" -j "$JOBS" --target stable-diffusion htp-v73 htp-v75 htp-v79 htp-v81 htp-v85
else
  echo "[1-4/7] Reusing freshly compiled libstable-diffusion.so + HTP skels in $WORK_DIR..."
  mkdir -p "$WORK_DIR/build-dit" "$WORK_DIR/out/arm64-v8a"
  export HEXAGON_SDK_ROOT="$WORK_DIR/shadow-sdk"
  export HEXAGON_TOOLS_ROOT="$HEXAGON_SDK_REAL/tools/HEXAGON_Tools/$HEXAGON_TOOLS_VER"
fi

echo "[5/7] Building libmca_dit.so + libmca_wan.so..."
SDCPP_SO="$WORK_DIR/build-sdcpp/bin/libstable-diffusion.so"
cmake -S "$REPO_ROOT/core/sd-native/src/main/cpp/mca/dit" -B "$WORK_DIR/build-dit" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK_ROOT/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-29 \
  -DCMAKE_BUILD_TYPE=Release \
  -DSDCPP_SOURCE_DIR="$WORK_DIR/src/sdcpp" \
  -DSDCPP_LIB_PATH="$SDCPP_SO" \
  -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT"
cmake --build "$WORK_DIR/build-dit" -j "$JOBS" --target mca_dit

CXX_ANDROID="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang++"
CC_ANDROID="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
STRIP_ANDROID="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
READELF_ANDROID="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"

cat > "$WORK_DIR/mca_wan.map" << 'EOF'
{
  global:
    mca_wan_generate_v2;
    mca_wan_abi_version;
  local:
    *;
};
EOF

$CXX_ANDROID -shared -fPIC -O2 -std=c++17 -fvisibility=hidden \
  "$REPO_ROOT/core/sd-native/src/main/cpp/mca/wan/mca_wan_adapter_v2.cpp" \
  -I"$REPO_ROOT/core/sd-native/src/main/cpp/mca/wan" \
  -I"$WORK_DIR/src/sdcpp/include" \
  -I"$WORK_DIR/src/sdcpp/thirdparty" \
  "$SDCPP_SO" -static-libstdc++ -llog -Wl,-soname,libmca_wan.so -Wl,--version-script="$WORK_DIR/mca_wan.map" -Wl,-s \
  -o "$WORK_DIR/out/arm64-v8a/libmca_wan.so"

# Compile-check ABI tests against built shared objects
$CC_ANDROID -O2 -I"$REPO_ROOT/core/sd-native/src/main/cpp/mca/dit" \
  "$REPO_ROOT/core/sd-native/src/main/cpp/mca/dit/mca_dit_abi_test.c" \
  "$WORK_DIR/build-dit/libmca_dit.so" -Wl,-rpath,'$ORIGIN' -o "$WORK_DIR/build-dit/mca_dit_abi_test"
$CC_ANDROID -O2 -I"$REPO_ROOT/core/sd-native/src/main/cpp/mca/wan" \
  "$REPO_ROOT/core/sd-native/src/main/cpp/mca/wan/mca_wan_abi_test.c" \
  "$WORK_DIR/out/arm64-v8a/libmca_wan.so" -Wl,-rpath,'$ORIGIN' -o "$WORK_DIR/out/mca_wan_abi_test"

echo "[6/7] Collecting stripped runtime artifacts & building libggml-htp-sd-v85.so..."
cp -f "$SDCPP_SO" "$WORK_DIR/out/arm64-v8a/libstable-diffusion.so"
cp -f "$WORK_DIR/build-dit/libmca_dit.so" "$WORK_DIR/out/arm64-v8a/libmca_dit.so"
$STRIP_ANDROID --strip-unneeded "$WORK_DIR/out/arm64-v8a/libstable-diffusion.so"
$STRIP_ANDROID --strip-unneeded "$WORK_DIR/out/arm64-v8a/libmca_dit.so"
$STRIP_ANDROID --strip-unneeded "$WORK_DIR/out/arm64-v8a/libmca_wan.so"

for V in v73 v75 v79 v81 v85; do
  SKEL=$(find "$WORK_DIR/build-sdcpp" -name "libggml-htp-mca-${V}.so" | head -n1)
  [[ -n "$SKEL" ]] || { echo "Missing compiled libggml-htp-mca-${V}.so" >&2; exit 1; }
  cp -f "$SKEL" "$WORK_DIR/out/arm64-v8a/libggml-htp-mca-${V}.so"
done

# Build libggml-htp-sd-v85.so from repo third_party ggml HTP source using native qaic
SD_LEGACY_HTP_SRC="$WORK_DIR/src-sd-htp"
SD_LEGACY_HTP_BUILD="$WORK_DIR/build-sd-legacy-v85"
rm -rf "$SD_LEGACY_HTP_SRC" "$SD_LEGACY_HTP_BUILD"
mkdir -p "$SD_LEGACY_HTP_SRC/ggml" "$SD_LEGACY_HTP_BUILD"
cp -a "$REPO_ROOT/third_party/stable-diffusion.cpp/ggml/include" "$SD_LEGACY_HTP_SRC/ggml/"
cp -a "$REPO_ROOT/third_party/stable-diffusion.cpp/ggml/src" "$SD_LEGACY_HTP_SRC/ggml/"
python3 - "$SD_LEGACY_HTP_SRC/ggml/src/ggml-hexagon/htp/CMakeLists.txt" << 'PYEOF'
import pathlib, sys
cm_path = pathlib.Path(sys.argv[1])
cm = cm_path.read_text()
cm = cm.replace("set(HTP_LIB ggml-htp-${DSP_VERSION})", "set(HTP_LIB ggml-htp-sd-${DSP_VERSION})")
cm = cm.replace("set(HTP_HMX_VERSIONS v73 v75 v79 v81)", "set(HTP_HMX_VERSIONS v73 v75 v79 v81 v85)")
cm_path.write_text(cm)
PYEOF
cmake -S "$SD_LEGACY_HTP_SRC/ggml/src/ggml-hexagon/htp" -B "$SD_LEGACY_HTP_BUILD" -G Ninja \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_TOOLCHAIN_FILE="$SD_LEGACY_HTP_SRC/ggml/src/ggml-hexagon/htp/cmake-toolchain.cmake" \
  -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" \
  -DHEXAGON_TOOLS_ROOT="$HEXAGON_TOOLS_ROOT" \
  -DGGML_HEXAGON_FP32_QUANTIZE_GROUP_SIZE=128 \
  -DDSP_VERSION=v85 \
  -DPREBUILT_LIB_DIR="toolv21_v85"
cmake --build "$SD_LEGACY_HTP_BUILD" -j "$JOBS"
cp -f "$SD_LEGACY_HTP_BUILD/libggml-htp-sd-v85.so" "$REPO_ROOT/core/sd-native/src/main/hexagonJniLibs/arm64-v8a/libggml-htp-sd-v85.so"

echo "[7/7] Verifying ELF NEEDED/SONAME & packaging wan-engine-arm64-v8a.zip..."
for lib in libstable-diffusion.so libmca_dit.so libmca_wan.so; do
  echo "--- $lib ---"
  ls -lh "$WORK_DIR/out/arm64-v8a/$lib"
  "$READELF_ANDROID" -d "$WORK_DIR/out/arm64-v8a/$lib" | grep -E "NEEDED|SONAME"
  if "$READELF_ANDROID" -d "$WORK_DIR/out/arm64-v8a/$lib" | grep -q "libOpenCL\.so\|libc++_shared\.so"; then
    echo "ERROR: Forbidden runtime dependency in $lib" >&2
    exit 1
  fi
done
for skel in "$WORK_DIR/out/arm64-v8a/libggml-htp-mca-"*.so; do
  ls -lh "$skel"
  "$READELF_ANDROID" -d "$skel" | grep -E "SONAME" || true
done

OUT_ZIP="$REPO_ROOT/core/sd-native/prebuilt/wan-engine-arm64-v8a.zip"
cd "$WORK_DIR/out"
python3 - "$OUT_ZIP" "$REPO_ROOT/core/sd-native/prebuilt/WAN_ENGINE_BASELINE.properties" << 'PYEOF'
import hashlib, pathlib, sys, zipfile

out_zip = pathlib.Path(sys.argv[1])
props_path = pathlib.Path(sys.argv[2])
files = sorted(pathlib.Path("arm64-v8a").glob("*.so"))
with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
    for f in files:
        zf.write(f, f.as_posix())

archive_bytes = out_zip.stat().st_size
archive_sha = hashlib.sha256(out_zip.read_bytes()).hexdigest()
lines = [
    "schema=mca.wan-engine/2",
    f"archive={out_zip.name}",
    f"archiveBytes={archive_bytes}",
    f"archiveSha256={archive_sha}",
    "source=HappyYzy stable-diffusion.cpp 417f7cc2 + ggml d511d8b0 + MCA Wan/DiT/Hexagon/OpenCL patches",
    "buildScript=docs/proposals/mca-native-video-workflow-v1/build-dit-wan-engine.sh",
    "ndk=29.0.14206865",
    "license=MIT (stable-diffusion.cpp and ggml) with MCA patches",
]
for idx, f in enumerate(files, start=1):
    b = f.stat().st_size
    s = hashlib.sha256(f.read_bytes()).hexdigest()
    lines.append(f"file{idx}.path={f.as_posix()}")
    lines.append(f"file{idx}.bytes={b}")
    lines.append(f"file{idx}.sha256={s}")
props_path.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
print("PACKAGED:", out_zip, "bytes=", archive_bytes, "sha256=", archive_sha)
print("FILES:", len(files))
PYEOF
