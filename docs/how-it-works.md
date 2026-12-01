# How it works

## Files

| File | What |
|---|---|
| `MainActivity` | The XMB: layout, keys, folders, search |
| `Catalog` | Builds every column |
| `Feeds` | Watch and TV data, cached on disk |
| `Jellyfin` | Jellyfin client and sign-in |
| `Library` | Music library interface |
| `JellyfinLibrary`, `NavidromeLibrary` | The two music sources |
| `MusicService` | The music player (`MediaPlayer` + media session) |
| `MusicCache` | Cached folders and songs |
| `PlayerView`, `VisualizerView` | Playback screen and visualizer |
| `Panel`, `Menus` | Side panel, XMB Settings, Options menu |
| `NowPlaying` | What any app is playing |
| `Prefs` | Settings |
| `WaveView`, `Sky` | The original's waves and colours |

## Why not Android TV's own rows?

- Apps publish home-screen rows to the TV provider
- This TV hides other apps' rows from a third-party launcher, even with `READ_EPG_DATA`
- So XMB asks each server directly

## Jellyfin

- Key goes in `Authorization: MediaBrowser Token="..."` (newer servers accept only this)
- 10.9+ routes (`/UserItems`, `/Items`), falling back to `/Users/{id}/...`
- Items open via the Jellyfin app's `StartupActivity` with an `ItemId` extra
- Music streams from `/Audio/{id}/universal`: the file as-is, or MP3 if Android can't play it

## Navidrome

- Subsonic API, with salted MD5 tokens
- `scrobble` with `submission=false` for now playing, `true` once heard
- Songs downloaded ahead use `download`, so they don't show as playing early
- Every request sends one user agent, `xmb-androidtv/<version>`: Navidrome makes a player per user agent

## QuasiTV

- Runs an admin server on port 26988 while it's open
- `/channels/nonhidden`: channels and ids
- `/channel/{id}`: what a channel plays, by Jellyfin id
- `quasitv://channel/{id}`: tunes to it

## Live TV

- Opens the MediaTek TV app (`com.mediatek.wwtv.tvcenter`) through the tuner's passthrough URI
- That's what works on the original's Philips; other TVs may need another package in `Catalog`

## Performance

- Waves and visualizer draw at half resolution, 30 fps, in hardware layers
- Covers are fetched near the selection first; the column redraws every 8
