#!/usr/bin/env bash
# Run on Linux/WSL under the same MCA build lock used for the HTP skeleton.
set -euo pipefail
: "${HEXAGON_SDK_ROOT:?Set HEXAGON_SDK_ROOT to the Linux Hexagon SDK root}"
tools="${HEXAGON_TOOLS_ROOT:-$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools/21.0.04}"
export PATH="$tools/Tools/bin:$PATH"
root="$(cd "$(dirname "$0")/../../.." && pwd)"
src="$root/third_party/llama.cpp/ggml/src/ggml-hexagon/htp"
out="${MCA_HVX_SIM_OUTPUT:-$root/.verify/qwen4-mobile/hvx/sim}"
mkdir -p "$out"
suite="${MCA_HVX_SIM_SUITE:-full}"
defines=()
case "$suite" in
    full) ;;
    partition) defines=(-DHVX_PARTITION_ONLY=1) ;;
    packet) defines=(-DHVX_PACKET_ONLY=1) ;;
    pages) defines=(-DHVX_FULL_PAGES_ONLY=1) ;;
    verify) defines=(-DHVX_VERIFY_ONLY=1) ;;
    *) echo "Expected MCA_HVX_SIM_SUITE=full, partition, packet, pages or verify" >&2; exit 2 ;;
esac
if [[ "${MCA_HVX_CORRECTNESS_ONLY:-0}" == 1 ]]; then defines+=(-DHVX_CORRECTNESS_ONLY=1); fi
if [[ $# -eq 0 ]]; then set -- v79 v81; fi
for arch in "$@"; do
    [[ "$arch" =~ ^v[0-9]+$ ]] || exit 2
    qurt="$HEXAGON_SDK_ROOT/rtos/qurt/compute$arch/include"
    bin="$out/hvx-mmid-$arch"
    if [[ "$suite" != full ]]; then bin="$bin-$suite"; fi
    hexagon-clang "-m$arch" "-mhvx=$arch" -mhmx -O2 -mllvm -enable-xqf-gen=true \
        -G0 -ffunction-sections -fdata-sections -Wl,--gc-sections "${defines[@]}" \
        -I"$qurt" -I"$qurt/qurt" -I"$qurt/posix" \
        -I"$HEXAGON_SDK_ROOT/ipc/fastrpc/rtld/ship/toolv21_$arch" \
        -I"$src/../../../include" -I"$src/../.." -I"$src/.." -I"$src" \
        -isystem "$HEXAGON_SDK_ROOT/incs" -isystem "$HEXAGON_SDK_ROOT/incs/stddef" \
        -isystem "$HEXAGON_SDK_ROOT/ipc/fastrpc/incs" \
        "$root/tools/native/moe/hvx-mmid-test.c" -lhexagon -o "$bin" 2>&1 | tee "$bin.build"
    hexagon-sim "-m$arch" -r "$bin" 2>&1 | tee "$bin.log"
    if [[ "$suite" != verify ]]; then grep -qx 'full pages HVX workers=15 HMX dispatches=24' "$bin.log"; fi
    if [[ "$suite" == pages ]]; then continue; fi
    if [[ "$suite" != verify ]]; then grep -qx 'packet cases=64' "$bin.log"; fi
    if [[ "$suite" != verify ]]; then grep -qx 'paged workers=2' "$bin.log"; fi
    if [[ "$suite" == packet ]]; then continue; fi
    if [[ "$suite" != verify ]]; then grep -qx 'partition cases=28' "$bin.log"; fi
    if [[ "$suite" != partition ]]; then grep -qx 'replay cases=28' "$bin.log"; fi
    if [[ "$suite" == full ]]; then grep -qx 'exact cases=268' "$bin.log"; fi
    if [[ "$suite" == verify ]]; then grep -qx 'exact cases=28' "$bin.log"; fi
done
