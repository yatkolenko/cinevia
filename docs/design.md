# How cinevia chooses and plays a file

```mermaid
flowchart LR
  TV[Compose TV screens] --> VM[Cinema ViewModel]
  VM --> C[Cinemeta or bundled catalog]
  C --> ID[Title ID and episode]
  ID --> S[Add-on, Commons or demo]
  S --> R[Compatibility and ranking]
  D[Display, decoder, audio route and network] --> R
  R --> V[Version choice]
  V --> H[HTTPS or APK resource]
  V --> P[Consent and peer discovery]
  P --> F[File selection]
  F --> W[Verified RAM window]
  H --> E[Media3 ExoPlayer]
  W --> E
  E --> T[Selected tracks and progress]
  T --> DB[(Room)]
  DB --> VM
  VM <--> DS[(DataStore)]
```

## Boundaries

The JVM module owns identifiers, protocol parsing, ranking, bencoding, peer discovery and byte ranges. It has no Android dependency. The app supplies display, decoder and audio route information, media sources, database access and remote interaction. The same test torrent protocol runs on a desktop JVM and an Android TV emulator.

Room schema version 1 belongs to this Android application alone. Saved and Progress have no server copy, replication contract or sync job. The exported schema is in app/schemas. Preferences and the most recent add-on addresses live in DataStore. URLs may contain private configuration. The application excludes its data from Android backup.

## Selection

Catalog requests encode a query as one UTF-8 path segment. A new search cancels the previous OkHttp call. The source must advertise stream support in its [manifest](https://stremio.github.io/stremio-addon-sdk/protocol.html). Movie and episode IDs use the [stream protocol](https://stremio.github.io/stremio-addon-sdk/api/responses/stream.html). URL, torrent plus optional file index, and external page are separate types. The app preserves configuration path prefixes.

1. Reject conflicting explicit IMDb identifiers, a conflicting movie year field and recognizable wrong episode tags. A source may supply no usable evidence beyond the requested ID. Titles and filenames alone cannot prove identity.
2. Keep manual picks. An unavailable pick, a cut change or an uncertain resolution can require another choice. Compatibility is estimated from tags, display modes, codec MIME types and audio capabilities. It cannot guarantee a particular profile or receiver route.
3. Prefer a previously selected Russian track when requested. A flag, dubbing label and subtitle language have different meanings. Avoid fan edits and conflicting resolutions for automatic starts. Slow mode favors streams up to 1080p and 8 GiB. Among comparable options, an HD extended or director's cut can outrank a higher-resolution theatrical copy.
4. Media3 supplies the selected track language, codec and resolution. A source claim does not establish an official release or the dubbing studio. A labeled studio can be matched on the next episode. The app never derives an official edition from a runtime alone.

Progress keys combine title ID, season and episode when present, and cut category. Unknown cuts share one category. A changed duration must stay within both 2% and 30 seconds to resume automatically. Position updates go through a single writer. A transaction updates recency and progress without overwriting a favorite.

## Transport decisions

The HTTPS path uses Media3 and OkHttp. HLS and DASH use Media3 modules. The P2P path implements a limited outbound BitTorrent v1 reader in Kotlin. The Java bindings inspected for [libtorrent4j](https://github.com/aldenml/libtorrent4j) expose file-backed storage. A custom reader allows a fixed memory budget without native disk callbacks or a loopback web server. The trade-off is narrower peer support and lower throughput than a full torrent client.

* Discovery uses compact IPv4 peers from UDP or HTTPS trackers and [DHT](https://github.com/bittorrent/bittorrent.org/blob/master/beps/bep_0005.rst). A TCP peer supplies [metadata](https://github.com/bittorrent/bittorrent.org/blob/master/beps/bep_0009.rst). The client verifies the original info bytes against the requested v1 hash.
* Media3 requests offsets in the chosen file. PieceSource translates each read to a torrent offset. The cache evicts least recently used pieces before reserving room for a new one. It verifies the whole piece before returning bytes. Container index reads use the same path. A seek interrupts the old socket. The new read determines which piece to request. No complete movie or sparse placeholder is created.
* The 24 MiB limit covers cached and incoming piece payloads. Player buffers, metadata, network frames, artwork and decoder memory are separate. Maximum metadata size is 4 MiB. Maximum piece size is 16 MiB. Images have independent 40 MiB RAM and 64 MiB disk limits.
* The client maintains one active piece reader and pipelines up to twelve 16 KiB block requests. There is no upload listener, uTP, v2-only torrent support or background seeding. Discovery needs accessible public peers. Slow or blocked peers can cause retries or timeouts. Sidecar files are excluded from video selection. Only embedded and bundled test subtitles are exposed.
* The player reports an error if no first frame appears in 30 seconds after preparation starts. A compatible alternative of the same cut and audio category may be offered. Ambiguous multi-file packages require selection. Paths never become local filenames.
