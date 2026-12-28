# MCA Qwen-Image-2.1 native runtime snapshot

This directory contains the pinned Android native dependency snapshot used to
integrate the `scsonic/libQwenImage21` MNN port. It contains **runtime code and
headers only**. It does not contain, fetch, or redistribute any model weights.

## Pinned source and licenses

- JNI/Qwen pipeline source: `https://github.com/scsonic/libQwenImage21`, commit
  `93a6f603729505250c1c4bb5b1a6597a0b8b9304`.
- MNN submodule: `https://github.com/scsonic/MNN`, commit
  `1965a2632b9d1197dff2ef364d307e40c150a5c7` (branch `qwen-image-21`).
- Port source and MNN are Apache-2.0; copies of both upstream license texts are
  included here. MNN's corresponding third-party license files from the pinned
  source tree are copied under `licenses/mnn/`. The separate converted Qwen model weights are governed by the
  Qwen Research License Agreement and are not covered by these code licenses.
  Review that agreement before redistributing or using weights commercially.
- Upstream model repository referenced by the port:
  `https://huggingface.co/evankuo/Qwen-Image-2.1-MNN`.

## Contents and ABI facts

- `arm64-v8a/libmca_qwenimage21_mnn.so` is an arm64 MNN OpenCL/diffusion
  runtime rebuilt from the pinned MNN submodule with a unique SONAME.
  SHA-256 is maintained in `SHA256SUMS.txt` and `arm64-v8a/runtime-manifest.json`.
- `arm64-v8a/libqwenimage21_jni.so` is the matching arm64 JNI build snapshot.
  SHA-256: `1A73A0966F42D3078CB2FCA2595ADF8C7E90BA00C3E30FC9A8A64C7CA397B8A5`.
- `arm64-v8a/libc++_shared.so` is the C++ runtime from Android NDK
  `29.0.14206865`, at
  `toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so`.
  SHA-256 is maintained in `SHA256SUMS.txt` and `arm64-v8a/runtime-manifest.json`.
- All three are ELF64 AArch64. The JNI object's SONAME is
  `libqwenimage21_jni.so`; its `DT_NEEDED` includes the unique
  `libmca_qwenimage21_mnn.so` and Android system libraries (`liblog.so`,
  `libandroid.so`, `libm.so`, `libc++_shared.so`, `libdl.so`, `libc.so`). The
  MNN runtime has SONAME `libmca_qwenimage21_mnn.so` and needs the same C++
  runtime plus Android system libraries. `libc++_shared.so` itself needs only
  `libc.so`, `libm.so`, and `libdl.so`.
- Keep all three binaries as assets. Extract them to the dedicated Qwen worker
  process's private directory and call `System.load` on absolute paths in this
  order: `libc++_shared.so`, `libmca_qwenimage21_mnn.so`, then
  `libqwenimage21_jni.so`. Do not load them in MCA's existing `:local_image`
  process or merge either MNN into `jniLibs` under the shared MNN filename.
- This snapshot only provides arm64-v8a. The app's x86_64 APK does not include
  the Qwen-Image-2.1 runtime and must not advertise this backend there.

The checked-in JNI binary is a build/reference artifact, not proof that the
model executes end to end in MCA. User-visible availability still requires a
real worker integration and device image-generation test.

## JNI bridge source

`../../core/qwenimage21/src/main/cpp/qwenimage21_jni.cpp` is copied from the
pinned source commit. It exports JNI entry points for the upstream Java class
`com.scsonic.qwenimage21.QwenImage21`:

- `nativeCreate(modelDir, useGpu, textEncoderOnCpu, vaeOnCpu, memoryMode, threads)`
- `nativeGenerate(handle, prompt, inputImage, outputPng, steps, seed, width, height, listener)`
- `nativeLastError(handle)`
- `nativeAvailableMemoryMB()`
- `nativeRelease(handle)`

The JNI source itself does not offer a native interrupt/cancel entry point.
Cancellation must therefore be implemented and validated at the isolated
worker-process lifecycle boundary before claiming cancel support.

