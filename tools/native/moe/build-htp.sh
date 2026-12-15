#!/usr/bin/env bash
# Run under the MCA build lock on Linux/WSL after applyMcaLlamaPatches.
set -euo pipefail
: "${HEXAGON_SDK_ROOT:?Set HEXAGON_SDK_ROOT to the Linux Hexagon SDK root}"
tools="${HEXAGON_TOOLS_ROOT:-$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools/21.0.04}"
root="$(cd "$(dirname "$0")/../../.." && pwd)"
src="$root/third_party/llama.cpp/ggml/src/ggml-hexagon/htp"
dest="${MCA_HTP_OUTPUT:-$root/core/native/prebuilt/hexagon/arm64-v8a}"
build="${MCA_HTP_BUILD:-$root/core/native/build/htp}"
mkdir -p "$dest"
if [[ $# -eq 0 ]]; then
    set -- v79 v81 v73 v75 v85
fi
for arch in "$@"; do
    [[ "$arch" =~ ^v[0-9]+$ ]] || exit 2
    cmake -S "$src" -B "$build/$arch" -G Ninja \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$src/cmake-toolchain.cmake" \
        -DHEXAGON_SDK_ROOT="$HEXAGON_SDK_ROOT" -DHEXAGON_TOOLS_ROOT="$tools" \
        -DHEXAGON_HTP_DEBUG=OFF -DPython3_EXECUTABLE="$(command -v python3)" \
        -DPREBUILT_LIB_DIR="toolv21_$arch" -DDSP_VERSION="$arch" -DMCA_HEXAGON_SKELS=ON
    cmake --build "$build/$arch" --parallel "${MCA_DSP_JOBS:-5}"
    name="libggml-htp-llm-$arch.so"
    install -m 0644 "$build/$arch/$name" "$dest/$name"
    sha256sum "$dest/$name"
done
