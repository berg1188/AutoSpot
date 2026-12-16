<div align="center">

<img src="app/src/main/res/drawable/ic_autospot_mark.png" alt="AutoSpot App Icon" width="104" />

# AutoSpot

### Walk up. Get in. Stay connected.

**Effortless, hands-free Wi-Fi hotspot automation for modern Android phones and connected vehicles.**

[![Android](https://img.shields.io/badge/Android-7.0%2B%20(Optimized%20for%20Android%2015%E2%80%9316%2B)-006A6A?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose%20%2B%20Material%203-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Privacy](https://img.shields.io/badge/Privacy-100%25%20On--Device%20%C2%B7%20Zero%20Tracking-0D7A52?style=for-the-badge)](#privacy--permissions)

<br />

<img src="app/src/main/res/drawable/img_ev_hotspot_hero_1797376231208.jpg" alt="AutoSpot Electric Vehicle Hotspot" width="100%" />

</div>

---

## Why AutoSpot?

Whether you drive a Tesla, Rivian, GM EV, or any Bluetooth-equipped vehicle, sharing your phone's cellular connection with your car shouldn't require fumbling through Quick Settings before every drive—or remembering to switch it off before it drains your battery.

**AutoSpot** turns your Android phone into a set-and-forget vehicle hotspot companion. The moment your car connects for Bluetooth calls or media audio, AutoSpot brings your Wi-Fi hotspot online automatically. When you park and walk away, it waits out your custom grace timer and shuts the hotspot cleanly off—all while running **100% on-device with zero accounts, zero cloud servers, and zero location permissions**.

---

## Highlights

| Feature | What You Get |
| :--- | :--- |
| **True Hands-Free Activation** | Detects active Bluetooth Hands-Free (HFP) & Media Audio (A2DP) connections—intentionally ignoring passive BLE "Phone Key" pings so walking past your parked car never triggers false activations. |
| **Smart Battery & Charging Guardrails** | Protects your phone with a customizable battery floor (`10%–50%`). Plug into car USB or set your phone on the wireless charging pad and AutoSpot automatically overrides the floor. Includes optional mid-drive unplugged low-battery shutoff. |
| **Multi-Vehicle Smart Profiles** | Manage multiple cars independently—each with its own disconnect grace period (`4s`, `10s`, `15s`, `30s`, or `60s`), charger-only mode, custom battery floor, and overnight quiet hours. |
| **Idempotent Quick Settings Engine** | Built for unrooted Android 14–16+ devices. Verifies your real hotspot state via local network interfaces and Quick Settings tile state before tapping, preventing accidental desynced toggles, then dismisses the shade cleanly. |
| **Optimization Audit & Live Self-Test** | Built-in **Pixel Check** verifies Bluetooth, Notifications, Accessibility binding, Unrestricted Battery/Doze status, and active SoftAP interfaces in real time—complete with an interactive **Test ON / Test OFF** trace console. |
| **Live Telemetry, Quick Settings Tile & History** | Watch live session time, mobile data delta (`TrafficStats`), and battery impact from the dashboard or ongoing notification. Includes a native Android Quick Settings tile and filterable local Room drive history. |
| **Modern Material 3 Design** | Supports Material You Dynamic Color on Android 12+, automatic light & dark themes, edge-to-edge visuals, and adaptive tablet/foldable layouts. |

---

## Getting Started

AutoSpot is distributed as a direct sideloadable APK so it can deliver full hands-free Quick Settings hotspot toggling on unrooted Android devices.

### Option 1: Download Pre-Built APK
1. Check the repository's **Releases** page, or open the **Actions** tab and click the latest passing **Build AutoSpot Debug APK** run.
2. Download the **`AutoSpot-debug-apk`** artifact and extract `app-debug.apk`.
3. Transfer `app-debug.apk` to your Android phone and tap to install.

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

# Run unit & Robolectric tests
./gradlew :app:testDebugUnitTest

# Build the debug APK
./gradlew :app:assembleDebug
```

Your APK will be ready at:
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## 5-Step First-Time Setup

Launch AutoSpot and head to the **Vehicles** tab to complete the interactive setup checklist:

1. **Grant Nearby Bluetooth & Notification Access** — Enables instant car audio/calls detection and live session / grace countdown controls.
2. **Select Your Vehicle(s)** — Pair your vehicle for Bluetooth Calls/Media in Android settings, then pick it inside AutoSpot's **Add Vehicle** sheet.
3. **Save Hotspot on Your Car & Pin the Hotspot Tile** — Connect your car's Wi-Fi to your phone's hotspot once and place Android's **Hotspot** tile on **Page 1** of Quick Settings.
   > [!TIP]
   > **Tesla Owners:** Open your car's Wi-Fi settings for your phone's hotspot and check **"Remain connected in Drive"** so the car stays online as soon as you shift out of Park.
4. **Unlock Restricted Settings & Enable AutoSpot Engine**
   > [!NOTE]
   > On Android 13–16+, sideloaded apps require a quick one-time Restricted Settings confirmation before enabling Accessibility.
   - Tap **1. App Info** inside AutoSpot (or open **Settings → Apps → AutoSpot**).
   - Tap the top-right **`⋮`** menu → **Allow restricted settings** and verify with your fingerprint or PIN.
   - Return to AutoSpot, tap **2. Accessibility**, and turn ON **AutoSpot Hotspot Engine**.
5. **Set Battery Usage to Unrestricted** — Prevents Adaptive Battery and Doze mode from delaying background Bluetooth wakes.

Once configured, open the **Pixel Check** tab and tap **Test ON / Test OFF** to verify the hands-free engine end-to-end before your next drive.

---

## Under the Hood

```text
┌────────────────────────────────────────────────────────────────────────────┐
│                   Jetpack Compose UI (Material 3 / Edge-to-Edge)           │
│   Dashboard & Telemetry  │  Vehicles & Setup  │  Pixel Check  │  History   │
└──────────────────────────┴──────────┬─────────┴───────────────┴────────────┘
                                      ▼
                       AutoSpotViewModel (StateFlow / MVVM)
                         ┌────────────┴────────────┐
                         ▼                         ▼
┌────────────────────────────────────────┐ ┌─────────────────────────────────┐
│         Android System Layer           │ │       100% On-Device Storage    │
│ • VehicleMonitorForegroundService      │ │ • AutoSpotRepository            │
│   (foregroundServiceType=connectedDev) │ │ • Room SQLite (KSP)             │
│ • HotspotAccessibilityService          │ │   - VehicleProfile              │
│   (scoped to com.android.systemui)     │ │   - DriveSession                │
│ • AutoSpotTileService (Quick Settings) │ │ • DataStore Preferences         │
│ • BluetoothConnectionReceiver & Boot   │ │   - GuardrailSettings           │
│ • PixelSystemProbes (BT/Battery/SoftAP)│ └─────────────────────────────────┘
└────────────────────────────────────────┘
```

### Smart State Verification (No Hidden APIs)
Before interacting with Quick Settings, AutoSpot checks active local tethering interfaces (`ap0`, `wlan1`, `swlan0`, `softap`) using standard `NetworkInterface` APIs—avoiding blocked hidden-API reflection on Android 15–16+. When Quick Settings expands, AutoSpot also reads the tile's `isChecked`, `isSelected`, and `stateDescription` before tapping, skipping unnecessary clicks and falling back cleanly to a one-tap Hotspot Settings notification if lock-screen security blocks tile input.

---

## Privacy & Permissions

AutoSpot is **100% local and offline by design**. It declares **no `INTERNET` permission**, **no location permissions**, and **no storage permissions**—your vehicle list and drive history never leave your phone.

| Permission | Purpose |
| :--- | :--- |
| `BLUETOOTH_CONNECT` (`BLUETOOTH` on API ≤ 30) | Lists paired Bluetooth devices and detects active HFP/A2DP vehicle connections without requiring location access. |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Keeps Bluetooth monitoring and disconnect grace countdowns reliable under Android 14–16+ background execution rules. |
| `BIND_ACCESSIBILITY_SERVICE` | Strictly scoped to `com.android.systemui` (`accessibility_service_config.xml`) to inspect and tap only the Quick Settings Hotspot tile. Never inspects other apps or user text. |
| `POST_NOTIFICATIONS` | Shows live session status, the **Cancel Auto-Off** countdown action, and fallback prompts. |
| `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | Checks local SoftAP tethering interface and cellular readiness. |
| `RECEIVE_BOOT_COMPLETED` | Automatically re-arms vehicle monitoring after phone restarts when enabled. |

---

## Tech Stack

- **Kotlin & Jetpack Compose** with Material 3 Dynamic Color & custom bundled typography (`Space Grotesk`, `Plus Jakarta Sans`, `JetBrains Mono`)
- **MVVM + Coroutines / `StateFlow`** reactive state architecture
- **Room (KSP)** + **Jetpack DataStore Preferences** for fast local persistence
- **JUnit 4 + Robolectric** automated unit test suite (`./gradlew :app:testDebugUnitTest`)
- **GitHub Actions CI** (`.github/workflows/android-apk.yml`) automatically testing and building a downloadable debug APK on every push

---

## Disclaimer

AutoSpot is an independent, open-source Android utility and is not affiliated with, endorsed by, or sponsored by Tesla, Inc., Rivian, Google, or any vehicle manufacturer.
