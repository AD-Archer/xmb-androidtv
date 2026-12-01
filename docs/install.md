# Install

You need ADB debugging turned on in the TV's developer options.

## From a release

```bash
adb connect <tv-address>:5555
adb install xmb-androidtv.apk
adb shell cmd package set-home-activity com.oso.xmbhome/.MainActivity
```

- Accept the "Allow USB debugging?" prompt on the TV the first time
- Press Home: XMB opens

## From source

```bash
TV_HOST=192.168.1.50 ./install.sh
```

- Builds, installs and makes XMB the Home app
- See [building.md](building.md) for what it needs

## Make it the only Home

Another launcher (Projectivy, or the stock one) may take the Home button back.

```bash
# Stock Google TV launcher off
adb shell pm disable-user --user 0 com.google.android.tvlauncher
```

- Projectivy: turn off its "override Home button" option

## Optional extras

Each is one command and can be skipped.

```bash
# Real song titles and controls for every app's Now Playing
adb shell cmd notification allow_listener com.oso.xmbhome/com.oso.xmbhome.MediaListener

# The visualizer hears the music (otherwise it drifts on its own)
adb shell pm grant com.oso.xmbhome android.permission.RECORD_AUDIO

# XMB can set the TV's screensaver and sleep timers
adb shell pm grant com.oso.xmbhome android.permission.WRITE_SECURE_SETTINGS
adb shell appops set com.oso.xmbhome WRITE_SETTINGS allow

# Remote's Settings button opens TV Settings (if it stopped working)
adb shell settings put secure enabled_accessibility_services com.oso.xmbhome/com.oso.xmbhome.KeyHelperService
adb shell settings put secure accessibility_enabled 1
```

- Notification access reads only what's playing, never notifications
- The settings permissions only touch the screensaver and sleep timers
- The Settings helper only listens for that one key

## Going back

```bash
adb shell settings put secure screensaver_components com.google.android.backdrop/.Backdrop
adb shell pm enable com.google.android.tvlauncher
adb shell cmd package set-home-activity com.google.android.tvlauncher/.MainActivity
adb uninstall com.oso.xmbhome
```

## Permissions

- **Internet:** your servers, and QuasiTV on the TV itself
- **Foreground service, wake lock:** music keeps playing, and the TV stays awake
- **Audio capture (optional):** the visualizer, XMB's own music only

## Tips

- On recent macOS, `adb` can be blocked from the network; cleanyourtv's `tools/tv.py` works around it
- Updating from a different build (debug vs release) needs an uninstall first: signatures differ
