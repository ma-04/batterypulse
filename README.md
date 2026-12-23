# BatteryPulse

An open-source, zero-background, strictly read-only Android battery tracker that captures `dumpsys batterystats` (and Samsung SDHMS overnight tables) on demand and renders a self-contained interactive HTML report.

## Highlights
- **Zero background overhead:** No `WorkManager`, no `AlarmManager`, no background services — captures only when you tap **Capture Now**.
- **Privacy first:** Requests **no `INTERNET` permission** (verified in CI); all parsing and HTML generation runs 100% locally on-device with CSP-hardened WebView rendering and automatic wakelock email/host redaction.
- **Strictly read-only:** Never modifies device settings and never resets `batterystats`.
- **Dual collector support:**
  1. **Shizuku (Recommended):** Uses a short-lived Shizuku `UserService` with a strict read-only command allowlist (`/system/bin/dumpsys batterystats`, `sdhms`, `battery`, `/system/bin/pm list packages`) streamed over a `ParcelFileDescriptor` pipe with 45s watchdogs.
  2. **One-time ADB `DUMP` + `BATTERY_STATS` + `PACKAGE_USAGE_STATS` fallback:** Survives reboots without Shizuku via `IBinder.dump()`:
     ```bash
     adb shell pm grant io.github.batterypulse android.permission.DUMP
     adb shell pm grant io.github.batterypulse android.permission.BATTERY_STATS
     adb shell pm grant io.github.batterypulse android.permission.PACKAGE_USAGE_STATS
     adb shell appops set io.github.batterypulse GET_USAGE_STATS allow
     ```
- **Interactive 5-Tab HTML Report + Export/Import:**
  - **Hourly (default):** Battery use hour by hour with mobile data shown separately from everything else. Tap an hour or drag the handles to pick a period and see its top apps, each with its share of a full battery. Switch between the last 24 hours and the last 7 days. Hourly totals are measured; mobile data and per-app shares are estimated from each app's cycle total and when it was active.
  - **Trends:** Separate **Overnight Standby (mA & deep-sleep %)** and **Active Day (Non-Overnight) Drain & SOT** charts, Wi-Fi `cnss-kiwi` abort rate vs. screen-off awake %, and filterable (`All` / `Overnight` / `Active Day` / `Mixed`) snapshot table.
  - **Explorer:** Side-by-side Overnight vs. Active Day split card, hourly drain breakdown, reboot-adjusted per-app power, Secure Folder attribution, and wakelocks.
  - **App Usage:** Longitudinal per-app battery usage tracker across cycles (`All Cycles` / `Active Day / Mixed` / `Overnight Only`) with interactive per-app trend charts.
  - **Diagnostics:** Automated findings computed locally from your captured & imported snapshots.
  - Export/Share standalone `.html` reports or backup/import `.json` snapshot archives (zero personal data is bundled in builds).

## Installation
Download the latest signed APK (and verify its `.sha256` checksum) from [GitHub Releases](https://github.com/ma-04/batterypulse/releases).

## Building from Source
Requirements: JDK 17, Android SDK (API 35).

```bash
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Signed release build (optional local signing via environment variables):
```bash
KEYSTORE_FILE=/path/to/release.jks \
KEYSTORE_PASSWORD=... \
KEY_ALIAS=batterypulse \
KEY_PASSWORD=... \
./gradlew assembleRelease
```

## Releases & CI
- Every push to `main` builds and publishes a signed rolling `main-latest` pre-release.
- Pushing a version tag (`v*`, e.g. `v1.0.0`) or running **Build & Auto-Release** manually publishes a signed GitHub Release with R8 minification and SHA-256 checksums.

## License
MIT — see [LICENSE](LICENSE).
