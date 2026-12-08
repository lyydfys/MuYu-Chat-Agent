# Upstream Provenance: `third_party/zstd` (Single-File Decoder)

- **Upstream Repository**: `https://github.com/facebook/zstd`
- **Upstream Tag**: `v1.5.6`
- **Upstream Commit SHA**: `794ea1b0afca0f020f4e57b6732332231fb23c70`
- **License**: Dual-licensed under BSD-3-Clause / GPLv2; vendored under **BSD-3-Clause** (see `LICENSE`).
- **Generation Command**:
  `python build/single_file_libs/combine.py -r lib -r lib/common -r lib/decompress -o zstddeclib.c build/single_file_libs/zstddeclib-in.c`
- **Purpose in MCA**: In-memory Zstandard dictionary decompression (`ZSTD_decompress_usingDict`) for community QNN `.patch` binaries (`512x768.patch`, `768.patch`, `154.patch`, `231.patch`) against read-only `mmap`'d base `.bin` context graphs.
- **ABI / Symbol Isolation**: Compiled as static target `mca_zstd_dec` with `C_VISIBILITY_PRESET hidden` and `ZSTDLIB_VISIBILITY=__attribute__((visibility("hidden")))` on Clang/GCC; zero `ZSTD_*` symbols are exported from `libmca_qnn_native.so`.
- **File SHA-256 Checksums**:
  - `zstddeclib.c`: `FFE491B566F2F3D92ADCFCB093B53D0C5AADD807A8FE805F9CE3084E4CE8009E`
  - `zstd.h`: `4FAB9CF39160CD15FBD9FBC2FD637EE300002FA70E307F85E8A7E45C1E057906`
  - `LICENSE`: `7055266497633C9025B777C78EB7235AF13922117480ED5C674677ADC381C9D8`
