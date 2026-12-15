<div align="center">

<img src="app/src/main/res/drawable/ic_autospot_mark.png" alt="AutoSpot App Icon" width="112" />

# AutoSpot

**Hands-Free Vehicle Wi-Fi Hotspot Automation for Pixel & Latest Android**

[![Platform](https://img.shields.io/badge/Platform-Android%207.0%2B%20(Optimized%20for%20Pixel%20%2F%20Android%2015%E2%80%9316%2B)-006A6A?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![Language](https://img.shields.io/badge/Kotlin-Jetpack%20Compose%20%2B%20Material%203-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Privacy](https://img.shields.io/badge/Privacy-100%25%20On--Device%20%7C%20Zero%20Location%20%7C%20No%20Cloud-0D7A52?style=for-the-badge)](#privacy--permissions-transparency)
[![Distribution](https://img.shields.io/badge/Install-Direct%20APK%20Sideload-FFB951?style=for-the-badge)](#how-to-get--sideload-the-apk)

<br />

<img src="app/src/main/res/drawable/img_ev_hotspot_hero_1797376231208.jpg" alt="AutoSpot Electric Vehicle Hotspot Hero" width="100%" />

</div>

---

## Overview

**AutoSpot** automates your Pixel phone's Wi-Fi Hotspot whenever you enter your vehicle (Tesla, Rivian, GM EVs, or any Bluetooth-equipped car) and cleanly disables it after a customizable disconnect grace period—eliminating manual hotspot toggling and forgotten battery drain.

It tracks **active Bluetooth Hands-Free (HFP) & Media Audio (A2DP)** connections rather than passive BLE "Phone Key" pings or GPS geofences, so walking past your parked EV in the garage never triggers false activations and **zero location permissions** are ever requested.

### Key Improvements Built for Pixel & Latest Android

| Capability | How AutoSpot Elevates the Experience |
| :--- | :--- |
| **1. Smart Battery Floor & Charging Guardrails** | Reads real `BatteryManager` telemetry to block hotspot activation below your battery floor (default `20%`), with automatic **wired USB / Qi wireless pad charging override** and optional mid-drive unplugged low-battery shutoff. |
| **2. Multi-Vehicle Profiles & Pixel Optimization Auditor** | Configure independent rules per paired Bluetooth vehicle (grace timers `4s–60s`, charger-only lock, custom battery floor, overnight quiet hours) alongside a live **Pixel Check** verifying Bluetooth, Notifications, Accessibility binding, Doze/Unrestricted Battery, and SoftAP interface health—plus a **Live Auto-Toggle Self-Test Console**. |
| **3. Live Drive Telemetry, Quick Settings Tile & Local History** | Real-time drive counters (elapsed time, `TrafficStats` mobile data delta, battery delta), an Android 14/15/16-native **Quick Settings Tile**, and 100% local Room SQLite drive history with monthly totals and vehicle filters. |
| **Idempotent Quick Settings Engine** | Verifies current hotspot state via both Android `NetworkInterface` SoftAP detection and the Pixel Quick Settings tile state before tapping—preventing blind desynced toggles—and dismisses the shade cleanly via `GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE`. |

---

## How to Get & Sideload the APK

Because AutoSpot uses a System UI-scoped `AccessibilityService` to tap Pixel's Quick Settings Hotspot tile automatically on unrooted Android 15/16+ devices, it is designed for **direct APK sideloading** onto your Pixel.

### Option A: Download APK Directly from Google AI Studio
1. Open the **Settings menu** (gear / menu icon in the top-right of AI Studio).
2. Choose **Generate APK** (or **Build APK / AAB**).
3. Transfer the downloaded `.apk` to your Pixel (Google Drive, Quick Share, or USB) and tap it to install.

### Option B: Download Automatically from GitHub Actions
1. Push this repository to GitHub (via AI Studio's **Push to GitHub** menu).
2. Open the **Actions** tab in your GitHub repository → click the latest **Build AutoSpot Debug APK** workflow run.
3. Download the **`AutoSpot-debug-apk`** artifact, unzip it, and install `app-debug.apk` on your Pixel.

### Option C: Build Locally with Gradle / Android Studio
```bash
# Decode the included debug signing keystore (if not already present)
base64 -d debug.keystore.base64 > debug.keystore

# Run unit & Robolectric tests
./gradlew :app:testDebugUnitTest

# Build the sideloadable debug APK
./gradlew :app:assembleDebug
```
The compiled APK will be generated at:
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## 5-Step Pixel Setup Guide (One-Time)

After installing the APK, open AutoSpot → **Vehicles** tab to follow the live interactive checklist:

1. **Grant Nearby Bluetooth & Notifications** — Allows AutoSpot to detect active car audio/calls connections and show live session & grace countdown controls.
2. **Pair & Select Your Vehicle(s)** — Pair your car in Pixel Bluetooth Settings for Calls/Media, then pick it inside AutoSpot's **Add Vehicle** sheet.
3. **Save Hotspot on Your Car & Place Pixel Hotspot Tile on Page 1** — Connect your car's Wi-Fi to your Pixel Hotspot once *(Tesla drivers: enable **"Remain connected in Drive"** in your vehicle's Wi-Fi settings)* and place Pixel's **Hotspot** tile on Page 1 of Quick Settings.
4. **Unlock Android Restricted Settings & Enable AutoSpot Engine** *(required once for sideloaded APKs on Android 13–16+)*:
   - Tap **1. App Info** inside AutoSpot (or open **Settings → Apps → AutoSpot**).
   - Tap the top-right menu **`⋮`** → select **Allow restricted settings** and confirm with fingerprint/PIN.
   - Return to AutoSpot and tap **2. Accessibility** → turn ON **AutoSpot Hotspot Engine**.
5. **Set Pixel Battery to Unrestricted** — Tap **Battery Settings** and set AutoSpot to **Unrestricted** so Pixel Adaptive Battery / Doze never delays background Bluetooth triggers.
6. *(Optional)* Open the **Pixel Check** tab and tap **Test ON / Test OFF** to verify the live trace console end-to-end.

---

## Architecture

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│                     JETPACK COMPOSE UI (Material 3 / Dynamic Color)          │
│  ┌─────────────┐  ┌────────────────┐  ┌──────────────────┐  ┌─────────────┐ │
│  │  Dashboard  │  │ Vehicle Rules  │  │   Pixel Check    │  │Drive History│ │
│  │ & Telemetry │  │ & Setup Wizard │  │ & Live Self-Test │  │  & Metrics  │ │
│  └──────┬──────┘  └───────┬────────┘  └────────┬─────────┘  └──────┬──────┘ │
└─────────┼─────────────────┼────────────────────┼───────────────────┼────────┘
          └─────────────────┴──────────┬─────────┴───────────────────┘
                                       ▼
                     AutoSpotViewModel (StateFlow / MVVM)
                        ┌──────────────┴──────────────┐
                        ▼                             ▼
┌──────────────────────────────────────────┐  ┌───────────────────────────────┐
│        AUTOMATION & PIXEL OS LAYER       │  │    100% ON-DEVICE STORAGE     │
│ • VehicleMonitorForegroundService        │  │ • AutoSpotRepository          │
│   (foregroundServiceType=connectedDevice)│  │ • Room SQLite (KSP)           │
│ • HotspotAccessibilityService            │  │   - VehicleProfile            │
│   (strictly scoped to com.android.systemui) │   - DriveSession              │
│ • AutoSpotTileService (Quick Settings)   │  │ • DataStore Preferences       │
│ • BluetoothConnectionReceiver & Boot     │  │   - GuardrailSettings         │
│ • PixelSystemProbes (BT, Battery, SoftAP)│  └───────────────────────────────┘
└──────────────────────────────────────────┘
```

---

## Privacy & Permissions Transparency

AutoSpot runs **100% locally on your device**—no user accounts, no analytics, no telemetry uploads, and no `INTERNET` permission.

| Permission | Purpose |
| :--- | :--- |
| `BLUETOOTH_CONNECT` | Reads paired vehicles and listens for active HFP/A2DP vehicle connections (**zero location permissions**). |
| `FOREGROUND_SERVICE` & `FOREGROUND_SERVICE_CONNECTED_DEVICE` | Keeps Bluetooth monitoring and disconnect grace countdowns reliable under Android 14/15/16 background rules. |
| `BIND_ACCESSIBILITY_SERVICE` | Scoped strictly to `com.android.systemui` (`accessibility_service_config.xml`) to inspect and tap only the Quick Settings Hotspot tile. Never reads other apps or user text. |
| `POST_NOTIFICATIONS` | Shows live session telemetry, **Cancel Auto-Off** grace controls, and 1-tap fallback alerts if lock-screen security blocks tile clicks. |
| `ACCESS_NETWORK_STATE` / `ACCESS_WIFI_STATE` | Probes active local SoftAP/tethering network interfaces (`ap0`, `wlan1`, `swlan0`) without hidden API reflection. |
| `RECEIVE_BOOT_COMPLETED` | Automatically re-arms vehicle monitoring after Pixel restarts when enabled. |

---

## Disclaimer

AutoSpot is an independent, open-source Android utility and is not affiliated with, endorsed by, or sponsored by Tesla, Inc., Rivian, Google, or any vehicle manufacturer.