## Rebuild the JNI bridge against the pinned MNN blob

Windows PowerShell example (the NDK revision is pinned to 29.0.14206865;
CMake 3.22.1 and Ninja are used for the verified build):

```powershell
$env:ANDROID_NDK = 'D:\model\android-sdk\ndk\29.0.14206865'
& 'D:\model\android-sdk\cmake\3.22.1\bin\ninja.exe' --version
& '.\vendor\qwen-image-2.1\build-jni.ps1' `
  -AndroidNdk $env:ANDROID_NDK `
  -Ninja 'D:\model\android-sdk\cmake\3.22.1\bin\ninja.exe'
```

The output is written outside the repository by default, under
`$env:TEMP\mca-qwenimage21-jni-arm64`. The source snapshot and MNN blob remain
unchanged. The upstream MNN build recipe is
`https://github.com/scsonic/libQwenImage21/blob/93a6f603729505250c1c4bb5b1a6597a0b8b9304/scripts/build_libmnn_android.sh`;
it enables Android arm64, MNN diffusion, LLM, OpenCL, OpenCV/image codecs,
low-memory mode, logcat logging, and shared libc++.

Rebuild the uniquely named MNN binary from the pinned submodule source (this
applies the project's memory-reclaim patch to the pinned checkout before
building):

```powershell
$env:QWEN21_MNN_SOURCE = 'E:\model\.tmp-qwen21\third_party\MNN'
$env:ANDROID_NDK = 'D:\model\android-sdk\ndk\29.0.14206865'
& '.\vendor\qwen-image-2.1\build-mnn-qwen21.ps1' `
  -MnnSource $env:QWEN21_MNN_SOURCE `
  -AndroidNdk $env:ANDROID_NDK `
  -Ninja 'D:\model\android-sdk\cmake\3.22.1\bin\ninja.exe' `
  -CopyToVendor
```

The script rejects any MNN revision other than
`1965a2632b9d1197dff2ef364d307e40c150a5c7`, builds out of tree, and sets
`OUTPUT_NAME mca_qwenimage21_mnn`. It was exercised against all 754 Ninja build
steps on 2026-09-24. NDK `llvm-readelf -d` verified the output SONAME is
`libmca_qwenimage21_mnn.so`; its `DT_NEEDED` contains no second MNN library.
The JNI bridge was then rebuilt
against it; the new `DT_NEEDED` points to `libmca_qwenimage21_mnn.so`, verified
with `llvm-readelf -d`.

On 2026-09-28, the Qwen-only MNN runtime and JNI bridge were rebuilt with the
advisory memory policy described below. The build and ELF checks passed; the
current hashes are recorded in the runtime manifest and `SHA256SUMS.txt`.
This rebuild does not by itself establish successful device image generation.

`patches/mnn/qwen-image21-runtime-adaptation.patch` is the MCA-owned delta on
top of that exact upstream commit. The build script applies it once to
`-MnnSource` (and recognizes it on later builds); the source checkout is
intentionally left patched. The patch aligns the runtime's DiT KV-cache input
and output names with the model graph's packed `past_kv` / `present_kv`
contract, verifies that the returned cache omits the masked prefill sentinel,
and derives the denoise attention-mask length from the returned cache. It
reclaims free executor and Android heap pages at the text-encoder/DiT stage
boundary. Stage memory estimates and the 400 MB margin are advisory reclaim
targets; they never reject text encoding, DiT, or VAE execution. A low
`MemAvailable` reading is not proof of an allocation failure, and a failed
stage is reported as a runtime failure unless a concrete allocation failure
was caught. An earlier detailed stage error is preserved. It also rejects fewer
than two flow-matching steps (one step produces a non-finite schedule) and
aborts immediately if sigma or denoising latents become non-finite.

The Android bundle is dynamically resized, but the product only advertises the
explicit sizes that have passed the MCA worker and PNG-output checks. The
verified grid is:

