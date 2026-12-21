# SolSIP

Open-source SIP softphone for Android, based on [Linphone](https://www.linphone.org/) (GPLv3).
SolSIP is a lightweight VoIP/video client that works with SIP servers including Flexisip;
this repository contains the **SolSIP brand** (`com.xdexborder.solsip`, version `6.3.1`).

## Download

- Stable APK: [latest release APK](https://github.com/solplatform/solsips-android/releases/latest/download/solsip-release.apk)
- Release page: [Releases](https://github.com/solplatform/solsips-android/releases/latest)
- Website: [solplatform.github.io](https://solplatform.github.io)

The app checks GitHub Releases (`solplatform/solsips-android`) for updates and
skips the check when installed from Google Play / RuStore.

## Build

Requirements: Android SDK + JDK 21, and a local Linphone SDK path in
`gradle.properties`:

```properties
LinphoneSdkBuildDir=/absolute/path/to/linphone-sdk/build
```

```bash
./gradlew assembleSolsipRelease
```

Release APK: `app/build/outputs/apk/solsip/release/solsip-release.apk`.

Secrets are not published:

- copy `keystore.properties.example` to `keystore.properties` for your signing key
  (without it release builds fall back to the debug signing key);
- copy `brands/solsip/google-services.json.example` to
  `brands/solsip/google-services.json` if you need your own FCM project
  (the public build works without FCM).

## License

GNU General Public License v3.0 — see [LICENSE](LICENSE). Based on
[Linphone](https://github.com/BelledonneCommunications/linphone-android).

## Related projects

- [SolAgent](https://github.com/solplatform/solagent) — helper app that deploys a Flexisip server for SolSIP
- [SolPlatform](https://solplatform.github.io) — project website

