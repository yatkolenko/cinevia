# Build and verification

Use JDK 21, Android SDK 36, Build Tools 35.0.0 and the checked-in wrapper. The version pairing follows the [AGP compatibility table](https://developer.android.com/build/releases/agp-8-13-0-release-notes).

```sh
./scripts/commits.sh
./gradlew clean spotlessCheck :core:test :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
apk=app/build/outputs/apk/debug/app-debug.apk
python3 scripts/check_apk.py "$apk"
"$ANDROID_HOME/build-tools/35.0.0/zipalign" -c -P 16 4 "$apk"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose "$apk"
shasum -a 256 "$apk"
```

Use a dedicated Android TV emulator with a fresh profile for instrumentation. The test runner installs and removes a debug application. Keep personal installations disconnected.

```sh
./gradlew :app:connectedDebugAndroidTest
```

The [Android workflow](../.github/workflows/check.yml) builds test and debug packages and runs the JVM suite, formatting, Lint and commit checks. A separate job archives a debug APK and SHA-256 file on main and manual runs. The device tests run locally. Neither peer test needs a tracker, external index or internet access. This keeps public swarms out of CI.

## Online catalog

Cinemeta is enabled on first launch. Playback fixtures live in the instrumentation APK under androidTest/assets/fixtures. The installed app contains no test reels. The optional live search test requires a fresh Russian-language TV emulator and network access.

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.liveCatalog=true
```

Debug builds can set the environment variable `CINEVIA_VIDEO_SOURCE` to a trusted, public HTTPS add-on base before invoking Gradle. The address is readable in the resulting APK. Never use a token, private configuration or credentials here. Release builds ignore this option. An address saved on the TV takes precedence. Resetting sources restores the default Torrentio address.

Passing `-Pandroid.testInstrumentationRunnerArguments.liveVersions=true` as well checks the stream listing without starting playback. The test stops at the P2P consent prompt. Use a fresh profile with no saved consent. Passing `-Pandroid.testInstrumentationRunnerArguments.livePlayback=true` tests direct HTTPS playback, seeking and saved progress with a Wikimedia Commons film. The separate `timing=true` test feeds edits to the view model and logs frame gaps under CineviaTiming. It does not measure physical key latency. Live services and TV performance vary, so these checks stay out of CI.

The optional JVM check `CINEVIA_CHARTS=yes ./gradlew :core:test --rerun --tests tv.cinevia.core.MovieChartsTest.liveChartMetadata` reads public chart metadata without opening a stream. The chart tests also use local fixtures to verify the period and ordering. The live Android catalog test checks the longer lists, franchise navigation and season selection.

The optional listing matrix checks the four film series using metadata only. It never opens a peer connection or video URL. With an uncredentialed public add-on configured, run the following command from the repo root.

```sh
CINEVIA_LISTINGS=yes ./gradlew :core:test --rerun-tasks --tests tv.cinevia.core.SelectionTest.liveCatalogMatrix
```

Reported seed counts, audio labels and resolutions come from listings. Only actual playback can confirm track availability and first frame.

## Home scrolling

On the same Android TV emulator, run the following command for each build. Use the same display resolution, graphics backend and CPU allocation. Wait for other builds to finish before taking measurements.

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=tv.cinevia.HomeNavigationTest -Pandroid.testInstrumentationRunnerArguments.homeBenchmark=true
```

The test waits for the initial catalog request to finish, replaces the rows in memory with five sets of synthetic local artwork and replays the same D-pad route twice. The `CineviaHome` log records the visited cards, median and 90th percentile frame times in milliseconds for each pass. Each pass moves right three times, back to the first card, down four rows, right and left, then up four rows. Five returns from a local detail record the first and longest frame. The test then moves from the restored card to the tenth, opens More and checks Back. Compare matching routes. Software-rendered emulator timings do not predict frame rates on physical TV hardware.

On December 18, 2026, two consecutive local debug runs used the same API 36 x86_64 TV emulator, 1280 × 720, four virtual CPUs and SwiftShader. Each started on the first card of the first row. Both visited the same 16 card positions per pass. The 0.1.7 run used the same route and return measurements with its original row names. Frame times are from Android FrameMetrics in milliseconds. The last column is the median duration of the first frame across five returns, excluding remote input latency.

| Build | First pass median / p90 | Second pass median / p90 | Frames over 50 ms | First frame on return |
| --- | ---: | ---: | ---: | ---: |
| 0.1.7 | 54 / 118 | 49 / 68 | 50 of 84 | 425 |
| 0.1.8 | 31 / 40 | 29 / 39 | 4 of 89 | 126 |

## Private audio test

For personal device tests only, use a local debug build. Keep this APK private. The optional [decoder](../NOTICE.md) is absent from the default build and from release variants.

```sh
./gradlew -PcineviaLocalAudio=true :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew -PcineviaLocalAudio=true -Pandroid.testInstrumentationRunnerArguments.class=tv.cinevia.AudioOutputTest :app:connectedDebugAndroidTest
```

The test decodes synthetic AC-3 stereo and E-AC-3 5.1 with the tone confined to the center channel. It verifies nonzero samples on both PCM 16-bit output channels before Android sends them to the device. It cannot verify the HDMI receiver or speakers. The generated fixtures are only in the test APK.

## Local P2P playback test

Run `TvPlaybackTest#firstBadPieceFallsBackToPlayableVideo` with the Android test runner on an emulator without saved P2P consent. The first loopback peer returns corrupt data. The second serves a 720p test clip. The test checks fallback, playback, seeking and navigation without public discovery.

The JVM suite includes a peer that delays data permission by 5.1 seconds and two peers that each disconnect after delivering half a piece. The Android test `TvPlaybackTest#corruptVideoHasSpecificErrorAndNeverReachesPlayer` verifies that a corrupt first piece stays out of playback and triggers a specific error. With a rate-limited loopback seed, use the additional runner argument `slowSeed=true` to check the progress indicator.

The loopback test `fullBufferRefillsWithoutPausingOrSeeking` fills a 4 MiB ring while playing a local reel. It checks that the reader moves, new pieces arrive and the ring refills within the same cap. The pause test also checks that more pieces arrive while the playhead stays still and seeks beyond the original RAM buffer without new seed requests. To include a minute of inactivity and capture the dimmed and restored screen, run on a TV emulator with at least 1.1 GiB free.

```sh
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=tv.cinevia.TvPlaybackTest#pausedPlayerBuildsAndUsesVerifiedReserve -Pandroid.testInstrumentationRunnerArguments.pauseIdle=true
```

To test a separate BitTorrent implementation, seed `app/src/androidTest/assets/fixtures/orbit0.mp4` as a single-file v1 torrent with 64 KiB pieces or larger pieces (e.g. 2 MiB to exercise slow startup). Bind the seed to loopback only, disable DHT, trackers, local discovery and port mapping, and use an isolated test profile. Set `CINEVIA_LOCAL_PORT` to its TCP port and `CINEVIA_LOCAL_HASH` to its 40-character v1 hash for `./gradlew :core:test --rerun --tests tv.cinevia.core.SwarmTest.independentLoopbackSeed`. For the Android test, use `adb reverse tcp:38514 tcp:$CINEVIA_LOCAL_PORT` and pass runner arguments `loopbackPort=38514` and `loopbackHash` with the same hash. Remove the mapping with `adb reverse --remove tcp:38514` afterwards.

## Local verification of 0.1.0

| Environment | Scope |
| --- | --- |
| Intel Mac, macOS 15.8.3, Temurin 21 | Gradle builds, formatting, Android Lint and eight JVM tests |
| Android TV AVD, Android 16 API 36, x86_64, 1280 × 720 | Two instrumentation tests. Remote focus recovery and playback through Media3 using a loopback TCP seed with a 128 KiB piece window |
| Same TV AVD, manual | Cold launch, first frame, seeking, pause, RU to EN track switch, cold resume, separate 20 and 36 second cuts, episode countdown and transition to S01E02 |
| Network smoke checks | Cinemeta listings, Wikimedia Commons metadata, an HTTP 403 during development followed by playback and seeking of a 480p VP9 stream with Opus audio after identifying the client |
| APK inspection | ARM64, ARMv7, x86 and x86_64 native dependencies. ELF and ZIP alignment checks for [16 KiB pages](https://developer.android.com/guide/practices/page-sizes) |

The storage stress test constructs a logical file larger than the available filesystem and reads the last byte using a generated piece. It never fills the physical disk. The peer fixture serves an original test reel. No public swarm, specific third-party stream index, live HLS/DASH service, physical TV, ARM playback, 16 KiB runtime, voice recognizer, 4K HDR, Dolby Vision or Atmos hardware was qualified.

## Release signing

Keep a dedicated long-lived release key and backups outside the checkout. Never use a debug key for a release. With an existing keystore, define KEYSTORE and SIGN_ALIAS in the shell. Let apksigner prompt for passwords.

```sh
./gradlew :app:assembleRelease
tools="$ANDROID_HOME/build-tools/35.0.0"
"$tools/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$SIGN_ALIAS" \
  --out cinevia-release.apk app/build/outputs/apk/release/app-release-unsigned.apk
"$tools/apksigner" verify --print-certs cinevia-release.apk
shasum -a 256 cinevia-release.apk
```

Compare the displayed certificate SHA-256 with the fingerprint stored separately for your key. For automated releases, protect the release environment and tags. Configure STORE_B64, STORE_PASS, KEY_PASS and SIGN_ALIAS as environment secrets and CERT_SHA256 as a lowercase hexadecimal environment variable. Increment versionCode and versionName before creating a matching stable vMAJOR.MINOR.PATCH tag. The [release workflow](../.github/workflows/release.yml) checks that the tag points to a commit on main. It builds and inspects the unsigned APK before requesting approval. Verify the commit and CI results before approving the release environment. The signing job receives only the APK, checks the certificate and alignment, and passes the signed APK and checksum to a separate publishing job. A missing key or incorrect digest fails the workflow.
