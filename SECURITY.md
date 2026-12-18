# Security

[Report a vulnerability privately](https://github.com/yatkolenko/cinevia/security/advisories/new) to Dmytro Yatkolenko. Do not open a public issue with an exploit, account data, an add-on configuration URL or a media hash. Include an affected version and a minimal reproduction with synthetic input.

Treat add-on responses, metadata and media as untrusted. Only enter HTTPS addresses you trust. Paths can contain private account tokens. Settings are stored in the application sandbox without separate application-level encryption. Remove sources before sharing a device. Clearing Android app data removes local preferences, progress and favorites.

Search sends text to Cinemeta. Chart requests go to MDBList. Unmatched public movie titles can be looked up through Cinemeta. Name and film series lookups send IMDb identifiers to Wikidata. Opening a title in the rating selection can send its KinoPoisk ID to rating.kinopoisk.ru. Russian synopsis translation sends public descriptions to MyMemory. Stream discovery sends title or episode identifiers to the configured source, initially Torrentio.

P2P is optional. Peers and discovery services can identify your network address and requested torrent. Piece hashes check integrity against the supplied torrent metadata. They do not authenticate the publisher. During playback and pauses the player can request pieces in advance and store them in an unlinked temporary file in private app storage. The buffer may use up to 8 GiB by default. Over a long session, total data usage and writes can exceed this limit as older pieces are replaced. Closing the session releases the cache. Choose **P2P buffer → Memory only** to disable this disk cache. Use authorized content.
