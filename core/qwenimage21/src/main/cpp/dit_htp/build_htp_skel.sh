#!/usr/bin/env bash
set -euo pipefail

# Rebuilds libqi21_htp_v73.so, libqi21_htp_v75.so, libqi21_htp_v79.so,
# libqi21_htp_v81.so, and qaic-generated qi21_htp.h / qi21_htp_stub.c /
# qi21_htp_skel.c for MCA's Qwen-Image-2.1 direct Hexagon DSP backend.
# No Hexagon SDK is required for regular Android builds because the generated
# header/stub and .so binaries are checked in.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK="${HEXAGON_SDK_ROOT:-${MCA_HEXAGON_SDK_ROOT:?Set HEXAGON_SDK_ROOT or MCA_HEXAGON_SDK_ROOT}}"
TOOLS="${HEXAGON_TOOLS_ROOT:-$SDK/tools/HEXAGON_Tools/21.0.04/Tools}"
OUT_DIR="${SCRIPT_DIR}/build"
VENDOR_OUT="${SCRIPT_DIR}/../../../../../../vendor/qwen-image-2.1/arm64-v8a"

mkdir -p "$OUT_DIR"

echo "=== [1/6] qaic IDL ==="
"$SDK/ipc/fastrpc/qaic/bin/qaic" -mdll \
    -o "$OUT_DIR" \
    -I"$SDK/incs" \
    -I"$SDK/incs/stddef" \
    -I"$SDK/ipc/fastrpc/incs" \
    "$SCRIPT_DIR/qi21_htp.idl"

cp "$OUT_DIR/qi21_htp.h" "$SCRIPT_DIR/qi21_htp.h"
cp "$OUT_DIR/qi21_htp_stub.c" "$SCRIPT_DIR/qi21_htp_stub.c"

build_arch() {
    local ARCH=$1
    local OUT="$OUT_DIR/libqi21_htp_${ARCH}.so"
    local LIBDIR="$TOOLS/target/hexagon/lib/${ARCH}"
    echo "=== Building $OUT ==="
    "$TOOLS/bin/hexagon-clang" \
        -mcpu=${ARCH} -m${ARCH} -mhvx=${ARCH} -mhmx \
        -O2 -fpic -G0 -Wall -Wno-unused-function -fno-zero-initialized-in-bss \
        -DNDEBUG=1 \
        -I"$OUT_DIR" \
        -I"$SDK/incs" \
        -I"$SDK/incs/stddef" \
        -I"$SDK/ipc/fastrpc/incs" \
        -I"$SDK/rtos/qurt/compute${ARCH}/include" \
        -I"$SDK/rtos/qurt/compute${ARCH}/include/qurt" \
        -I"$SDK/rtos/qurt/compute${ARCH}/include/posix" \
        -shared -Wl,-Bsymbolic -Wl,-soname,libqi21_htp_${ARCH}.so \
        -Wl,-L"${LIBDIR}/G0/pic" -Wl,-L"$TOOLS/target/hexagon/lib/" \
        -Wl,--no-threads \
        "$SCRIPT_DIR/qi21_htp_skel.c" "$OUT_DIR/qi21_htp_skel.c" \
        -Wl,--start-group -lc -lm -Wl,--end-group \
        -o "$OUT"
    ls -lh "$OUT"
}

echo "=== [2/6] Build v73 ==="
build_arch v73

echo "=== [3/6] Build v75 ==="
build_arch v75

echo "=== [4/6] Build v79 ==="
build_arch v79

echo "=== [5/6] Build v81 ==="
build_arch v81

if [[ "${COPY_TO_VENDOR:-0}" == "1" ]]; then
    echo "=== [6/6] Copy skeletons to vendor/qwen-image-2.1/arm64-v8a ==="
    for ARCH in v73 v75 v79 v81; do
        cp "$OUT_DIR/libqi21_htp_${ARCH}.so" "$VENDOR_OUT/libqi21_htp_${ARCH}.so"
    done
    ls -lh "$VENDOR_OUT"/libqi21_htp_v*.so
fi
echo "=== HTP SKEL BUILD DONE ==="
