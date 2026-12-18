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
