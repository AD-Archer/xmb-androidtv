# Building

## Locally

Needs JDK 17 and the Android SDK (platform 34, build-tools 34.0.0).

```bash
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

- Point Gradle at the SDK with `local.properties` (`sdk.dir=...`) or `ANDROID_HOME`
- Without signing keys, release builds are signed with the debug key

## GitHub Actions

`.github/workflows/build.yml` builds on every push and pull request.

- The APK is attached to each run as an artifact
- Pushing a tag like `v1.2.0` also publishes a GitHub Release with the APK

```bash
git tag v1.0.0
git push origin v1.0.0
```

## Signing releases

Without these secrets, releases are signed with a throwaway debug key, which is fine for sideloading.

| Secret | What |
|---|---|
| `KEYSTORE_BASE64` | Your keystore, base64-encoded |
| `KEYSTORE_PASSWORD` | Its password |
| `KEY_ALIAS` | The key's alias |
| `KEY_PASSWORD` | The key's password |

Make a keystore once, and keep it safe:

```bash
keytool -genkey -v -keystore xmb.jks -keyalg RSA -keysize 2048 -validity 10000 -alias xmb
base64 -i xmb.jks | pbcopy   # paste into KEYSTORE_BASE64
```

- Use the same key for every release, or updates won't install over each other
- Switching between debug and release builds needs an uninstall first