- **Standard:** 512x512, 576x448, 448x576, 640x416, 416x640, 672x384,
  384x672
- **Fast:** 384x384, 448x320, 320x448, 480x320, 320x480, 512x288, 288x512
- **Tiny:** 320x320, 384x288, 288x384, 384x256, 256x384, 416x256, 256x416

All dimensions are multiples of 32 and are bounded by the memory-safe
256--672 pixel envelope, but an arbitrary 32-aligned pair is still rejected
unless it is in this grid. The upstream model README's 2K examples require a
separate high-resolution export and must not be inferred to work with this
Android package. The runtime retains the requested model precision and image
dimensions while reclaiming only free/cached allocations. A successful build or
graph load is not proof of image generation; retain real-device PNG evidence
for each runtime update.

`libc++_shared.so` is copied from the exact NDK revision above and its SHA is
recorded in `SHA256SUMS.txt`; `licenses/NDK-29-toolchain-NOTICE.txt` is copied
from the same NDK's LLVM toolchain notice. Do not substitute a different NDK
runtime without rebuilding the native pair and refreshing all hashes.

### SONAME isolation

The original upstream prebuilt used SONAME `libMNN.so`; this MCA snapshot no
longer uses it. It rebuilds MNN from the exact pinned source and gives the
target a unique `OUTPUT_NAME`, then links JNI to the resulting SONAME. Do not
patch ELF string tables or claim name isolation based only on renaming a file.

## Hash manifest

`SHA256SUMS.txt` records hashes of the vendored binary and source/header files.
Regenerate it only when the corresponding pinned source, binary, or copied
license files are intentionally updated.

## 2026-12-25 Upgrade: `dit_cl` Streaming DMD2 2-step + Vulkan + TAEQI2.1 + 4B Projector

- Synced Apache-2.0 `dit_cl/` native OpenCL & Vulkan Compute 2-slot layer-by-layer streaming DiT engine and GEMM micro-benchmark from `scsonic/libQwenImage21` commit `89e7f3104d` into `core/qwenimage21/src/main/cpp/dit_cl/`.
- Added matching `include/CL/` OpenCL headers and `include/llm/`, `include/cv/` headers (vtable layout verified against `libmca_qwenimage21_mnn.so`).
- Kept `libmca_qwenimage21_mnn.so` unchanged (unique SONAME preserved, `libc++_shared.so` SHA-256 unchanged).
- Rebuilt `arm64-v8a/libqwenimage21_jni.so` with NDK `29.0.14206865` and `-Wl,-z,max-page-size=16384`:
  - Size: `3,140,448` bytes
  - SHA-256: `837322244a10ac76860149a2129e04408389820c2bf75d6b999c8045a1ec88bb`
  - All 3 ELF `LOAD` segments aligned to `0x4000` (16 KB); `SONAME` = `libqwenimage21_jni.so`; no `libMNN.so` dependency.
  - Added JNI exports: `nativeSetStreamingConfig`, `nativeGenerateV2`, `nativeBenchmarkGemm`.
  - Added standalone 8B direct encoder (`encodeText8BDirect`) so `.qi21` bundles do not need legacy `dit.mnn`, automatic `TAEQI2.1` (`vae_decoder_tiny.mnn`) preference with fallback to `vae_decoder.mnn`, and truthful streaming backend audit proof (`qi21_native_streaming_engine_run`).
- Catalog pins `evankuo/Qwen-Image-2.1-MNN` revision `e2e6ef8cd6ab6cb12203b852042ba79f44920d75` for `qwen_image_21_dmd2_2step_q4` and `qwen_image_21_dmd2_2step_q8` (leaving legacy `qwen_image_21_mnn_opencl` untouched for upgrade compatibility).
- Added LightX2V 4-step Lightning LoRA definitions (`lightx2v/Qwen-Image-2.1-Lightning@6b0a1176...`, `lightx2v/Qwen-Image-2.1-Lightning-v2-RL@682b2529...`).
- Model weights remain external and governed by the Qwen Research License Agreement (non-commercial use).

