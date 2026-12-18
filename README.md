# cinevia

[Русский](README.ru.md) · [Build and install](#build-and-install) · [Architecture](docs/design.md)

![Android TV 8.0 and up](https://img.shields.io/badge/Android_TV-8.0%2B-C5F86F?style=flat-square) ![Interface languages](https://img.shields.io/badge/UI-RU_%2F_EN-333743?style=flat-square)

Choose a cut, see which audio track actually plays, and pick up where you left off. cinevia is a Kotlin app for Android TV and Google TV. The home screen opens the online catalog. The app has no sign-in, ads or telemetry.

Select Search in the left rail and enter a title. Press Down or choose **Results ↓** to reach the posters. If the TV keyboard captures the arrows, close it with Back. Choose **Audio & quality** for editions or **Play** for playback. A compatible source supplies the video. Switch the interface to English with the gear in the left rail and the first button in Settings.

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
| OK, then Up from Play/Pause | Focus the timeline. Use Left/Right to preview, OK to seek or Back to cancel. A pointer can drag the thumb |
| OK → Audio | Select a track or change player volume in 10% steps |
| Play/Pause | Toggle playback |
| Back during the next-episode countdown | Cancel the transition |

Home shows viewing history first when you have watched something. The next rows show the monthly, daily and yearly charts, top rated movies, new releases and series. Each row previews up to ten titles. Press Right on the last card to reach **More** and open the longer list. Favorites are in the left rail.

The [monthly](https://mdblist.com/lists/official/movies/justwatch-streaming-charts?rank=30) and [daily](https://mdblist.com/lists/official/movies/justwatch-streaming-charts?rank=1) charts track JustWatch interest in the United States. The [annual chart](https://docs.mdblist.com/docs/popular_lists) counts views by MDBList members over the past 12 months. A failed request hides the affected row and offers a retry. The Cinemeta year feed supplies new releases, sorted by release date and excluding future premieres.

**Top rated** sorts a Cinevia selection by individual KinoPoisk scores. The initial scores are a snapshot from December 18, 2026. Viewing a title refreshes its rating from rating.kinopoisk.ru at most once per day. The row is sorted again on the next catalog load. Its membership and order may differ from the official [KinoPoisk Top 250](https://www.kinopoisk.ru/lists/movies/top250/).

Press Down on a movie page to see other released films in the series. Cinevia knows the films in Harry Potter, The Hobbit, The Lord of the Rings and Home Alone locally. For other movies the row depends on links in Wikidata. Back returns to the previous movie.

The player shows the previous and next episode numbers beside the arrows. When the destination is in another season, the button includes the season number.

Choose a season and episode from a series page. History keeps the last position by episode and cut. Finishing an episode queues the next one across season boundaries. Open a title and select **Remove from Home** to hide it from Home while keeping the history entry and saved position.

## Online playback

* Cinemeta provides search and metadata. Torrentio is the default video source. To use another Stremio-compatible HTTPS add-on, choose **Change source** in Settings. No separate Stremio app is required. A search result does not guarantee a playable stream. Use only material you are authorized to stream.
* Find The Night Before Christmas (1951) in Search to play a direct HTTPS stream from Wikimedia Commons.
* Search accepts English and Russian. A system speech recognizer enables voice input. Result rows stay mounted independently of keyboard visibility.
* The app handles direct files, HLS, DASH and selected BitTorrent v1 files. External web links are identified separately. DRM, accounts, provider-specific authorization headers and web player extraction are outside this build.

Open **Audio & quality** to cycle through resolutions with OK or keep Auto. Move down to a voice and cut, then press OK to start. Source labels describe the whole file and can be inaccurate. Press OK and select **Audio** during playback to choose an actual track. If the TV is silent, try **Settings → Audio output → Stereo PCM** and restart playback. This uses the available decoders and mixes surround sound into two channels. **System** allows Android to choose the audio route.

The green line shows playback progress. The thicker white section shows how much is buffered ahead. The ≈ symbol marks a time estimate based on the fraction of remaining bytes in the cache. Variable bitrates affect this estimate. The ↓ figure averages incoming HTTP or peer data over approximately two seconds. It includes downloads while paused and drops to zero when playback uses only cached data.

Cinevia loads P2P video ahead while playing and paused. Once the buffer fills, new pieces replace the ones already read by the player. On pause the cache fills up to its limit or the end of the video. Pressing Play resumes consumption and frees slots for new pieces. **Settings → P2P buffer** lets you choose up to 8 GiB (default), up to 2 GiB or memory only. Cinevia reserves 1 GiB and uses at most half the remaining free space. Leaving the player releases the cache. During a pause with read-ahead, Cinevia requests up to 20 minutes of screen time and dims the picture after a minute of inactivity. Direct HTTPS playback uses the normal player buffer.

**Quality** shows the picture size, including cropped widescreen frames, and any compatible alternatives. Switching files reconnects to the source. Cinevia restores your position when the running times match.

Peer discovery starts after consent. Each candidate gets up to 11 seconds for metadata. Several peers can contribute to one piece. The startup percentage measures the first piece. The reader allows up to 14 seconds for initial data and 9 seconds of inactivity once the transfer starts. The first piece has a 45-second overall limit per candidate, including verification and retries. When startup stalls, Cinevia can check a second compatible source while the first is still connecting. Your chosen cut, voice and explicit resolution constrain the alternatives. A source may list seeds even when no peer is reachable. See [selection and limits](docs/design.md).

## Privacy and tests

The app keeps history, favorites, preferences and add-on settings locally. Online search sends the query to Cinemeta. The app fetches charts from MDBList and may cross-check a movie title and year with Cinemeta. Wikidata receives IMDb IDs for Russian titles and film series lookups. MyMemory translates public catalog descriptions. Missing translations can leave an original title or a short description. Posters keep the artwork supplied by the catalog. Public title translations and scores are cached locally. Viewing a rated film sends its KinoPoisk ID to the rating service. Fetching versions sends a title or episode ID to your source. Media and image hosts see requests for their files. The Commons example contacts Wikimedia. P2P requires a separate confirmation before discovery starts. Peers, DHT nodes and trackers can see your IP address and the requested info hash. Leaving the player closes the session. See [security](SECURITY.md).

Run the checks in [the build guide](docs/build.md). [Contributing](CONTRIBUTING.md) and [third-party notices](NOTICE.md) cover test fixtures, dependencies and attribution.

Maintained by Dmytro Yatkolenko.

[Release history](CHANGELOG.md) · [Community guidelines](CODE_OF_CONDUCT.md)

## License

You can build and run the official project for personal, noncommercial use free of charge. To suggest a change, submit a pull request from your fork. Independent redistribution and commercial use require separate permission. Contact [Dmytro Yatkolenko](https://github.com/yatkolenko) for a written commercial agreement before using the project to earn revenue. See the [full terms](LICENSE). Third-party licenses still apply.
