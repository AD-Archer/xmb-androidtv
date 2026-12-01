# xmb-androidtv

A PS3-style home screen for Google TV / Android TV.

based on [**XMB Home** by amachador](https://github.com/amachador/xmb-home)

<p>
  <img src="docs/watch.png" width="49%" alt="Watch column: Continue Watching from Jellyfin">
  <img src="docs/tv.png" width="49%" alt="TV column: QuasiTV channels">
</p>

![Music player with the visualizer](docs/player.png)

## What it does

- **Watch your shows** with Jellyfin support
- **Watch live TV** with QuasiTV support
- **Listen to music** with Jellyfin and Navidrome support

All in the PS3's cross bar, waves and colours.

## Get it

1. Download the APK: [latest release](https://github.com/ad-archer/xmb-androidtv/releases/latest),
   or the [latest build](https://github.com/ad-archer/xmb-androidtv/releases/tag/dev) from `main`
2. `adb install xmb-androidtv.apk`
3. Pick XMB Android TV as Home, then sign in from **Settings → XMB Settings → Sign In**

Full steps: [docs/install.md](docs/install.md)

## Docs

| | |
|---|---|
| [Install](docs/install.md) | Install, set as Home, permissions, going back |
| [Servers](docs/servers.md) | Jellyfin, Navidrome and QuasiTV |
| [Music](docs/music.md) | Browsing, player, scrobbling, cache |
| [Settings](docs/settings.md) | XMB Settings and the Options menu |
| [How it works](docs/how-it-works.md) | For anyone reading the code |
| [Building](docs/building.md) | Build it yourself, and releases |

## Tested on

- Hisense HiSmartTV A4 (Google TV, Android 11) for this fork
- Philips 55PUD7908 (Google TV 14) for the original

## Credits

- **This fork** by [Ad-archer](https://github.com/ad-archer): Jellyfin, QuasiTV, music, Navidrome, settings
- **XMB Home** by [amachador](https://github.com/amachador): the design, waves, colours and motion
  ([the original on their Philips](docs/screenshot.png)) [Star it](https://github.com/amachador/xmb-home)
- **Icons** by sah4pok (CC BY 4.0); **font** M PLUS 1p (OFL); details in [CREDITS.md](CREDITS.md)
- Not affiliated with Sony, Jellyfin, Navidrome or QuasiTV

Code: [MIT](LICENSE)
