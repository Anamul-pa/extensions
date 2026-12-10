# MovieBoxX

Independent CloudStream discovery and metadata provider for Movies, TV Series and Anime.

## Data sources
- Movies and TMDB TV metadata: the TMDB metadata proxy endpoint already used by this repository's TMDBEmbedProvider.
- TV Series and episode guides: TVmaze public API.
- Currently airing and upcoming Anime metadata: Jikan API.

## Playback status
MovieBoxX is deliberately a metadata/discovery provider only. TMDB, TVmaze and Jikan metadata do not grant rights to distribute video. No unverified embed/stream resolver is included. Episode entries are informational and are not playable through MovieBoxX until an authorized playback source is established.

## Keys and availability
TVmaze and Jikan public endpoints do not require a user API key. The TMDB proxy is a third-party service already configured in this repository; its uptime and terms are outside this module's control.
