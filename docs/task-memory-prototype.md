# Task memory preview

This fork experiments with local intersession task memory in the separate, debuggable `io.github.mariepop13.auvlo.memorypreview` Android application. The standard debug and release applications do not enable the preview memory paths. The preview uses the existing Skydive voice session text submission and display annotation transport; it does not declare a remote memory tool or require another paid API.

## Task card

Enable **Task memory** once from the preview menu. Enabling replaces the fictional test note. The locally saved card has three bounded fields: goal, progress, and proposed next step. A freshly started, ready voice session receives the card as historical context plus the checkpoint format. If the card is empty, only the checkpoint format is sent. A missing delivery receipt never triggers a replay in that session.

Auvie can update the card by rendering an existing text annotation or status label beginning with `MEMORY_CARD_V1` and containing exactly the ordered fields `Goal:`, `Progress:` and `Next:`. The parser accepts spaces, tabs, and line feeds between those field markers, including a line break after a marker, while rejecting multiline values, duplicate markers, malformed or oversized data, and obvious secrets or links. At most eight distinct valid updates can be attempted per session, at least five seconds apart. Neither ordinary labels, keyboard input, pen marks, raw annotation history, audio nor screenshots are stored by memory. The input validation is defense in depth; the user should not include sensitive information.

Each installation stores a single atomic card in its app-private no-backup directory, scoped to a local hash of the existing sign-in workspace ID. No bearer token is included in the card or its transmission. Account switches and sign-out clear the local memory. The user can view the card, edit it while idle, pause it, clear it or disable and erase it. Pause, clear and disable revoke further capture in the current session; they cannot retract information already sent to the service.

The text submission is a user-style inference turn, not a privileged or inert context channel. Accordingly, a memory-enabled session starts with native device input controls locked; only rendered annotations are allowed while locked. A receipt does not authorize actions. The explicit **Enable device controls** menu action unlocks once the receipt is confirmed, invalidates earlier frame generations and cancels queued gesture input. It does not authorize unrelated or autonomous actions. This client-side gate covers native device interactions, not other capabilities the remote service might independently have. If the receipt is not confirmed, stop and start a new session rather than replaying the note.

## Synthetic checkpoints

The fictional-note mode remains available for local transport tests. The initial fixed note and the bounded synthetic annotation format are deliberately separate from real task memory. When enabled, it can send one synthetic note per manually started voice session. Saving fictional annotations is a separate opt-in; valid codes use ORCHID, CEDAR or QUARTZ followed by three ASCII digits. Natural annotations such as `memory cedar 123` or `mémoire orchid 742`, and the earlier explicit `MEMORY_PROBE_SAVE:ORCHID-123` format, are accepted after consent. Only a normally rendered eligible annotation can replace the note. An uncertain send is never retried. Turning off automatic notes deletes the fixture, and enabling actual task memory replaces it.

## Build and validation

Use JDK 21 and the configured Android SDK:

```sh
node --test tests/*.test.mjs
./gradlew testDebugUnitTest lintRelease
./gradlew assembleMemoryPreview
```

The `MemoryProbeResumeTest`, `TaskCardStoreTest` and `TaskMemorySessionTest` JVM tests cover storage, parsing, scope, pause/clear, one-shot submission and the delivery/actuation gate. The Node tests cover the gated native dispatcher and transport validation with a simulated peer. This does not establish compatibility for other accounts, platforms, or future service versions.

### Live validation on the owner's Galaxy Z Fold

On 2026-12-22, the owner tested the isolated preview on the Fold. The synthetic path delivered an initial note, then stored a new checkpoint from a rendered annotation and recalled it in a fresh session. The owner also confirmed the real three-field task card for a fictional diorama was automatically saved and visible in the menu, followed by correct recall after Stop and a new session. A later explicit full process stop left the nonempty card unchanged; after reopening the preview, the owner shared a capture showing Auvie recalled the missing figurine without the card being opened. These checks demonstrate the tested write, store and recall path on this device, not native service memory or universal compatibility. Automatic production of cards depends on Auvie emitting an eligible annotation.

The owner spoke short phrases; Auvlo's current Android playback is disabled, so the test asks Auvie to write a response rather than speak. A visible annotation alone is not proof of saving: confirm **Task card saved locally** or inspect the card, then hide the card before testing recall.

## Offline fixtures and Android process-boundary tests

The separate debug-only `TaskMemoryPrototype` models a local archive per synthetic account. A snapshot contains task and virtual-file metadata only; note bodies are available in bounded pages for the current epoch and revision. Updates validate references and atomically replace the archive. Pausing hides a retained archive; resuming and clearing invalidate earlier versions. This fixture is not wired to the live service or the real card.

Run `./gradlew :app:testDebugUnitTest --tests 'io.github.mariepop13.auvlo.memory.TaskMemoryPrototypeTest'`. The two instrumentation restart methods must be run separately, in order, with the same unused fixture token and a chosen device or emulator with a matching Auvlo Dev app and test APK already installed. They exercise only their dedicated app-private fixture. A failed run may leave that fixture behind; use a new token next time.

```sh
# Set SERIAL to the explicitly chosen test device's ADB serial.
RUN=fixture20261222a
TEST_CLASS='io.github.mariepop13.auvlo.memory.TaskMemoryRestartTest'
RUNNER=io.github.mariepop13.auvlo.debug.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$SERIAL" shell am instrument -w -e memoryFixtureRun "$RUN" \
  -e class "$TEST_CLASS#seedFixtureInFirstInvocation" "$RUNNER"
adb -s "$SERIAL" shell am instrument -w -e memoryFixtureRun "$RUN" \
  -e class "$TEST_CLASS#verifyFixtureInSecondInvocation" "$RUNNER"
```

The separate `AuvloVoiceAppendLoopbackTest` runs the packaged QuickJS runtime against a simulated peer and checks matching and mismatched delivery receipts. It does not use the real service. Both restart fixture invocations and both loopback methods passed on the Fold before the live-preview tests.

## Research references

- https://github.com/colonelpanic8/freefall/blob/main/docs/protocol.md#task-history-on-reconnect
- https://github.com/Whom001x/Skydive-Android/blob/b185fe747b208b71162f83394586e7ce83457cb3/app/src/main/java/app/skydive/companion/SessionMemory.kt
