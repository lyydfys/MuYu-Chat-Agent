#!/usr/bin/env bash
# Run on Linux with the matching LiteRT and QAIRT distributions.
set -euo pipefail
: "${LITERT_DIR:?set to ai_edge_litert directory}"
: "${QNN_LIB_DIR:?set to the host QAIRT libraries}"
: "${LITERT_PLUGIN_DIR:?set to the Qualcomm compiler plugin directory}"
soc=${SOC_MODEL:-SM8750}
export LD_LIBRARY_PATH="$QNN_LIB_DIR:$LITERT_DIR:$LITERT_PLUGIN_DIR${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
if (( $# == 0 )); then echo "expected one or more probe .tflite paths" >&2; exit 2; fi
for model in "$@"; do
    [[ -f "$model" && "$model" == *.tflite ]] || exit 2
    name=${model%.tflite}
    ops=1
    if [[ ${name##*/} == df[48]_[0-4] ]]; then
        [[ $# == 3 && $2 == --draft-ops && $3 =~ ^[1-9][0-9]*$ ]] || exit 2
        ops=$3
    fi
    case "${name##*/}" in prefix) ops=143;; tap4_*|zip4_*|kvp4_*|ffp4_*) ops=268;; tap2_*|zip2_*|kvp2_*|ffp2_*|b4_*|b8_*|b16_*) ops=134;; b1_*) ops=122;; b64_*|b128_*) ops=130;; pair*) ops=4;; gqa*) ops=5;; layer*) ops=61;; esac
    tmp=$(mktemp "$name.XXXXXX")
    trap 'rm -f -- "$tmp"' EXIT
    "$LITERT_DIR/tools/apply_plugin_main" --cmd=apply --model="$model" --o="$tmp" \
        --soc_manufacturer=Qualcomm --soc_model="$soc" --libs="$LITERT_PLUGIN_DIR" \
        --err=- >"$name.compile.log" 2>&1
    grep -Fq "selected $ops ops, from a total of $ops ops. resulted in 1 partitions" "$name.compile.log"
    grep -Fq "Compiling QNN SoC target: $soc" "$name.compile.log"
    test -s "$tmp"
    mv -- "$tmp" "$name.aot"
    trap - EXIT
    if [[ ${name##*/} == df[48]_[0-4] ]]; then break; fi
done
