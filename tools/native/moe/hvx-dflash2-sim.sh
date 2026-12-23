#!/usr/bin/env bash
# Run under the MCA native build lock on Linux/WSL. Correctness only.
set -euo pipefail
: "${HEXAGON_SDK_ROOT:?Set HEXAGON_SDK_ROOT to the Linux Hexagon SDK root}"
tools="${HEXAGON_TOOLS_ROOT:-$HEXAGON_SDK_ROOT/tools/HEXAGON_Tools/21.0.04}"
export PATH="$tools/Tools/bin:$PATH"
root="$(cd "$(dirname "$0")/../../.." && pwd)"
src="$root/third_party/llama.cpp/ggml/src/ggml-hexagon/htp"
out="${MCA_HVX_SIM_OUTPUT:-$root/.verify/qwen4-mobile/hvx/sim}"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
compile_only=0
if [[ "${1:-}" == --compile-only ]]; then compile_only=1; shift; fi
if [[ $# -eq 0 ]]; then set -- v73 v75 v79 v81 v85; fi
for arch in "$@"; do
    [[ "$arch" =~ ^v[0-9]+$ ]] || exit 2
    qurt="$HEXAGON_SDK_ROOT/rtos/qurt/compute$arch/include"
    run="$out/dflash2-$arch.run"
    mkdir -p "$run"
    bin="$run/dflash2-$arch"
    # Match the skeleton's Release C flags. The standalone ELF also needs
    # section GC to discard uncalled QuRT entry points from the reference.
    xqf=()
    if (( 10#${arch#v} >= 79 )); then xqf=(-mllvm -enable-xqf-gen=true); fi
    hexagon-clang "-mcpu=$arch" "-m$arch" "-mhvx=$arch" -mhmx \
        -fvectorize -flto -Wall -Werror -fno-zero-initialized-in-bss -G0 \
        -fdata-sections -fpic "${xqf[@]}" -O2 -fPIC -DNDEBUG=1 \
        -ffunction-sections \
        -I"$qurt" -I"$qurt/qurt" -I"$qurt/posix" \
        -I"$HEXAGON_SDK_ROOT/ipc/fastrpc/rtld/ship/toolv21_$arch" \
        -I"$src/../../../include" -I"$src/../.." -I"$src/.." -I"$src" \
        -isystem "$HEXAGON_SDK_ROOT/incs" -isystem "$HEXAGON_SDK_ROOT/incs/stddef" \
        -isystem "$HEXAGON_SDK_ROOT/ipc/fastrpc/incs" \
        -c "$root/tools/native/moe/hvx-dflash2-test.c" -o "$bin.o" 2>&1 | tee "$bin.build"
    # The SDK's PIC libc has no _start_main. Keep PIC on the tested
    # translation unit but select the standalone CRT for the final link.
    hexagon-clang "-mcpu=$arch" "-m$arch" "-mhvx=$arch" -mhmx -G0 -O2 -flto \
        -Wl,--gc-sections "$bin.o" -lhexagon -o "$bin" 2>&1 | tee -a "$bin.build"
    if (( compile_only )); then
        echo "Built $bin; simulation not run"
        continue
    fi
    (cd "$run" && hexagon-sim "-m$arch" -r "$bin") 2>&1 | tee "$bin.log"
    grep -qx 'DFlash2 exact=58 guards=6' "$bin.log"
done
