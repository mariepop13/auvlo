# Local image reading

Base: origin/develop at affed8e. Worktree: feature/local-image-reading.

- Reuse the validated single-image picker and strict status parser.
- Import the user-selected Gemma model into app-private storage and validate its size and checksum.
- Run the vision engine in an isolated Android service. The engine receives one image and a read-only model file descriptor.
- Verify debug build and UI picker flows on the emulator. Verify real-model inference on the Fold only after separate installation approval.

## Native model descriptor

The Linux or WSL debug build uses the official [LiteRT-LM v0.21.0 release](https://github.com/google-ai-edge/LiteRT-LM/releases/tag/v0.21.0)
with C API 1.2.0. Download `litert_lm_c_api-1.2.0.zip` from that release and point
`AUVLO_LITERT_C_ARCHIVE` to it, or put it in
`~/.cache/auvlo-litert-c/0.21.0/`. The build checks the release SHA-256,
packages the official Android binaries and notices, and compiles the JNI bridge
with Android NDK 28.2.13676358. The model is imported separately through the app.

Build the ARM64 debug APK and instrumented test under the shared WSL
heavy-work lock. Use `-PlocalImageEmulator=true` for x86_64 emulator QA.
The negative instrumented test checks that the isolated service reaches LiteRT
with a private-file descriptor. The opt-in `realLocalModel=true` test uses an
already imported Gemma 4 E2B and the bundled synthetic Pending image.

## Bounded warm-engine benchmark

The isolated process cannot open files in the app data directory. LiteRT-LM
C API 1.2.0 accepts a filesystem path for its cache but exposes no cache
descriptor. Keep the read-only model descriptor and do not grant the service
access to the app directory. There is no Auvlo-managed disk cache or persistent
cache to migrate, size, or invalidate.

Keep at most one engine in memory for up to 15 seconds of idle time, and only
reuse it within 60 seconds of loading. The engine is scoped to the isolated
service and the identity of the already-open model file. Atomic model
replacement changes that identity, and app updates restart the process.
Do not keep the binding when Android reports low memory. Release the engine
on lifecycle cleanup, memory callbacks, and request failure. Every analysis
creates and deletes its own conversation.

After approval for the physical benchmark, install the signed Dev and test
APKs with a compatible certificate. Keep the existing imported model. Use
the same device, fixture, CPU backend, unchanged prompt, and a comparable
starting thermal level. A new instrumentation run starts from a cold engine.
One run performs two back-to-back analyses, checks Pending on both, and
asserts a cold engine followed by warm reuse.

    adb -s "$FOLD_ADB_SERIAL" shell am instrument -w -r \
      -e class 'io.github.mariepop13.auvlo.localimage.LocalImageServiceTest#importedGemmaReusesEngineAcrossIndependentPendingReads' \
      -e realLocalModel true -e benchmarkWarmEngine true \
      io.github.mariepop13.auvlo.debug.test/androidx.test.runner.AndroidJUnitRunner

Compare the monotonic client-to-reply time with the 26.766-second Dev baseline.
The previous probe measured 9.044 seconds of engine creation and 14.910
seconds in vision and generation. Compare engine creation, conversation
creation, vision and generation, and the thermal values for each read. Keep
the timestamped AuvloLocalTiming entries. The new teardown metric covers
conversation teardown. Engine release now occurs separately. GPU and model
settings are outside this comparison. Capture service PSS during the idle
window if the benchmark scope permits it. An emulator without the real model
validates descriptor handoff and the failure path only. Remove the temporary
instrumentation package after the physical run.


### Measured results

One instrumented Fold run analyzed the same synthetic Pending image twice.
Both readings returned Pending. Each created a new native conversation.
The second reading reused the engine. The isolated service was absent after
the run, and the temporary instrumentation package was removed.

| Wall-clock phase | Previous Dev probe | Optimized cold | Optimized warm |
| --- | ---: | ---: | ---: |
| Client to reply | 26.766 s | 22.290 s | 6.231 s |
| Engine creation | 9.044 s | 8.969 s | 0 s |
| Vision and generation | 14.910 s | 11.677 s | 6.223 s |
| Android thermal status | 1 to 2 | 0 to 1 | 1 to 1 |

Different thermal conditions limit comparisons with the previous probe.
A service PSS sample was unavailable. The 45-second request timeout bounds
client waiting time. The synchronous native call may continue until it
returns or the isolated process stops. The 60-second window limits engine
reuse, not the duration of an active call.
