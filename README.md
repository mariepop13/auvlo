<p align="center">
  <img src="app/src/main/res/drawable-nodpi/auvlo_manta.png" width="156" alt="Auvie, a smiling turquoise manta ray">
</p>
<h1 align="center">Auvlo</h1>
<p align="center"><strong>Talk to Auvie while you use your Android phone.</strong></p>
<p align="center"><a href="#get-started">Get started</a> · <a href="#memory-preview">Memory preview</a> · <a href="#develop">Build locally</a></p>

“Where do I turn off notifications for this app?” Start a voice session and ask Auvie to show you. The little manta follows the pointer so you can see where Auvie is working. Tap **Stop** when you’re done.

Auvlo is an independent Android fork of [Joyride](https://github.com/fundotinc/joyride). It uses OpenAI’s Skydive service and is not affiliated with OpenAI.

## Get started

You need an **Android 13 or newer** ARM phone (32-bit or 64-bit) and a ChatGPT account with [Skydive access](https://openai.com/index/meet-skydive/). This fork is in development. Use a [local build](#develop) from this branch to try Auvlo. Upstream Joyride APKs do not include these changes.

1. Open Auvlo and tap the bubble three times to meet Auvie.
2. Sign in with ChatGPT. Choose **Enable app access** and select the accessibility service matching your build. On Samsung Galaxy, look under **Accessibility → Installed apps**.
3. Return to Auvlo, tap **Start** and review the Android sharing prompt.
4. Return to the app and tap **Stop** to end the session. Sessions end automatically after ten minutes.

**What you share.** During a session, the service receives your screen and microphone audio. Android Accessibility lets Auvlo read the focused window, tap, swipe and enter text. Muting the microphone leaves screen sharing and controls active. Avoid opening sensitive information during a session.

**Shortcuts.** Use Settings or the overflow menu to add a Quick Settings tile or home screen widget, enable session notifications, or choose a discreet cursor. The widget hides while a session is active. The tile and notification can stop an active session.

## Memory preview

In **Auvlo Memory Preview**, start from Home to see what Auvie will receive before you share your screen. Memory is optional. For example, keep a task called “Crochet” with “Finish row 20” as the next step.

| Session choice | What happens |
| --- | --- |
| **Automatic** | With consent, Auvie receives a limited recap and can save new entries. Reading and editing manual tasks have separate permissions. |
| **Choose items** | Review specific notes and tasks for one read-only session. |
| **Without memory** | Skip the library and original task card for this session. |

The Library stores entries on this phone. Context included in a session is sent to the service. Auvie can misunderstand a request, so check saved changes in **Library**. Archived tasks can be restored. Read the [memory guide](docs/multi-note-memory.md) for limits and consent details.

## Develop

Use JDK 21, Android SDK 37, Build Tools 37.0.0 or 36.0.0, and Node 24+. Set `JAVA_HOME` and `ANDROID_HOME`.

| Local build | Gradle task | Application ID |
| --- | --- | --- |
| Auvlo Dev | `:app:assembleDebug` | `io.github.mariepop13.auvlo.debug` |
| Auvlo Memory Preview | `:app:assembleMemoryPreview` | `io.github.mariepop13.auvlo.memorypreview` |
| Auvlo | `:app:assembleRelease` | `io.github.mariepop13.auvlo` |

Run `./gradlew` with the task you want and find the APK under `app/build/outputs/apk/`. Only the memory preview enables the experimental library. Each application ID has separate storage. Updating an existing install requires the matching ID and signing certificate. Android installs these variants alongside existing installations with different IDs. They start with their own storage and require sign-in and permissions.

```sh
./gradlew testDebugUnitTest lintRelease
node --test tests/*.test.mjs
./gradlew connectedDebugAndroidTest  # Set ANDROID_SERIAL first
```

The [device benchmark](docs/benchmark.md) runs locally without a ChatGPT account.

## Release

Bump `versionCode` and `versionName` in `app/build.gradle.kts`. Point `SKYDROID_KEY_DIR` (default `~/.local/share/skydroid`) at the original `release.p12` (alias `skydroid`) and its one-line `password` file.

Run `./scripts/release.sh` to test, sign, and verify. Attach `auvlo.apk` and `auvlo.apk.sha256` from `app/build/outputs/apk/release/` to a private GitHub Release.

## Credits

Auvlo is maintained by [mariepop13](https://github.com/mariepop13). Based on [Joyride by fun.inc](https://github.com/fundotinc/joyride) under the [MIT License](LICENSE). The setup renderer and animation adapt [nOS artwork and code under Apache 2.0](app/src/main/assets/licenses/nos-setup.txt). See **About Auvlo → Open-source licenses** in the app.
