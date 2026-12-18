# cinevia

[Русский](README.ru.md) · [Build and install](#build-and-install) · [Remote demo](docs/remote.mp4) · [Architecture](docs/design.md)

![Android TV 8.0 and up](https://img.shields.io/badge/Android_TV-8.0%2B-C5F86F?style=flat-square) ![Interface languages](https://img.shields.io/badge/UI-RU_%2F_EN-333743?style=flat-square)

Choose a cut, see which audio track actually plays, and pick up where you left off. cinevia is a Kotlin app for Android TV and Google TV. Its built-in shorts work offline, including the first launch. The app has no sign-in, ads or telemetry.

![Home screen on an Android TV API 36 emulator](docs/home.png)

Press **OK** to play. Move right to **Версии** to compare two cuts of the first short. The extended version lasts 36 seconds. The theatrical demo ends after 20 seconds. Each remembers its own position. Switch the interface to English with the gear in the left rail and the first button in Settings.

## Build and install

Use JDK 21, Android SDK Platform 36, Build Tools 35.0.0 and platform-tools. Set ANDROID_HOME or create a local.properties file with sdk.dir pointing to the SDK. The wrapper downloads Gradle 8.13 and verifies its SHA-256 digest.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

You can also copy the APK to the TV and open it with a file manager. Allow that installer to install apps when Android prompts. Launch cinevia from the TV app grid. A debug APK can update another build only when both share the same signing key. Removing an incompatible installation erases local data. See [signing and verification](docs/build.md).

## Watch with a remote

| Key | Action |
| --- | --- |
| Arrows, OK, Back | Move focus, select, go back |
| OK during playback | Show controls and available audio, subtitle and quality options |
| Left or right with controls hidden | Seek 5 seconds. Hold to accelerate |
| Play/Pause | Toggle playback |
| Back during the next-episode countdown | Cancel the transition |

[Watch the short remote walkthrough](docs/remote.mp4). The screenshots and silent recording come from a 1280 × 720 Android TV emulator. The two audio tracks in the bundled reels are synthesized tones with different language tags.

![Edition choices with separate durations](docs/editions.png)

## Online playback

* In Settings, choose the Wikimedia Commons example to try a direct HTTPS stream without an add-on. Availability depends on Wikimedia and your connection.
* To search beyond the demo, select Cinemeta. Enter a trusted Stremio-compatible HTTPS add-on base or manifest address under **Video source**, then select **Save and enable**. No separate Stremio app is required. The source must advertise streams for the selected type and support IMDb identifiers. Use only material you are authorized to stream.
* Search accepts English and Russian. A system speech recognizer enables voice input. Online metadata may be in English. A match in the catalog does not guarantee a playable stream.
* The app handles direct files, HLS, DASH and selected BitTorrent v1 files. External web links are identified separately. DRM, accounts, provider-specific authorization headers and web player extraction are outside this build.

Source labels can conflict. The version list distinguishes a Russian hint from a track previously selected by the player. A track language cannot establish who dubbed a film or which cut a studio published. See [selection and limits](docs/design.md).

## Privacy and tests

The app keeps history, favorites, preferences and add-on settings locally. Online search sends the query to Cinemeta. Fetching versions sends a title or episode ID to your source. Media and image hosts see requests for their files. The Commons example contacts Wikimedia. P2P requires a separate confirmation before discovery starts. Peers, DHT nodes and trackers can see your IP address and the requested info hash. Leaving the player closes the session. See [security](SECURITY.md).

Run the checks in [the build guide](docs/build.md). [Contributing](CONTRIBUTING.md) and [third-party notices](NOTICE.md) cover test fixtures, dependencies and attribution.

Maintained by Dmytro Yatkolenko.

[Release history](CHANGELOG.md) · [Community guidelines](CODE_OF_CONDUCT.md)

## License

You can build and run the official project for personal, noncommercial use free of charge. To suggest a change, submit a pull request from your fork. Independent redistribution and commercial use require separate permission. Contact [Dmytro Yatkolenko](https://github.com/yatkolenko) for a written commercial agreement before using the project to earn revenue. See the [full terms](LICENSE). Third-party licenses still apply.
