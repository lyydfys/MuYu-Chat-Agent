# MiniCPM5 LES1 expert buffers on Hexagon

The [MCA DSpark package](https://www.modelscope.cn/models/lyydfys/MCA-MiniCPM5-15B-A2.5B-DSpark)
selects this path in Hexagon Android builds without system properties.
The app checks the published target and sibling draft hashes before
recommending the paired profile. Keep the target name and dflash2.gguf in
the same directory. An explicit CPU request, an incompatible microbatch
or an ordinary cache budget keeps the generic route. Check native logs for
actual placement before reporting the number of resident layers.

For diagnostic overrides only, build with the Hexagon backend and
`-DMCA_HTP_SLIDE_LAB=ON`. The OpenCL experiment is independent. For a pure
HTP comparison leave its runtime properties unset. With the model unloaded,
set `debug.mca.htp_slide=1` for the experimental load only. Restore the
previous value afterwards. Use the existing HTP profile with elastic expert
cache, a 6144 MiB ceiling, 16K context, microbatch 32, and no CPU share.
A ceiling of 4096 MiB or less retains the normal cache. Keep the embedding
setting and DSpark parameters identical in both arms.

## Memory and graph behavior

Only the supported 27-layer LES1 Q3_K layout qualifies. Preserve the model
mapping for fallback. Each resident layer receives three padded weight
banks, one per projection. On load the original HTP packer reads each
interleaved slice once. Slot e always contains expert e, so the graph uses
the original router IDs without a host slot-map round trip. The existing
Hexagon batcher checks the simultaneous address footprint. FastRPC registers
delayed mappings and the DSP reuses or evicts mappings at batch boundaries.
This implementation does not pre-map a future layer or change the DSP ABI.

Each layer has 160 experts of 1,351,680 bytes. Allow one additional slot
and a guard page per projection. The full plan rounds up to 5604 MiB.
An elastic load reserves 1536 MiB plus the context allowance and 640 MiB
for a draft. With 16K context and DSpark the full plan needs at least
8292 MiB available after loading dense weights. If only part fits, a
contiguous suffix receives resident banks and the prefix shares a demand
cache. The minimum partial plan fits five banks (one resident layer and
four layers of demand capacity). Only the explicit experimental initializer
can activate it, even when the actual allocation falls below 4096 MiB.
A budget below this minimum, or a failed context allocation,
uses the ordinary cache. Cancellation stops packing. A successful allocation
does not prove that FastRPC registration or graph execution will succeed.
Actual DSP execution failures must be reported.

## Verification

Run the CTest target `mca_moe_lco_window`. Its executable also accepts an
optional 21,626,880-byte fixture of 16 original LES1 experts. This verifies
source offsets and projection order before the device packer. It cannot
measure the address-window turnover cost or validate HVX numerics.

For device tests record the actual `MCA LES: resident=` line, preparation
time, peak memory, graph assignments, HTP batch completions, decode traffic,
thermal state, first visible text and throughput from send. Validate fixed
routes and logits against the demand cache before comparing speed. Exercise
1, 6, 16, 27 and 32 rows, repeated passes beyond the mapping window,
cancellation, unloading, reload and a low-memory retry. At 27 resident layers
expect 4320 logical slots and no demand uploads. Mapping activity and initial
packing are separate costs. An empty cache counter alone cannot verify that
the graph used these weights. Restore the property and reload to revert.
