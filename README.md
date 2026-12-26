<p align="center">
  <img src="app/src/main/res/drawable-nodpi/auvlo_manta.png" width="156" alt="Auvie, a smiling turquoise manta ray">
</p>
<h1 align="center">Auvlo</h1>
<p align="center"><strong>Talk to Auvie while you use your Android phone.</strong></p>
<p align="center"><a href="https://github.com/mariepop13/auvlo/releases/latest/download/auvlo.apk"><strong>Download Auvlo APK</strong></a> · <a href="#get-started">Get started</a> · <a href="#memory-and-tasks">Memory and tasks</a> · <a href="#develop">Build locally</a></p>

“Where do I turn off notifications for this app?” Start a voice session and ask Auvie to show you. The little manta follows the pointer so you can see where Auvie is working. Tap **Stop** when you’re done.

Auvlo is an independent Android fork of [Joyride](https://github.com/fundotinc/joyride). It uses OpenAI’s Skydive service and is not affiliated with OpenAI.

## Get started

You need an **Android 13 or newer** ARM phone (32-bit or 64-bit) and a ChatGPT account with [Skydive access](https://openai.com/index/meet-skydive/). One APK supports both ARM architectures.

Open the [latest release](https://github.com/mariepop13/auvlo/releases/latest) and download **auvlo.apk** under Assets. Open the file on your phone and follow the Android installation prompts. The source archives and checksum are optional. To verify the download on Linux, save **auvlo.apk.sha256** beside the APK and run `sha256sum -c auvlo.apk.sha256`.

Auvlo installs alongside Joyride and Memory Preview. Sign in again and review permissions. Your preview notes and tasks stay in the preview app.

1. Open Auvlo and tap the bubble three times to meet Auvie.
2. Sign in with ChatGPT. Choose **Enable app access** and select the accessibility service matching your build. On Samsung Galaxy, look under **Accessibility → Installed apps**.
3. Return to Auvlo, tap **Start**, review what Auvie will receive and confirm the Android sharing prompt.
4. Return to the app and tap **Stop** to end the session. Settings → Session duration sets a local maximum of 10 (default), 20 or 30 minutes. Auvlo warns you one minute before the local cutoff. The 30-minute option is provisional and may change as service limits are confirmed. Skydive may end the session earlier. Auvlo never starts a replacement session automatically.

**What you share.** During a session, the service receives your screen and microphone audio. Android Accessibility lets Auvlo read the focused window, tap, swipe and enter text. Muting the microphone leaves screen sharing and controls active. Avoid opening sensitive information during a session.

**Shortcuts.** Under Settings → Quick access, choose Voice, Text or Ask every time for the Quick Settings tile. The widget starts voice. Shortcut memory is separate from Device controls, which defaults to Ask every time. Android permissions still apply. The Quick Settings tile dismisses its temporary screen after the sharing prompt without pressing Home. Full-screen sharing can expose the previous app immediately. If Android offers single-app sharing, the system controls which app appears and what is captured. Cancelling does not start a session.

**Resuming work.** With Automatic memory, eligible open tasks may appear in the next recap. Explicit short research requests in English or French can create a local task after typed delivery. Voice and other requests depend on model annotations. Check Tasks for the saved entry. Ask to continue explicitly. With Automatic memory active, a short unsent text draft can be recovered locally for one hour after the session ends. Tap Auvie in your next automatic text session to restore or discard it. Drafts are excluded from recaps. Recovery is unavailable after revocation, for uncertain sends or if Android kills the app before it can save.

## Memory and tasks

In **Auvlo**, start from Home to see what Auvie will receive before you share your screen. Memory is optional. Tap **Enable Library** on the session review screen to set it up. Automatic sharing stays off until you enable it in **Settings → Memory & tasks**. Choose **Full access** to approve automatic memory and task permissions together, or **Customize access** to choose them individually. Manual notes are never shared automatically. For example, keep a task called “Crochet” with “Finish row 20” as the next step.

| Session choice | What happens |
| --- | --- |
| **Automatic** | With consent, Auvie receives a limited recap and can save new entries. Reading and editing manual tasks have separate permissions. |
| **Choose items** | Review specific notes and tasks for one read-only session. |
| **Original task card** | Review and share the original card when available, without library entries. |
| **Without memory** | Skip the library and original task card for this session. |

**Enable device controls for this session** starts unchecked when you review memory. Check it to let Auvie tap, scroll and type after the service confirms receipt. You can also enable controls later from the session menu. **Full access** applies to memory only. **Without memory** keeps the usual phone controls.

The Library stores entries on this phone. Context included in a session is sent to the service. Auvie can misunderstand a request, so check saved changes in **Library**. Archived tasks can be restored. Read the [memory guide](docs/multi-note-memory.md) for limits and consent details.

## Develop

Use JDK 21, Android SDK 37, Build Tools 37.0.0 or 36.0.0, and Node 24+. Set `JAVA_HOME` and `ANDROID_HOME`.

| Local build | Gradle task | Application ID |
| --- | --- | --- |
| Auvlo Dev | `:app:assembleDebug` | `io.github.mariepop13.auvlo.debug` |
| Auvlo Memory Preview | `:app:assembleMemoryPreview` | `io.github.mariepop13.auvlo.memorypreview` |
| Auvlo | `:app:assembleRelease` | `io.github.mariepop13.auvlo` |

Run `./gradlew` with the task you want and find the APK under `app/build/outputs/apk/`. Auvlo and Memory Preview offer the optional library. Developer samples are exclusive to Memory Preview. Each application ID has separate storage. Updating an existing install requires the matching ID and signing certificate. Android installs these variants alongside existing installations with different IDs. Online sessions require sign-in and the relevant system permissions.

Build Auvlo Dev on Linux or WSL with Android NDK 28.2.13676358 and the
verified LiteRT-LM C archive. The [local image build guide](plans/feature-local-image-reading.md)
describes how to provide the archive and verify the native runtime. On 64-bit
Auvlo Dev, **Read a photo locally** is available before sign-in. Import the
supported Gemma model separately. Android may use the network to retrieve a
photo you choose from an online photo provider. Inference runs on the device.

```sh
./gradlew testDebugUnitTest lintRelease
node --test tests/*.test.mjs
./gradlew connectedDebugAndroidTest  # Set ANDROID_SERIAL first
```

The [device benchmark](docs/benchmark.md) runs locally without a ChatGPT account.

## Release

Bump `versionCode` and `versionName` in `app/build.gradle.kts`. Use the dedicated Auvlo PKCS12 keystore `release.p12` (alias `auvlo`) and a one-line `password` file in `~/.local/share/auvlo/signing` or set `AUVLO_KEY_DIR` to a private directory outside the repository. Back up the encrypted keystore offline and keep the password separately. Updates require the same signing key.

Run `./scripts/release.sh` to test, sign, and verify. Gradle produces an unsigned APK. The script signs it locally after validation. Attach only `auvlo.apk` and `auvlo.apk.sha256` from `app/build/outputs/apk/release/` to a draft GitHub Release. Verify the tag, certificate and both assets before publishing.

## Credits

Auvlo is maintained by [mariepop13](https://github.com/mariepop13). Based on [Joyride by fun.inc](https://github.com/fundotinc/joyride) under the [MIT License](LICENSE). The setup renderer and animation adapt [nOS artwork and code under Apache 2.0](app/src/main/assets/licenses/nos-setup.txt). See **About Auvlo → Open-source licenses** in the app.
