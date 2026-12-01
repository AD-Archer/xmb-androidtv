# Settings

## XMB Settings

First item in the Settings column. Opens a PS3-style side panel.

| Setting | Choices |
|---|---|
| Theme Colour | Colour of the Month (PS3), or one of 11 |
| Brightness | By time of day, or always bright |
| Clock | 24-hour or 12-hour |
| Screensaver | XMB's own for the whole TV, its style, when it starts, when the TV sleeps |
| Start On | Automatic, or any column |
| Columns | Show or hide each one |
| Column Order | OK picks a column up, Up / Down moves it, OK places it |
| Hidden Apps / Channels | Bring them back |
| Sign In | Jellyfin or Navidrome |
| Jellyfin User | Anyone on the server |
| Music Library | Jellyfin or Navidrome |
| Cache | See [music.md](music.md#cache) |
| Now Playing | Whether notification access is on |
| About | Credits |

- **Up / Down** to move, **OK** or **Right** to open
- **Left** or **Back** to go back

## Screensaver

XMB replaces Google's screensaver with its own.

- **Style:** artwork from your Jellyfin library, or the XMB waves
- **Clock:** large, moving every minute so nothing burns in
- **Start After:** time without a key before it starts
- **Then Sleep After:** how long it runs before the TV sleeps
- **Dim XMB After:** XMB's own dimming while it's on screen
- **Preview:** see it now; any key ends it
- Music playing keeps the TV awake, screensaver and all

The timers need two permissions from ADB ([install.md](install.md#optional-extras)).

## Options menu (△)

Hold **OK** on anything, or press **Menu** / **Info**.

| On | You can |
|---|---|
| An app | Move up / down, hide, app info |
| A show | Go to the show, mark watched, remove from Continue Watching |
| A channel | Favourite (goes to the top), hide |
| An album, artist, playlist | Play, shuffle, open |
| A song | Play, go to album |
| Now Playing | Pause, next, previous, stop, shuffle, repeat |

## Apps

- **Apps** lists every app, A to Z, phone-style ones included
- **Video** and **Music** are shortcuts to the apps for those
- Hide or move any app from its Options menu

## In config.xml

`app/src/main/res/values/config.xml` sets:

- Which apps go in Music and Apps
- Which apps come first in Video
- Apps to hide by default
