# BatteryPulse

An open-source, strictly read-only Android battery tracker with optional background capture. It reads `dumpsys batterystats` (and Samsung SDHMS overnight tables) when you tap a button, or on a schedule if you turn that on, and renders a self-contained interactive HTML report.

## Highlights
- **No background work by default:** Captures only when you tap **Capture Now**, unless you turn on auto capture.
- **Optional background capture:** Choose **Auto Capture** in the menu and pick an interval from 15 minutes to 24 hours. Android may run a capture late to save power, or only about once a day if you rarely open the app.
  - **Don't wake the phone** is on by default. A capture that comes due while the phone sleeps waits until the screen turns on or something else wakes the phone. The capture then keeps it awake for the few seconds it takes. Turn this off to let BatteryPulse wake the phone itself, though Android's deep sleep can still hold a capture back for hours.
  - Each charge cycle keeps one automatic snapshot, updated by every auto capture. Snapshots you capture yourself are never replaced.
- **Capture log:** If the latest capture failed, manual or automatic, the reason shows under the collector status. **Capture Log** in the menu lists the last 50 failures.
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
  - **Trends:** Switchable full-width **Overnight Standby**, **24h Hourly Comparison**, and **Wi-Fi & Awake** charts with pinned Y-axis and tap-to-inspect readouts, plus a filterable (`All` / `Overnight` / `Active Day` / `Mixed`) snapshot table.
  - **Explorer:** Side-by-side Overnight vs. Active Day + Always On Display breakdown, hourly drain chart with AOD highlights, All / Screen-Off per-app power split, `wakeupap=` network packet wakeup attribution, BLE scan & Wi-Fi multicast lock holders, Secure Folder attribution, and wakelocks.
  - **App Usage:** Longitudinal per-app battery usage tracker across cycles (`All Cycles` / `Screen-Off` / `Active Day / Mixed` / `Overnight Only`) with interactive per-app trend charts.
  - **Diagnostics:** Automated findings covering overnight standby, AOD duration & modeled rate, screen-off top drainers, network packet wakeups, and multicast/BLE lock holders.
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
