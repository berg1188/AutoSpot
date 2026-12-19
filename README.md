<div align="center">

<img src="app/src/main/res/drawable/ic_autospot_mark.png" alt="AutoSpot App Icon" width="108" />

# AutoSpot

### Walk up. Get in. Stay connected.

**Set-and-forget Wi-Fi hotspot automation for modern Android phones and connected vehicles.**

[![Android](https://img.shields.io/badge/Android-7.0%2B%20(Optimized%20for%20Android%2014%E2%80%9317)-006A6A?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose%20%2B%20Material%203-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Privacy](https://img.shields.io/badge/Privacy-100%25%20On--Device%20%C2%B7%20Zero%20Tracking-0D7A52?style=for-the-badge)](#privacy--permissions)

<br />

<img src="app/src/main/res/drawable/img_autospot_hero.jpg" alt="AutoSpot Electric Vehicle Hotspot" width="100%" />

</div>

---

## Why AutoSpot?

Whether you drive a Tesla, Rivian, GM EV, or any Bluetooth-equipped vehicle, sharing your phone's cellular connection with your car shouldn't mean toggling Quick Settings before every trip—or realizing hours later that your hotspot drained your battery.

**AutoSpot** is built as a calm, set-and-forget companion for everyday drivers. As soon as your car connects for Bluetooth calls or media audio, AutoSpot turns your Wi-Fi hotspot on automatically. When you park and walk away, it waits out your chosen auto-off delay and shuts the hotspot cleanly off—all while running **100% on-device with zero accounts, zero cloud servers, and zero location permissions**.

---

## Highlights

| Feature | What You Get |
| :--- | :--- |
| **Calm 3-Tab Experience** | Clean **Home · Cars · History** navigation designed like an everyday appliance. Advanced system health, battery rules, and live troubleshooting live cleanly under **Settings & Health**. |
| **Hands-Free Car Detection** | Watches active Bluetooth Calls (HFP) & Media Audio (A2DP) connections—filtering out passive BLE Phone Key pings so walking past your parked car never triggers false starts. |
| **Extend Unlock (In-Pocket / Purse) Support** | If your phone isn't PIN-locked (e.g., paired with your car via Android **Extend Unlock → Trusted Devices**), AutoSpot briefly wakes the screen so hotspot starts hands-free even with your phone in a pocket or purse. |
| **Daily & Per-Drive Hotspot Analytics** | Interactive **7D / 30D / All** daily bar chart showing estimated hotspot data used per day, day subtotals, and tap-to-expand drive breakdowns with **Download ↓ / Upload ↑** split, average rate (`MB/min`), active hotspot duration, and charging source. |
| **Monthly Hotspot Data Tracker** | Tracks total hotspot data for your calendar month or custom billing cycle reset day (with previous-cycle comparison and an optional visual GB reference bar—**tracking only**, never cuts off or limits your hotspot). |
| **Smart Battery Protection & One-Tap Override** | Protects your phone with a customizable battery limit (`10%–50%`), automatic bypass when plugged in or on a wireless charger, mid-drive low-battery pause, and a one-tap **Turn On Anyway** override when you need hotspot right now. |
| **Quiet, Non-Intrusive Notifications** | Silent low-priority notifications stay out of your way when idle, offer a prominent **Keep Hotspot On** action during disconnect countdowns, and omit accidental one-tap pause buttons. |
| **Pause for This Drive** | Turn Hotspot off from **Home**, the active notification, the **AutoSpot** Quick Tile, or Android's own Hotspot tile—AutoSpot keeps it off for the rest of the drive, pauses data/time tracking, and resets automatically for your next trip. |
| **One-Tap Sideload Updates** | Every build on `main` publishes a direct **`AutoSpot-v*.apk`** asset on **GitHub Releases** signed with one persistent key—compatible with browser bookmarks or **Obtainium** for in-place upgrades that keep saved cars, history, and Accessibility permissions intact (still **zero `INTERNET` permission** in the app). |
| **Safe On-Device Storage & Migrations** | Room SQLite (`MIGRATION_1_2`) + DataStore Preferences preserve your saved cars and drive logs across APK updates. |

---

## Getting Started

AutoSpot is distributed as a direct sideloadable APK so it can deliver full hands-free Quick Settings hotspot toggling on unrooted Android devices.

### Option 1: One-Tap Download via GitHub Releases (Recommended)
1. Open the repository's [**Releases**](../../releases/latest) page and tap **`AutoSpot-v*.apk`** directly on your phone (no login or unzipping needed—also works great with **Obtainium** for one-tap update checks).
2. Tap the downloaded APK to install or update in place. Because CI signs every release with the same persistent key (`DEBUG_KEYSTORE_BASE64`), upgrading preserves your saved cars, drive history, and Android Accessibility permissions.

### Option 2: Build from Source
Requires **JDK 21** and the **Android SDK** (API 36).

```bash
git clone <repository-url>
cd AutoSpot

# Generate a local debug keystore if one is not already present
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -noprompt -keystore debug.keystore \
    -storepass android -alias androiddebugkey -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi

# Prefetch Robolectric SDK jars, run unit & Robolectric Compose tests, and build the APK
./gradlew :app:syncRobolectricSdkJars
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

Your APK will be ready at:
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## 4-Step First-Time Setup

Open AutoSpot and tap **Continue Setup** (or head to the **Cars** tab) to complete the 4 automatic checks:

1. **Allow Bluetooth & Notifications** — Lets AutoSpot detect your car's Bluetooth audio connection and show the **Keep Hotspot On** countdown when you park.
2. **Pick Your Car** — Pair your car in Android Bluetooth settings, then select it inside AutoSpot's **Add a Car** sheet.
3. **Enable Auto-Toggle Helper**
   > [!NOTE]
   > On Android 13–17+, sideloaded apps require a quick one-time Restricted Settings confirmation before enabling Accessibility.
   - Tap **1. App Info** (or open **Settings → Apps → AutoSpot**).
   - Tap the top-right **`⋮`** menu → **Allow restricted settings** and verify with your fingerprint or PIN.
   - Return to AutoSpot, tap **2. Accessibility**, and turn ON **AutoSpot Hotspot Helper**.
4. **Allow Background Battery (1-Tap)** — Approves unrestricted background battery access so Android Doze doesn't delay car detection.

### Pro Tips for Effortless Everyday Drives
- **Quick Settings Page 1:** Place Android's **Hotspot** tile on **Page 1** of Quick Settings so AutoSpot finds and toggles it immediately.
- **Extend Unlock (Trusted Devices):** Pair your car under **Android Settings → Security → Extend Unlock → Trusted Devices** so hotspot starts seamlessly while your phone stays in a pocket or purse.
- **Tesla Owners:** Open your Tesla's Wi-Fi settings for your phone's hotspot and check **"Remain connected in Drive"** so the car stays online as soon as you shift out of Park.

---

## Under the Hood

```text
┌────────────────────────────────────────────────────────────────────────────┐
│                   Jetpack Compose UI (Material 3 / Edge-to-Edge)           │
│       Home (Status)    │    Cars (Setup)    │   History (Daily & Drives)   │
│                     └────── Secondary: Settings & Health ──────┘           │
└───────────────────────────────────────┬────────────────────────────────────┘
                                        ▼
                        AutoSpotViewModel (StateFlow / MVVM)
                          ┌─────────────┴─────────────┐
                          ▼                           ▼
┌──────────────────────────────────────────┐ ┌───────────────────────────────┐
│           Android System Layer           │ │    100% On-Device Storage     │
│ • VehicleMonitorForegroundService        │ │ • AutoSpotRepository          │
│   & VehicleMonitorStateEngine            │ │ • DriveHistoryAnalytics       │
│ • TrafficStatsDeltaTracker (RX/TX split) │ │ • Room SQLite (KSP, v2)       │
│ • HotspotAccessibilityService            │ │   - VehicleProfile            │
│   & HotspotTileMatcher (SystemUI-scoped) │ │   - DriveSession (MIGRATION)  │
│ • AutoSpotTileService (Quick Settings)   │ │ • DataStore Preferences       │
│ • BluetoothConnectionReceiver & Boot     │ │   - GuardrailSettings         │
│ • PixelSystemProbes (BT/Battery/SoftAP)  │ └───────────────────────────────┘
└──────────────────────────────────────────┘
```

### Smart State Verification (No Hidden APIs)
Before interacting with Quick Settings, AutoSpot inspects active local tethering interfaces (`ap0`, `wlan1`, `swlan0`, `softap`) using standard `NetworkInterface` APIs—avoiding blocked hidden-API reflection on modern Android versions. Both ON and OFF requests fast-path cleanly when the tethering interface confirms the desired state, preventing unnecessary Quick Settings shade expansions after you unlock later.

---

## Privacy & Permissions

AutoSpot is **100% local and offline by design**. It declares **no `INTERNET` permission**, **no location permissions**, and **no storage permissions**—your cars and drive logs never leave your phone.

| Permission | Purpose |
| :--- | :--- |
| `BLUETOOTH_CONNECT` (`BLUETOOTH` on API ≤ 30) | Lists paired Bluetooth devices and detects active HFP/A2DP vehicle connections without requiring location access. |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Keeps Bluetooth monitoring and disconnect auto-off timers reliable under Android 14–17 background execution rules. |
| `BIND_ACCESSIBILITY_SERVICE` | Strictly scoped to `com.android.systemui` (`accessibility_service_config.xml`) to inspect and tap only the Quick Settings Hotspot tile. Never inspects other apps or user text. |
| `POST_NOTIFICATIONS` | Shows quiet drive status, the **Keep Hotspot On** countdown action, and optional unlock/override prompts. |
| `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | Checks local SoftAP tethering interface and cellular readiness. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Enables a one-tap system dialog to exempt AutoSpot from Doze restrictions. |
| `WAKE_LOCK` | Briefly wakes the screen when unlocked via Extend Unlock (Trusted Devices) so Quick Settings can expand hands-free; never wakes PIN-locked screens. |
| `RECEIVE_BOOT_COMPLETED` | Automatically re-arms car detection after phone restarts when Auto-Start is enabled. |

---

## Tech Stack

- **Kotlin & Jetpack Compose** with Material 3 Dynamic Color & custom bundled typography (`Space Grotesk`, `Plus Jakarta Sans`, `JetBrains Mono`)
- **MVVM + Coroutines / `StateFlow`** reactive state architecture with off-main-thread system probes
- **Room (KSP)** with explicit schema migrations (`MIGRATION_1_2`) + **Jetpack DataStore Preferences**
- **JUnit 4 + Robolectric** automated unit & Compose UI test suite (`./gradlew :app:testDebugUnitTest`)
- **GitHub Actions CI** (`.github/workflows/android-apk.yml`) running on Node 24 actions with concurrency control, GCS mirror Robolectric jar caching, automated tests, monotonic versioning, persistent signing, and automated **GitHub Releases** APK publishing

---

## Disclaimer

AutoSpot is an independent, open-source Android utility and is not affiliated with, endorsed by, or sponsored by Tesla, Inc., Rivian, Google, or any vehicle manufacturer.
