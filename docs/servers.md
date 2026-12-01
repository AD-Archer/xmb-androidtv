# Servers

## Jellyfin

**Easy way:** Settings → XMB Settings → Sign In → Jellyfin

- Type the address, user name and password
- XMB keeps the server's access token, never the password

**Or with an API key** (Dashboard → API Keys):

```json
{"url": "https://jellyfin.example.com", "key": "<API key>", "user": "<user name>"}
```

```bash
adb shell mkdir -p /sdcard/Android/data/com.oso.xmbhome/files
adb push jellyfin.json /sdcard/Android/data/com.oso.xmbhome/files/jellyfin.json
```

- Switch user later: XMB Settings → Jellyfin User
- Without Jellyfin: Watch is hidden, and TV channels have no pictures

## Navidrome

Any Subsonic server works.

**Easy way:** Settings → XMB Settings → Sign In → Navidrome

- XMB checks the details before saving them
- Only a salted token of the password is ever sent

**Or push a file:**

```json
{"url": "https://music.example.com", "user": "<user name>", "password": "<password>"}
```

```bash
adb push navidrome.json /sdcard/Android/data/com.oso.xmbhome/files/navidrome.json
```

- Pick it: XMB Settings → Music Library
- Last.fm: link it in Navidrome's own settings ([how scrobbling works](music.md#scrobbling))
- The password is kept in plain text on the TV (Subsonic needs it to make tokens)

## QuasiTV

Nothing to set up.

- Install QuasiTV and open it once
- Channels appear the next time Home comes back
- Pictures come from Jellyfin, if it's set up
- If the guide opens over a channel, press Back (QuasiTV's "show guide on start")
