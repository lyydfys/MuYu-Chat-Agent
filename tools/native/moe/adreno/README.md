# MiniCPM5 LES1 OpenCL experiment

The [MCA Hybrid package](https://www.modelscope.cn/models/lyydfys/MCA-MiniCPM5-15B-A2.5B-Hybrid)
requests a Hexagon trunk and a model-owned OpenCL queue for routed experts.
The Android build includes this path when both backends are built. The
recommended profile uses automatic offload, a 32-row microbatch, no draft
and no device expert cache. The hybrid queue uses pipeline 3 and Q3 mode 15.
An explicit CPU request keeps the generic mapping path. Preserve the
published filename and weights for automatic selection. Model size and
placement hints alone cannot establish actual GPU execution.

To reproduce the separate diagnostic graphs, enable MCA_WITH_LLAMA_OPENCL and pass
`-DMCA_LCO_CL_LAB=ON` to the native CMake configuration. Rebuild the
ARM64 app and use the existing CPU mmap profile with no expert cache,
no adapters, 16 active experts and a microbatch of at most 32.
Set `adb shell setprop debug.mca.lco_cl 27` before loading the model.
Values 1 through 27 request that many of the last sparse layers. Restore
the previous property value after the run and reload the model. For an
initially unset property use `adb shell "setprop debug.mca.lco_cl ''"`.
Reset the CMake option to OFF when returning to normal builds.

The loader validates the existing single-group Q3_gud-LCO format.
Each admitted layer loads 206.25 MiB of original expert bytes into a
driver allocation via a temporary CPU mapping. The model keeps its
read-only file mapping for fallback. File cache and driver memory can
coexist. No reformatted weight file is written. Low available memory
can reduce the layer count. Initialization errors retain the existing
graph. An execution error drains the queue and recomputes the routed
branch on the CPU for the rest of that model instance.

Look for `MCA CL LES` in logs. Confirm actual resident layers, nonzero
batch and row counts, and no recovery messages. The generic layer
offload counter excludes these custom nodes. A batch here means one
routed layer invocation. A row means one token at that layer. Time
includes transfer and synchronization. The queue is in order, with
one final wait per layer. Attention and shared experts remain on CPU.

## Queue and projection experiments

The optional Android property `debug.mca.lco_pipe` is read once at model
load. The value is the sum of these independent flags. An absent value or
0 selects the serial GPU path. This property is ignored unless the expert
experiment above is enabled.

| Value | Behavior |
| --- | --- |
| 1 | Submit GPU experts before shared CPU FFN. Join at the routed result. |
| 2 | Try recording five kernels per layer with cl_qcom_recordable_queues. |
| 4 | Try single-row Q6_K projection for the full 130560-entry vocabulary. |

Before testing, save both property values. For example, set the layer
count to 27 and the second property to 3 to test overlap with recording.
Restore both after unloading. Look for the recorded layer count, actual
replays, successful joins and head calls. A driver can decline recording.
Each new recording must match the ordinary submission for a deterministic
input before use. Q6_K admission checks 257 rows against dequantized CPU
reference values. An unsupported shape, adapter or missing capability
retains the existing path. Sampling is unchanged.

A launch writes a generation number into a graph tensor. The queue
references only model-owned staging memory until the read event completes.
The join holds a dependency on both that number and the shared FFN output.
If another context needs the same staging slot, it waits for the pending
event before reuse. A displaced join resubmits its own input synchronously.
Cancellation between nodes requires no detached thread. The next launch
or model destructor drains the event. The reported single_us includes
submission and residual wait, excluding the interval used by the CPU.

The ARM64 pipeline-test.cpp probe needs the same headers and libraries as
bench.cpp, plus llama.cpp/include, llama.cpp/src, ggml/src, and the build
directory containing the configured mca-lco-kernel.h. Run it from a fresh
fixture directory with the layer count set to 1 and the pipeline value set
to 7 or 5. Use fixture.py with --pipeline to supply the 219340800-byte Q6_K projection as head,
starting at byte 5165056 of the same release. The probe checks loading
cancellation, overlapping 1- and 32-row requests, stale joins, release
with outstanding work, and all vocabulary rows against a CPU reference.
For recording coverage also check recorded_layers=1 and replay>0.


## Isolated correctness and timing probe

1. Run `python fixture.py MODEL.gguf OUTPUT` with the 6,819,610,624-byte
   OpenBMB Q3_gud-LCO release. Only the three checked layer-one sections
   are extracted. The script also creates 36 deterministic synthetic
   input rows. A real trace may replace the input with 36 × 2048
   little-endian floats after FFN normalization.
2. Build bench.cpp using the Android NDK ARM64 clang++ driver, C++17,
   optimization level O2, include directories ggml/include and
   third_party/MNN/3rd_party/OpenCLHeaders, and link libdl and the
   corresponding Android libmca_ggml-base.so.
3. Copy the four fixture files, lco.cl, the executable and its runtime
   libraries to a fresh private test directory on the device. Run
   `LD_LIBRARY_PATH=. ./bench alloc` there. The optional modes host and
   copy compare OpenCL memory binding behavior. Remove the fixture
   after testing. Weights and captured data do not belong in this tree.
4. Every top-16 ID must match the independent reference in order.
   Intermediate and final relative L2 errors must be finite and below
   1e-4. The reference uses ggml Q3_K dequantization and double dot products.
   The probe discards four warm-ups, times 32 individual calls and then
   ten groups of 36 consecutive calls. These layer measurements cannot
   replace a timed chat request or establish output quality.

## Native expert weights and Q3_K variants

The shared graph experiment also reads the optional Android property
`debug.mca.lco_q3` at model load. Use the decimal sum of these flags.

| Bit | Effect |
| --- | --- |
| 1 | Offer a private file view of each original packed expert range to the driver with CL_MEM_USE_HOST_PTR. |
| 2 | Unpack four signed Q3_K lanes in a word and share activation loads between Gate and Up. |
| 4 | Multiply by the expert weights and sum in rank order inside Down, skipping the global partial tensor. |
| 8 | Submit up to 32 independent token rows as a 2D grid with one input and one output transfer per layer. |

Unset or zero retains the old dispatch. Use 15 for the combined path
and 14 to keep the original upload. Mapping requires a page-aligned
range in the same regular file and a working destructor callback.
The callback unmaps the private view at final OpenCL object destruction.
An unsupported mapping falls back to pread. A successful mapping does
not guarantee zero copies inside the driver. Check the mapped and copied
counters, actual q3 flags, bulk calls and rows at unload. The merged
kernel requires a 256-item workgroup. Program build failure retries
without the optional packed and merged kernels. No quantized blocks
are rewritten and no additional model file is created.

With one layer and pipeline 2 run pipeline-test graph for flags 0, 1,
2, 4, 8, 14 and 15. Compare FFN fingerprints for 1, 2, 27 and 32 rows
to flag 0, then repeat 15 with pipeline 6. Check the requested path
actually ran before interpreting timings. The test samples nine timed
groups of 32 rows after two warmups. It includes device copies and one
blocking read per group. Restore all previous properties on exit.

## Shared OpenCL graph experiment

Build both llama and ggml-opencl with the native lab switch. The OpenCL
module exposes a versioned internal context query only in that build.
With the layer request set to 27, set debug.mca.lco_graph to 1 before
loading an mmap LES1 text model with split mode none. This diagnostic
override requests full graph placement on the registered OpenCL device.
Unset it after the test. Without the matching module the override is
inactive. Use debug.mca.lco_pipe=0 for ordinary submission or 2 for
expert recording. The separate CPU overlap and vocabulary modes do not apply.

For experimental resident decode set the graph property to 1 and the
pipeline property to 6 before load. The initial single-token evaluation
mirrors eligible scheduler splits onto a QCOM recording queue. The
model retains at most three recordings, each with at most 2048 memory
objects. The next matching evaluation submits each recorded split
once on the original in-order queue. Host input and sampling stay
outside. The signature covers graph operations, parameters, layouts,
queue and buffer bindings. Changed bindings cause recapture. After
eight consecutive misses in a slot, ordinary dispatch remains available.
Transfers or events outside the recorded kernel stream prevent caching.
An unsuccessful replay fails the evaluation to avoid duplicate KV writes.
Model teardown drains the borrowed queue before releasing recordings.

Check the final resident hit counts and attention and expert counts
for every split. A hit skips direct custom-op callbacks. Include hits
multiplied by the corresponding expert count in the total. Queue switches
and host waits during recording have separate counters. A successful
layer probe alone cannot establish full-model coverage. The graph probe
in mode 6 also tests new token IDs, changed view offsets and shapes,
interrupted recording and rejected commands.

The existing OpenCL backend schedules attention, KV operations, RMSNorm,
RoPE, gating, dense and shared FFNs, residuals and vocabulary projection.
The model keeps its original mapped expert carriers. Its custom FFN
dispatch runs the same Q3_K kernels against the scheduler's queue and
uses device buffer copies to isolate input and output views from scratch.
The Q4_K token gather uses the same context. The CPU still builds the
graph and handles sampling. A layer request is not evidence of GPU use.
Check the actual per-operation backend counts on both prompt and decode,
the direct-call and embedding counters, admitted layers, and any CPU
fallback. A graph dispatch error fails the evaluation. Unload and disable
the experimental property to use the previous path.

Run fixture.py with --pipeline and then run the ARM64 pipeline-test
binary with argument graph, layer count 1 and pipeline value 0 or 2.
It compares single-token and 32-token embedding rows with ggml CPU
dequantization, then checks direct device chaining against the original
synchronous routed operator, including nonzero input and output offsets.

### Experimental Hexagon trunk with OpenCL routed experts

For an Android lab build only, request mmap, split mode none, zero
offloaded layers in the original request, zero expert cache and microbatches
of at most 32. With debug.mca.lco_cl=27, debug.mca.lco_graph=2 selects
HTP0 for the trunk before tensor placement. The model-owned private OpenCL
queue receives the routed FFN activation through a host custom node.
Pipeline 2 submits synchronously. Pipeline 3 submits before the shared
expert and waits at the join. Set debug.mca.lco_q3=14 for packed reads,
fused reduction and multi-row submission. Unset the lab properties and
reload to restore normal placement. The production build disables the lab.

Check the actual HTP KV allocation, FLASH_ATTN_EXT counts, split counts,
27 admitted OpenCL layers, callback counts and fallback log. CPU custom
nodes describe the transfer boundary. They do not prove GPU execution.
The implementation uses host copies and does not assume shared device
pointers. A missing HTP device leaves the requested placement intact.
GPU upload may stop early under pressure. Treat a partial run separately.

Build attention-test.cpp against ggml-base and the Hexagon backend, or
define MCA_TEST_OPENCL and link the OpenCL backend. Both modes run the
same masked FP16 KV, FP32 query fixture with scalar reference checks.
The reported 28-layer projection excludes the rest of the model.
Run pipeline-test with argument hybrid, layer count 1, pipeline 3 and
q3=14 to check asynchronous cancellation and bitwise parity of 1, 4, 16
and 32 rows against single-row replay using the same inputs.

### DSpark on the hybrid graph

Use the lab configuration above with pipeline 3, q3=15 and a matching
DSpark draft. Set debug.mca.h4_embeddings=1 before loading to place the
shared lookup on HTP too. Restore the previous value after unloading.
The draft follows the target's actual HTP device. Check both feature
injection and prediction in the DSpark graph logs. A single HTP split
should include both Markov projections on the prediction path. The
target sampler still runs on the host.

With joint-v1 metadata, a limit of seven starts at five. Check actual
width counts and target time in decodeTiming after at least 48 steps.
A window can keep its current width. Record admitted GPU layers even
when the runtime fallback count is zero. Compare elapsed time from send
separately from decode throughput.

Build dspark-taps-test.cpp against ggml-base and the Hexagon backend
to exercise five strided feature writes with reordered destinations.
This checks transport only. Compare actual features and logits against
a reference before drawing conclusions about model quality.

### HTP control for the same DSpark draft

For an HTP-only comparison, leave lco_cl, lco_graph, lco_q3 and lco_pipe
unset. Use the same diagnostic build and embedding setting, request all
layers with n_gpu_layers=-1, split_mode=none, n_cpu_moe=0 and an elastic
moe_cache_mib=3072. The existing expert cache selects the target HTP
device and passes it to the draft loader. Check the allocated slot count
instead of assuming the full requested budget was granted.

Match the DSpark trunk and draft device names with the actual graph
assignments. For five proposed tokens, check the six-row verification
graph, all 81 routed projections and 28 flash attention nodes, as well
as completed HTP batches. Graph split counts include routing boundaries.
Host-side expert preparation and transport can still dominate the run.
Report decodeTraffic separately from prompt traffic. Transfer wait time
can overlap target time and must not be added to it.
