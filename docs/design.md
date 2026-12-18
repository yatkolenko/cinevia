# How cinevia chooses and plays a file

```mermaid
flowchart LR
  TV[Compose TV screens] --> VM[Cinema ViewModel]
  VM --> C[Cinemeta, MDBList and Cinevia selections]
  C --> ID[Title ID and episode]
  ID --> S[Add-on or Commons]
  S --> R[Compatibility and ranking]
  D[Display, decoder, audio route and network] --> R
  R --> V[Version choice]
  V --> H[HTTPS]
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

Catalog requests encode a query as one UTF-8 path segment. A new search cancels the previous OkHttp call. Cinevia keeps a small local list of public titles and ratings. The app caches translated public names and summaries in its cache directory. The home rows decode small covers at the viewport and one row ahead. A detail page requests a larger backdrop. Up to a 1920-pixel window width each home row uses a separate offscreen layer, so vertical movement can reuse its rendering. Wider surfaces use automatic compositing to limit texture memory. Focus updates change the frame and title color at draw time. While a chart or detail page is open, Compose keeps the underlying list in memory without placing it on screen. On return it restores the focused action or title by row and ID. The daily and monthly rows read the US JustWatch chart pages on MDBList. Their JSON export has weekly order, so only the HTML heading and numbered cards establish the period and rank. The app matches names and years to IDs in the export and can ask Cinemeta to resolve an unmatched title. The yearly list uses the MDBList past-year JSON ranks directly. When a rank is missing the app stops there and omits the row if fewer than ten consecutive titles remain. Movie details use explicit local group membership or Wikidata film series and predecessor/successor links. Links are optional and other parts load independently of the play button.

The source must advertise stream support in its [manifest](https://stremio.github.io/stremio-addon-sdk/protocol.html). Movie and episode IDs use the [stream protocol](https://stremio.github.io/stremio-addon-sdk/api/responses/stream.html). URL, torrent plus optional file index, and external page are separate types. The app preserves configuration path prefixes.

1. Reject conflicting explicit IMDb identifiers, a conflicting movie year field and recognizable wrong episode tags. A source may supply no usable evidence beyond the requested ID. Titles and filenames alone cannot prove identity.
2. Save a manual pick only after the first frame. An unavailable pick, a cut change or an uncertain resolution can require another choice. Compatibility is estimated from tags, display modes, codec MIME types and audio capabilities. It cannot guarantee a particular profile or receiver route.
3. Prefer a previously selected Russian track when requested. A flag, dubbing label and subtitle language have different meanings. Avoid fan edits and conflicting resolutions for automatic starts. Slow mode favors streams up to 1080p and 8 GiB. Among comparable options, an HD extended or director's cut can outrank a higher-resolution theatrical copy.
4. Media3 supplies the selected track language, codec and resolution. A source claim does not establish an official release or the dubbing studio. A labeled studio can be matched on the next episode. The app never derives an official edition from a runtime alone.

Progress keys combine title ID, season and episode when present, and cut category. Unknown cuts share one category. A changed duration must stay within both 2% and 30 seconds to resume automatically. Position updates go through a single writer. A transaction updates recency and progress without overwriting a favorite. A completion stores a zero position. Continue watching can point to the following episode while History opens the exact episode. Hiding a title records a local cutoff in DataStore. A newer playback checkpoint makes the title eligible again.

## Transport decisions

The HTTPS path uses Media3 and OkHttp. HLS and DASH use Media3 modules. The P2P path implements a limited outbound BitTorrent v1 reader in Kotlin. The Java bindings inspected for [libtorrent4j](https://github.com/aldenml/libtorrent4j) expose file-backed storage. A custom reader allows a fixed memory budget without native disk callbacks or a loopback web server. The trade-off is narrower peer support and lower throughput than a full torrent client.

* Discovery uses compact IPv4 peers from UDP or HTTPS trackers and [DHT](https://github.com/bittorrent/bittorrent.org/blob/master/beps/bep_0005.rst). A TCP peer supplies [metadata](https://github.com/bittorrent/bittorrent.org/blob/master/beps/bep_0009.rst). The client verifies the original info bytes against the requested v1 hash.
* Media3 requests offsets in the chosen file. PieceSource translates each read to a torrent offset. The cache evicts least recently used pieces before reserving room for a new one. It verifies the whole piece before returning bytes. Container index reads use the same path. Seeking during a fetch interrupts its socket. A seek within the cache can reuse the connection. The new read determines which piece to request. Cinevia never allocates space for the whole movie in advance.
* The 24 MiB RAM budget covers cached and incoming piece payloads. Player buffers, metadata, network frames, artwork and decoder memory are separate. Maximum metadata size is 4 MiB. Maximum piece size is 16 MiB. Images have independent 40 MiB RAM and 64 MiB disk limits.
* Once the first frame is rendered and Media3 has filled its startup queues, read-ahead runs during playback and pauses. It appends one verified piece at a time to an unlinked ring buffer in the private cache directory. As the Media3 reader consumes whole pieces the ring reuses their slots. Cumulative traffic and writes can exceed the cache capacity. It checks free space before writing. The initial cap is half the usable space beyond a 1 GiB reserve, limited to 8 GiB or 2 GiB in Settings. Memory-only mode disables these writes. A failed disk read or hash check drops the cache and retries through the regular reader. While a peer is slow, the player can still read other verified pieces from memory and disk. If the reader catches up to the in-flight piece it shares that transfer. An unrelated cache miss, a seek outside the player queue or an insufficient RAM reservation preempts speculative work. Closing the reader or terminating the process frees the file.
* The white line starts at playback time. It includes Media3’s buffered time, then estimates additional time using the contiguous bytes after the reader cursor divided by the remaining selected-file bytes. It excludes holes and adjacent files. Only playback progress counts towards history. The speed estimate samples the cumulative incoming payload every 500 ms over four intervals. It counts HTTP reads on the network data source or peer blocks before piece verification, including retransmissions. Reads from the verified cache bypass both counters.
* [UDP trackers](https://www.bittorrent.org/beps/bep_0015.html) keep one socket for connect and announce. A priority queue retains unvisited DHT nodes while up to six queries are in flight. Discovery also uses HTTPS trackers and supports both compact addresses and IPv4 dictionary responses.
* Up to six peer handshakes run concurrently. Metadata requests are pipelined in groups of up to four. A peer can supply metadata but never send video. Cinevia reuses established connections and divides a piece into 16 KiB blocks. Up to five workers request disjoint blocks, with up to 16 requests per connection. On disconnect, another worker can request the outstanding blocks. An idle worker may also request an overdue block. Only the first valid reply counts toward progress. On a hash mismatch, Cinevia discards the whole piece and retries with a single sender. The player receives verified bytes from a bounded cache.
* Allow up to 11 seconds for metadata per candidate, then up to 45 seconds for the first piece including integrity retries when a single file matches. A single download attempt lasts up to 40 seconds. It stops after 14 seconds without initial data or a 9-second gap in progress. After 1.8 seconds Cinevia may open one compatible alternative in parallel. If bytes are already arriving, it waits up to 1.6 seconds longer before opening the alternative. An early failure releases the wait immediately. For unambiguous files the first verified piece wins. The player cancels the other attempt. Startup reads for pieces larger than 8 MiB share a mutex to bound memory use. An explicit resolution, voice and cut constrain this fallback. There is no upload listener, uTP, v2-only torrent support or background seeding. Discovery needs accessible public peers. Slow or blocked peers can cause retries or timeouts. Sidecar files are excluded from video selection. The player exposes embedded subtitles.
* The player reports an error if no first frame appears in 30 seconds after preparation starts. Ambiguous multi-file packages require selection. Paths never become local filenames.
