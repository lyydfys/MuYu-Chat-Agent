# LiteRT Qualcomm dispatch runtime

`jniLibs/arm64-v8a/libLiteRtDispatch_Qualcomm.so` and
`jniLibs/arm64-v8a/libLiteRtCompilerPlugin_Qualcomm.so` are the official
Qualcomm dispatch/compiler plugins from Google Maven
`com.google.ai.edge.litert:litert-npu-runtime-qualcomm:2.5.0` (matching the
`litert-ynnpack:2.5.0` / `litert-gpu:2.5.0` runtime pulled by
`litertlm-android:0.21.0`, exporting `LiteRtDispatchQueryInterface`).

`https://dl.google.com/dl/android/maven2/com/google/ai/edge/litert/litert-npu-runtime-qualcomm/2.5.0/litert-npu-runtime-qualcomm-2.5.0.aar`

The vendored plugin SHA-256 is:

`fd9bf0a5f08ead80557e8a51f29381abdec750e3db49f18985354a0b5cde126e`

The compiler plugin SHA-256 is:

`bf201f63d202f0a162ea4e8526691b18b67f7e1b657cdb33215925bd2d5b5b98`

The APK stores dispatch, QNN HTP and QNN System once in
`assets/litert-qualcomm/arm64-v8a`. The build compares these files byte for
byte across the vendored sets. Each transport keeps its own Stub/Skel pair.
The runtime stages and verifies the complete set in its private directory.

The app-private `runtime-assets` tree follows the five-file Qualcomm layout
used by the Edge Gallery APKs (dispatch, QNN system/HTP, and the matching HTP
Stub/Skel pair). Its QNN/HTP binaries are the matching QAIRT 2.47 set; the
dispatch binary is the LiteRT 2.5.0 build paired with this app's LiteRT-LM
0.21.0 runtime. Precompiled Qualcomm models require only dispatch plus the
coherent QNN/HTP set. The compiler plugin is optional: when a caller provides
it in the selected variant directory, or once in the generic V81 asset root,
the stager carries it into the private directory; the production APK sync
currently excludes it because its QNN IR/Saver dependencies must be shipped
as a matching generic/JIT QAIRT set. This keeps the precompiled path on one
coherent QAIRT runtime instead of resolving the GenieX AAR's QAIRT `2.45.0`
libraries. The vendored LiteRT v2.2 plugin and QNN set are built against QAIRT
`2.47.0.260601114230`; a graph-only bundle may select these assets only when it
declares that exact build. Other or incomplete build IDs continue through the
generic runtime path, where native load and graph smoke remain the compatibility
authority. Gradle verifies the packaged asset sets, while the app-private stager
verifies every runtime file's length and SHA-256 before publication.

## Edge Gallery transport selection

The Edge Gallery Qualcomm APKs use the same LiteRT dispatch entry point with an
HTP transport matched to the target family:

| SoC hint | Edge Gallery reference | HTP files | MCA staged variant |
|---|---|---|---|
| `SM8550` / `SM8550P` | SM8550 APK | `libQnnHtpV73Skel.so`, `libQnnHtpV73Stub.so` | `v73` |
| `SM8650` / `SM8650P` | SM8650 APK | `libQnnHtpV75Skel.so`, `libQnnHtpV75Stub.so` | `v75` |
| `SM8750` / `SM8750P` | SM8750 APK | `libQnnHtpV79Skel.so`, `libQnnHtpV79Stub.so` | `v79` |
| `SM8850` / `SM8850P` | SM8850 APK | `libQnnHtpV81Skel.so`, `libQnnHtpV81Stub.so` | `v81` |
| missing, unknown, or another SoC | no device-specific claim | OEM/APK generic discovery | no packaged override |

The SoC value only selects a packaged transport preference. It never blocks
model import, download, or load. An unknown value continues through generic
OEM/APK discovery, and real LiteRT native load/graph execution decides whether
that path works. The V81 asset layout is retained for explicit `SM8850`
selection, while an explicit `SM8750` hint selects the V79 asset subtree. The
returned stage records the selected variant, fingerprint prefix, and whether
the stage was reused; when staging is unavailable, the caller continues with
its generic native-directory path and preserves the same runtime-load
authority.