## 2026-12-25 Real-Device Optimization: OpenCL Fix + `OpSDot` W4A8 & INT8 Attention + UMA Zero-Copy

- Fixed an Adreno 830 OpenCL 3.0 compiler miscompilation in `dit_cl/kernels.cl` (`kernels_cl.h`) where 4 consecutive `half2` loads in `gemm_q4_w4a16` / `gemm_q8_w8a16` corrupted channels `n%4 == 2, 3`; replaced with a single 128-bit `uint4` load + `as_half2` (OpenCL vs Vulkan parity restored to `cos=1.000000`, 512×512 PNG `PSNR=29.98 dB`, and 6.1% faster).
- Added capability-gated Vulkan 1.3 acceleration in `dit_cl/shaders/` (`gen_opt_spv.py` -> `vk_opt_shaders_spv.h`, all `spirv-val` verified):
  - `VK_KHR_shader_integer_dot_product` (`OpSDot` `PackedVectorFormat4x8Bit`) dynamically probed via `vkGetPhysicalDeviceFeatures2`/`vkGetPhysicalDeviceProperties2` (no device/chipset allowlist; cleanly falls back to W4A16/FP16 when absent).
  - `quant_x_i8` + `w4a8_8x4` W4A8 GEMM (single activation quantization reused across Q/K/V).
  - Head-major contiguous INT8 attention (`pack_qk_i8`, `pack_v_i8`, `qk_i8_hn`, `softmax_to_i8`, `pv_i8_hn`) with head-batched command submission (resolves `1024×1024` `VK_ERROR_DEVICE_LOST`).
  - UMA zero-copy 2-slot layer ring (`DEV|HV|HC|HCACHED`), fixed-sigma modulation caching (`mod_cache_`), ARM FP16 `matvecFp16Cpu`, and pre-staged resident prefix K/V buffers.
- Switched DMD2 streaming default backend (`""`/`"auto"`/`"fastest"`/`"gpu"`) to `VULKAN_STREAMING`.
- Rebuilt `arm64-v8a/libqwenimage21_jni.so` (`3,465,760` bytes, SHA-256 `0e80be8b05f8f9e8e8121033709aee2aba27ac0bc2c0209c7c5afdc3670039ed`) and updated `arm64-v8a/runtime-manifest.json`.
- Note: Verified on an Android device (SM8750P / Adreno 830, 12 GB RAM, Android 17) via standalone native benchmark `qi21_bench_v2` against `dit_dmd2_2step.qi21` + 8B `text_encoder/` + `TAEQI2.1`; full signed APK UI/worker E2E test remains `NOT_RUN`.

## 2026-12-25 v4 Breakthrough: `OpSDotAccSat`, Coalesced `pack_v_i8`/`pv_i8_hn`, `BK=2` W4A8 & `LocalSizeId` Fix

- Fixed two root-cause bugs uncovered by real-device layer tracing:
  1. `gen_opt_spv.py`: lowered `OpExecutionModeId LocalSizeId X Y Z` emitted by `glslc -O0` to classic `OpExecutionMode LocalSize X Y Z` (avoids an Adreno 830 Vulkan 1.3.284 driver bug that silently dropped `gl_LocalInvocationID.y > 0`).
  2. `dit_cl/vk_engine.cpp` (`cmdW4A8Linear`): fixed `sm_off >> 2` -> `sm_off >> 4` (matches `uvec4 Wsm4[]` 16-byte indexing; eliminated layer-0 NaN output).
