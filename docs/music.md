# Music

XMB plays music itself

![Player with the visualizer](player.png)

## Browsing

The Music column is folders:

- **Search:** type with the TV keyboard; results come as Artists, Albums and Songs
- **Shuffle All:** your whole library
- **Artists:** A to Z → artist → albums → songs
- **Albums:** A to Z → album → songs
- **Playlists**, **Recently Played**, **Recently Added**

Moving around:

- **OK** opens a folder or plays
- **Left** or **Back** goes up a folder
- Picking a song plays the rest of its list after it

## Player

- Opens when music starts; **Back** returns to the XMB, music keeps going
- **Left / Right** picks a control, **OK** presses it
- Controls: Shuffle · Previous · Play/Pause · Next · Repeat (off / all / one)
- Left alone for 15 s, only the visualizer stays
- Also the screensaver while music plays

## Visualizer

- Ribbons of light in the theme colour
- Bass makes them swell, treble makes them ripple
- Sparks fly on the beat
- Needs audio capture ([install.md](install.md#optional-extras)); otherwise it drifts gently

## Now Playing column

Shows up next to Music while XMB plays.

- The song: OK opens the player
- Play/Pause, Next, Previous, Shuffle, Repeat, Stop
- **Up Next:** OK skips ahead to that song

## While music plays

- The TV doesn't dim or sleep, even behind other apps
- A video starting pauses the music
- The remote's media keys work everywhere

## Scrobbling

A song counts once you've heard half of it, or 4 minutes.

- **Navidrome:** scrobbled, and passed on to Last.fm / ListenBrainz if linked there
- **Navidrome** also sees what's playing now
- **Jellyfin:** marked as played

Navidrome can't be told a song stopped. Its "now playing" clears once the song's length has passed.

## Cache

Set in XMB Settings → Cache.

- **Remember Music Folders** (on): folders open instantly, then update quietly
- **Download Songs Ahead** (next song): the next one starts with no buffering
- **Room for Songs** (500 MB): oldest-played songs go first
- **Clear Cache:** songs, folders and pictures

The Watch and TV columns are always cached the same way.
