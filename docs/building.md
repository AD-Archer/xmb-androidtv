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

- Every push to `main` updates the **Latest build** pre-release with the APK
- Pushing a tag like `v1.2.0` publishes a proper release
- Each run also keeps the APK as an artifact (GitHub zips those; the releases don't)
- Each push also publishes the APK to **GitHub Packages** as `io.github.ad-archer:xmb-androidtv`
  (downloads from there need a GitHub sign-in, so Releases is the place to share)
- One APK for every TV: no native code, so ARM and x86 alike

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
