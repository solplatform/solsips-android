# SolSIP brand

This repository builds the **SolSIP** brand only (`brands/solsip`); the default
Gradle brand is `solsip`.

- `applicationId`: `com.xdexborder.solsip`
- Version: `6.3.1` (`versionCode 14`) in `brand.properties`
- Catalog: `https://dns.xdexboard.com`

## Files

- `brand.properties` — IDs, version, catalog, update/GitHub settings;
- `android/res/` — SolSIP resource overlay (icons, colors, strings);
- `google-services.json.example` — copy to `google-services.json` and fill
  your Firebase project if FCM is needed (not committed);
- `firebase-service-account.json.example` — server-side Flexisip FCM key
  example (real secrets are never published).

Fonts/icons: `branding/solsip-logo.png`, `branding/notif-from-outline-*.png`.
See the root [README](../../README.md) for build instructions.
