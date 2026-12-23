# Nanbeige4.3-3B Qualcomm AOT probes

These are stand-alone LiteRT subgraphs for the decoder. They are not a loadable LiteRT-LM chat model. No app registration, stored preferences, model eligibility or APK changes.

## Reproduce

Use Python with numpy, flatbuffers 25.12.19 and tflite 2.18.0. From this directory set OUT to a disposable directory with free space. The pinned BF16 slices are from [Nanbeige](https://huggingface.co/Nanbeige/Nanbeige4.3-3B/tree/2840e39d4ab71e0b7fc34c9ee2b3acfcae134a12). Keep model and vendor files out of git.

~~~sh
python -m unittest discover
python fetch_kv.py "$OUT"
for bits in 4 8; do
    python kv_probe.py "$OUT" --bits "$bits"
    python kv_probe.py "$OUT" --bits "$bits" --pair
done
python gqa_probe.py "$OUT"
bash compile.sh "$OUT"/{pair*,kv*_w*,gqa*}.tflite
~~~

For Linux set LITERT_DIR to ai_edge_litert 2.5.0, LITERT_PLUGIN_DIR to the 2.5.0 Qualcomm compiler directory, QNN_LIB_DIR to QAIRT 2.53.0.261127 x86_64-linux-clang libraries, and SOC_MODEL to the target. The compiler checks full partition coverage and output before replacing a probe artifact. Use only these isolated graphs. The compiler invocation does not build LLM metadata or signatures.

Build KvProbe with the project build lock, Java 11 bytecode and litert-api 2.5.0. Include the matching API jar in d8 input. Use an isolated shell directory with the matching arm64 LiteRT JNI, runtime, Qualcomm Dispatch, QNN System, HTP, Stub and Skel. Put its absolute path first in ADSP_LIBRARY_PATH and LD_LIBRARY_PATH. Pass the dex jar and Kotlin runtime on CLASSPATH. Invoke via app_process with arguments LIB_DIR, DSP architecture such as V79, HTP mode such as BURST, and one or more absolute file stems for .input/.ref/.aot. No compilation plugin on the device is needed. Require non-CPU acceleration, QnnDsp execution success and reference errors below 2%. Check for SDK mismatch before diagnosing fallback.

## Interpretation

The KV probe packs real first-layer K/V projection matrices and uses synthetic test inputs. Pair mode splits independent activations and addresses one weight tensor twice. Its branches may execute together, unlike dependent Transformer loops. The GQA probe uses synthetic pre-rotated inputs and only valid keys for one query position. It measures packed input transfer as well as evaluation and readback. It does not test persistent cache, rotary encoding, masking of unused positions, or the LM head.

The INT4 and INT8 error printed during export compares against BF16 weights. Device error compares against the corresponding quantized reference. Neither measures answer quality. Never extrapolate probe times to chat throughput.

## Full decoder experiment

The separate decoder and container tools extend the isolated probes above. Use Python 3.12 with the LiteRT 2.5.0 schema_py_generated module on PYTHONPATH and run from Linux. Put both unmodified [official BF16 shards](https://huggingface.co/Nanbeige/Nanbeige4.3-3B/tree/2840e39d4ab71e0b7fc34c9ee2b3acfcae134a12) in OUT. Save exactly bytes 0 through 3407871 of the [community container](https://huggingface.co/mlboydaisuke/Nanbeige4.3-3B-LiteRT-LM/tree/88b67fc9c2f93d2bb67168ef1295504087c8ab4c) as template.bin there. This contains the tokenizer, chat template and header, no model tensors. The assembly tool pins the prefix digest and format. Preserve source attribution and licenses.

~~~sh
python compile_decoder.py "$OUT"
python embedding.py "$OUT"
python assemble.py "$OUT"
python verify_bundle.py "$OUT/Nanbeige4.3-3B-SM8750.litertlm"
~~~

The short-context design has 128 positions, with 127 cached and one current. Use 120 tokens in the isolated runtime. Both prefill_1 and decode reuse 22 compiled layers twice, with 44 separate cache pairs. The hidden-state normalizer rescales before squaring to avoid FP16 overflow. INT8 attention and output projection, INT4 feed-forward, row-quantized embedding. Orchestration, embedding lookup, cache updates, final norms and sampling are outside the Qualcomm partitions.

DecoderProbe checks a layer with reference.py fixtures. FullProbe loads separate graphs to localize nonfinite activations and split timing. BundleProbe exercises the actual container using LiteRT-LM Android 0.21.0. Its arguments are the isolated library directory, architecture string and a synthetic short question. The 0.21.0 generic NPU path requires the experimental dispatch.c adapter built against the matching LiteRT 2.5.0 C headers with the NDK. In the isolated directory only, place the stock Qualcomm Dispatch library as libNbQualcommBackend.so and the adapter as libLiteRtDispatch_Qualcomm.so alongside LiteRT 2.5.0, matching JNI libraries and QAIRT 2.53.0. The adapter supplies omitted Qualcomm performance options for short burst tests. Never replace the production runtime with this test setup. No automatic CPU fallback is counted as NPU evidence. This is not a standalone download for the installed app.

## Second generation isolated C probe

Use the same pinned weights, embedding.py outputs and compiler environment as above.
Check SHA-256 against compile_decoder.SHA256 before building. Work in an empty scratch
directory. Each invocation of compile_v2.py builds one physical pair or one head.
Keep different precision experiments in separate directories. Example from this directory

~~~sh
python3 -B -m unittest discover
for i in {0..20..2}; do
    for batch in 1 64; do
        python3 -B compile_v2.py "$OUT" "$DEST" "b${batch}_$i"
    done
done
for i in {0..10}; do
    python3 -B compile_v2.py "$OUT" "$DEST" "head$i"
done
~~~

Compile probe_v2.c with Android NDK clang targeting aarch64-linux-android30,
-std=gnu17 -O2 -Wall -Werror, LiteRT v2.5.0 public C headers and -lLiteRt -lm.
Use the project build lock. Run in a disposable directory with the stock Dispatch
library, libLiteRt.so, matching QNN libraries, embed.u8, embed.scales,
normalization.f32 and AOT files. No Java, adapter or application install required.
Set LD_LIBRARY_PATH and ADSP_LIBRARY_PATH to the isolated directory and run from it.

~~~sh
./probe_v2 "$PWD" 64 2 check
./probe_v2 "$PWD" 1 2 12 166100 152343 152367 152461 152367 152391
./probe_v2 "$PWD" 64 2 12 166100 152343 152367 152461 152367 152391
~~~

The last two commands run greedy raw completion of 1+1=. Arguments after the
directory are batch, HTP mode (2 Burst, 8 Balanced), output limit including EOS,
then numeric token IDs. For chat, tokenize the rendered official template without
adding a second BOS. Save combined output, check exit status and inspect with
trace_v2.py LOG --tokenizer PATH. Compare identical prompts and head precision.
The check command needs only pair 0 graphs plus embedding assets. It compares
all hidden and KV rows to sequential decoding, using a synthetic input. Use
batch 128 for a separate full-context prefill export. Maximum input plus generated
positions remains 128. Right padding is masked causally and never committed.
For an experimental INT4 vocabulary head, compile each head with --bits 4,
rename headN.aot to q4headN.aot and set NB_Q4_HEAD=1 in the probe environment.
No quality equivalence is assumed.

Each pass owns separate KV inputs, with new rows copied into persistent LiteRT
buffers by the host. Adjacent blocks pass hidden buffers directly. The backend can
still synchronize or copy internally. Prefill and decode use separate weight blobs.
This experiment trades storage and RAM for latency. A standalone process owns all
resources and exits on any error. No reusable service, LiteRT-LM container, UI
integration, long-context support or power measurement is implied.

For the faster tested configuration, build FusedProbe.java together with
DecoderProbe.java using the FullProbe toolchain. Replace FullProbe with
FusedProbe in the app_process command. Pass the absolute directory, DSP
architecture, HTP mode name, generation limit and token IDs. Use b1_N.aot,
b64_N.aot and the INT8 head files. Maximum prompt is 64. This version uses
fixed input addresses with full host KV copies. Compare with FullProbe using
layerN.aot and the same head files, embedding, token IDs and HTP mode.

For C diagnostics set NB_FIXED=1 for fixed-address input copies, NB_COPY_HIDDEN=1
for copying only the intermediate hidden states, or NB_SINGLE=1 for original
layerN.aot decode graphs with V2 prefill. Leave all unset to test incremental
KV writes and shared hidden buffers. Switching KV addresses can cause QNN to
unregister and register buffers during every pass. These environment switches
are local to the probe. The check command always uses paired incremental KV.

## High-throughput experiments with four-position verification

The experimental high-throughput variant uses INT4 for attention projections and
FFN weights, retaining INT8 vocabulary projection. This is a separate quantization
experiment and must be compared with the original INT8-attention configuration
for quality. Do not mix the AOT files between experiments. Use the same checked
source checkpoint, embedding data and compiler setup as for V2. From this directory

~~~sh
for i in {0..20..2}; do
    for batch in 1 4 64; do
        python3 -B compile_v2.py "$OUT" "$DEST" "b${batch}_$i" --bits 4
    done
done
for i in {0..10}; do
    for prefix in head vhd4; do
        python3 -B compile_v2.py "$OUT" "$DEST" "$prefix$i" --bits 8
    done
done
~~~

Use the Java probe toolchain with DecoderProbe, FusedProbe, FastProbe, LookupDraft
and VerifyPair in one dex archive. Run LookupDraftTest separately on the host JVM
with -ea. With the same environment and libraries as V2, run these main classes

~~~text
VerifyPair DIR V79
FusedProbe DIR V79 BURST LIMIT ID...
FastProbe DIR V79 LIMIT ID...
~~~

VerifyPair compares all four rows of the first physical pair against sequential
execution with synthetic past KV at five offsets. FusedProbe provides the single
position baseline. FastProbe is greedy only. It finds earlier occurrences of
the committed suffix and proposes up to three subsequent tokens. The four-row
graph takes 124 past slots and four causal inputs, with the current token first.
Only matching draft rows and the current input enter the cache. The final emitted
token remains pending for the next round. The graph switches back to one row
when there are no suggestions or the four rows would exceed the context.

Set NB_COMPACT=1 to omit the single-position decoder. This runs four positions
even with no proposals. Keep prompt length plus limit at most 126 in this mode.
NB_FORCE_VERIFY=1 forces the verification path wherever it fits in the default
mode for diagnostics. Both modes have a 64-token prompt maximum. These probes
have no access to reference answers. Compare token IDs to the single-position
baseline, since changing execution shape can change floating-point rounding.
Check QnnGraph_execute success counters against 33 times the number of steps
and verification rounds. Report elapsed time including prefill separately from
model loading. No UI integration or change of user defaults is implied.
