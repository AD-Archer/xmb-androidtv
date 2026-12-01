# XMB Home, with Jellyfin and QuasiTV

A fork of [**XMB Home** by amachador](https://github.com/amachador/xmb-home), the XMB-inspired home
screen for Android TV / Google TV: the cross bar of the PS3's early (0.83) firmware, the PSP's slow
two-sheet waves, and the PS3's rule for colour (a colour per half month, brightness that follows the
hour, black at night). Everything that makes it feel like a PS3 (the waves, the colours, the motion,
the screensaver, the icons) is amachador's work. This fork only adds what's on my TV: what I'm
watching on Jellyfin and the channels I've built in QuasiTV, as two more columns on the cross bar.

![XMB Home's Watch column: Continue Watching from Jellyfin](docs/watch.png)

![XMB Home's TV column: QuasiTV channels](docs/tv.png)

The original, on amachador's Philips:

![XMB Home on a Philips 55PUD7908](docs/screenshot.png)

**Built and tested on:** Hisense HiSmartTV A4 (Google TV, Android 11, 1080p). The original was built
and tested on a Philips 55PUD7908 (Google TV 14, MediaTek T32).

## What this fork adds

- **Watch:** Continue Watching, Next Up and Recently Added from a Jellyfin server, one row per show,
  with its picture. The focused row says which episode and how much is left
  ("S3 E7 · Nasty Patty · 21 min left"); OK opens it in the Jellyfin app, one press from playing.
  Home opens on Watch when there's something in it.
- **TV:** QuasiTV's guide, then every channel by name. OK opens QuasiTV tuned to that channel, even
  when QuasiTV wasn't running. QuasiTV has no channel logos, so each channel is pictured by one of
  its shows from Jellyfin (a different one each day), and the focused row lists what it plays.
- **Kept fresh:** both are asked again whenever Home comes back (at most every 30 s), off the main
  thread. The last answer and the pictures are kept on the TV, so the columns are there at once,
  and the TV column works with QuasiTV closed.
- **Android 11:** `minSdk` lowered from 34 to 30. Nothing in the code needs 14.

Everything else is the original:

- **Cross bar:** Settings · Inputs · Music · Video · Watch · TV · Apps. Left/Right moves between
  categories, Up/Down through the column; each column remembers where you were. The item column
  slides with its category icon.
- **Columns fill themselves:** TV apps from the launcher's app list (Music and Apps by package,
  everything else under Video), HDMI inputs with the names you gave them in TV settings, and Live
  TV.
- **Background:** the PS3's 24 colours (on the 15th and 24th of each month, blending over the three
  days before), brightness by hour, and two translucent sheets drifting in opposite directions.
  30 fps, drawn at half resolution, paused whenever Home isn't on screen.
- **Motion:** a breathing glow on the focused title; a fade with a faint zoom when the screen comes
  on; the reverse when an app opens; Display and Sound settings open over a dimmed Home.
- **Screensaver:** after two minutes without a key, the menu dims to 30% and drifts back to 95%;
  the clock dims, Now Playing stays. The first key only wakes it.
- **Now Playing:** "Now Playing..." next to the clock while audio plays, and under the app that is
  probably playing it (the last one opened from this launcher).

**One permission: internet**, to reach the Jellyfin server and QuasiTV's server on the TV itself.
Still no notification access, which is why Now Playing can't show song titles: apps like Spotify
only share them with apps holding notification access or with apps they allow-list.

**Optional Settings-button helper:** with the stock launcher disabled, the remote's Settings button
may do nothing (on the 55PUD7908 it asks the stock launcher for its panel). XMB Home includes a
small accessibility service that only listens for that key and opens TV Settings; it reads no screen
content and stays off unless you turn it on:

```bash
adb shell settings put secure enabled_accessibility_services com.oso.xmbhome/com.oso.xmbhome.KeyHelperService
adb shell settings put secure accessibility_enabled 1
```

## How the feeds work

Android TV's own route (the home-screen rows apps publish to the TV provider) is closed to a
third-party launcher on this TV, even with `READ_EPG_DATA`, so both feeds go to the source.

- **Jellyfin:** the server's API, as one user, with an API key. Items open through the Jellyfin
  app's `StartupActivity` with an `ItemId` extra, which lands on the item's page. Servers from 10.9
  on get the `/UserItems` and `/Items` routes, older ones `/Users/{id}/...`; the key goes in the
  `Authorization: MediaBrowser Token="..."` header, the only form newer servers accept.
- **QuasiTV:** it runs a small admin server on port 26988 while it's open.
  `/channels/nonhidden` lists the channels with their ids, `/channel/{id}` what each one plays (by
  Jellyfin id), and `quasitv://channel/{id}` tunes to one.

All of it is in `Feeds.java`; the two columns are built in `Catalog.java`.

## Build and install

Needs JDK 17 and the Android SDK (platform 34, build-tools 34.0.0), and ADB debugging enabled on
the TV.

```bash
TV_HOST=192.168.1.50 ./install.sh
```

This builds a debug APK, installs it next to your current launcher (it doesn't replace anything)
and makes it the Home app. To go back, make your previous launcher Home again, for example:

```bash
adb shell cmd package set-home-activity <your.launcher.package>/.MainActivity
```

On recent macOS the stock `adb` can be blocked from the local network; cleanyourtv's
`tools/tv.py` is a Python ADB client that works around it.

### Jellyfin

Make an API key (Dashboard → API Keys), then push a `jellyfin.json` to the TV. It stays in the
app's own folder and never goes into the APK or this repo:

```json
{"url": "https://jellyfin.example.com", "key": "<API key>", "user": "<user name>"}
```

```bash
adb shell mkdir -p /sdcard/Android/data/com.oso.xmbhome/files
adb push jellyfin.json /sdcard/Android/data/com.oso.xmbhome/files/jellyfin.json
```

Without it, Watch stays hidden and TV channels keep the plain TV icon.

### QuasiTV

Nothing to set up: install QuasiTV and open it once, and the channels appear the next time Home
comes back. If QuasiTV's "show guide on start" is on, the guide opens over the channel; Back
closes it.

## Making it yours

- `app/src/main/res/values/config.xml`: which packages go in Music and Apps, the first apps in
  Video, and packages to hide.
- Live TV opens the MediaTek TV app (`com.mediatek.wwtv.tvcenter`) through the tuner's passthrough
  URI, which is what works on the 55PUD7908. Other TVs may need a different package in
  `Catalog.java`.

## Credits

XMB Home is by [amachador](https://github.com/amachador): the design, the waves and colours, the
motion and nearly all of the code are theirs, made with the
[cleanyourtv](https://github.com/Gathin23/cleanyourtv) prompt. If you like this, star
[the original](https://github.com/amachador/xmb-home). This fork adds the Jellyfin and QuasiTV
columns.

Icons, font and trademark notes are in [CREDITS.md](CREDITS.md). In short: most icons are
sah4pok's CC BY 4.0 redraws of Sony's XMB icons, two are drawn by amachador, and the font is
M PLUS 1p (OFL). PlayStation, PSP and XMB are Sony trademarks; this project isn't affiliated with
Sony. Jellyfin and QuasiTV belong to their makers; this fork isn't affiliated with either.

Code: [MIT](LICENSE), as the original.
