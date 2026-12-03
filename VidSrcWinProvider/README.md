# VidSrcWin Provider

## Current capabilities

- Browse movie and TV catalogue entries returned by the configured catalogue backend.
- Search for titles.
- Load movie and series metadata.
- Load season and episode listings.

## Playback status

Playback is currently **not implemented**. The provider's `loadLinks()` returns `false` because this repository does not currently contain a verified, authorized playback endpoint or direct media source for this provider.

The separate `cool-dev-guy/vidsrc.ts` project targets VidSrc.net embed pages; it is not a drop-in resolver for VidSrcWin. Its site-specific extraction/decryption logic is intentionally not copied into this provider.

Playback can be added when a documented API or a media URL that the site owner has authorized for integration is available. The integration must return a valid CloudStream `ExtractorLink` through the provider's `loadLinks()` callback.

The existing catalogue, search, metadata, and episode functionality should remain independent of playback support.