- Dynamically gated `VK_KHR_shader_integer_dot_product` on both `integerDotProduct4x8BitPackedSignedAccelerated` and `integerDotProductAccumulatingSaturating4x8BitPackedSignedAccelerated` in `dit_cl/vk_loader.cpp` (strictly capability-driven; zero device/chipset allowlists; falls back cleanly to W4A16/FP16 when absent).
- Upgraded `dit_cl/shaders/` (all 9 shaders validated via `spirv-val --target-env vulkan1.3`, zero `LocalSizeId`):
  - `quant_x_i8`, `ln_mod_quant_i8`, `swiglu_quant_i8`: fused LayerNorm+AdaLN+quant and SwiGLU+quant using even/odd byte packing (3-op nibble unpack, zero disk-format change).
  - `w4a8_8x4`: `wg=(32,2)`, `sX[16][4]` (`BK=2` double-block, odd-`nblocks` tail-safe), `f16vec4` accumulators, and fused `OpSDotAccSat` (`27.94–111.54 ms`, **`3,690–3,697 GFLOPS`**, 1.64× vs v2).
  - `pack_v_i8`: `wg=(8,16)` coalesced `f16vec4` tiled transpose writing `Vi4[H, K_pad/16, 128]` (`47.07 → 1.48 ms`, **31.8×**).
  - `qk_i8_hn`: `wg=(16,4)`, `sQ[32][2]` (no `sK`), direct L1 `Ki4`, `OpSDotAccSat` (`86.81 → 42.37 ms`, **`3,275 GFLOPS`**, 2.05×).
  - `softmax_to_i8`: single-DRAM-load register-cached `f16vec4 cache[16]` for `K_pad <= 8192` with clean 2-pass fallback beyond 8192 (`32.13 → 24.61 ms`, 1.31×).
  - `pv_i8_hn`: `wg=(32,2)`, `sP[16][2]` (no `sV`), coalesced `Vi4` reads, `OpSDotAccSat` (`860.94 → 34.18 ms`, **`4,060.7 GFLOPS`**, 25.2×).
  - Batched head groups inside `runIdpAttention` to cut per-layer `submitAndWait` stalls (`1` submit/layer at `<=768×768`, `2` at `1024×1024`).
- Rebuilt `arm64-v8a/libqwenimage21_jni.so` via `build-jni.ps1` (`3,491,176` bytes, SHA-256 `813cacccfaccb8014486987a8c1b61689c7dbf9116cd3209e79643ac6c2f80e2`, `SONAME`/`DT_NEEDED` and 16 KB `LOAD` alignment verified) and updated `arm64-v8a/runtime-manifest.json`.
- Real-device standalone benchmark (`qi21_bench_v4` SM8750P / Adreno 830, `dit_dmd2_2step.qi21` + `TAEQI2.1`, cached text, `seed=42`, `threads=6`):
  - `512×512` EN cafe: `12.91 s` (steps `5.36 / 5.44 s`, peak RSS `508.7 MB`, v2 `19.41 s`, v1 `33.3 s`).
  - `512×512` ZH 重庆: `12.87 s` (steps `5.55 / 5.55 s`, peak RSS `513.2 MB`, v2 `18.34 s`, v1 `33.1 s`).
  - `768×768` ZH 重庆: `27.25 s` (steps `12.74 / 12.72 s`, peak RSS `515.0 MB`, v2 `42.80 s`, v1 `96.22 s`).
  - `1024×1024` EN cafe: `50.74 s` (steps `24.23 / 24.54 s`, peak RSS `514.9 MB`, v2 `74.97 s`).
  - `1024×1024` ZH 重庆: `51.59 s` (steps `24.71 / 24.83 s`, peak RSS `517.0 MB`, v2 `110.59 s`).
- All 5 output PNGs visually verified sharp (`'OPEN'` and `'深夜食堂'`). Full signed APK rebuild + `MainActivity` / `:qwen_image21` worker E2E UI test remains `NOT_RUN`.

## MCA 0.8.0 runtime

The benchmark numbers above describe earlier standalone builds. The current JNI
library is 723,088 bytes after NDK llvm-strip --strip-debug. Debug symbols remain in the local build directory. The [runtime manifest](arm64-v8a/runtime-manifest.json)
pins its digest and those of the four DSP libraries for v73, v75, v79 and v81.
See the [HTP build script](../../core/qwenimage21/src/main/cpp/dit_htp/build_htp_skel.sh)
for the DSP build inputs. Device performance depends on the selected backend and weights.
