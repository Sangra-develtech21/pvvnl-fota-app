# PVVNL FOTA (Android)

Android app that updates meter firmware (DLMS/COSEM image transfer, IC 18) through a
USB OTG optical probe. It replaces the laptop + GXDLMS Director workflow for the
PVVNL project (Crystal Power meters).

![Screens](app/screenshots/overview.png)

## What it does

1. **Optical probe**: detects the USB-serial chip in the probe (FTDI, CP210x, CH34x, PL2303)
   and opens it at 9600 8N1.
2. **Connect & read meter**: reads the invocation counter with the public client (0x10)
   from `0.0.43.1.3.255`, then opens the secured association exactly like Director:
   HDLC, LN referencing, client 0x30, server logical 0 / physical 1, Authentication High,
   Security AuthenticationEncryption (suite 0). Shows serial number (`0.0.96.1.0.255`),
   firmware (`1.0.0.2.0.255`) and the Image Transfer state (`0.0.44.0.0.255`).
3. **Transfer + verify**: `image_transfer_initiate` → `image_block_transfer` per block
   (progress bar) → resends any blocks the meter reports missing (attribute 3) →
   `image_verify` and polls status until verification succeeds.
   If the link drops, tap the button again: it resumes from the meter's
   "first not transferred block" when it is the same meter and the same file.
4. **Activate** (separate, confirmed step): fresh association, `image_activate`, waits for
   the restart (default 10 s), reconnects and reads the new firmware version.

HDLC max payload (TX/RX) can be switched between **128** and **512** on the main screen.
Every job writes a log file to `Android/data/io.kimbal.pvvnlfota/files/logs/`, and the
log can be copied from the app.

## Keys (never committed)

PVVNL password and keys are compiled in from `pvvnl.properties`, which is git-ignored.

```
cp pvvnl.properties.example pvvnl.properties
# fill in the four values (ASCII, as in GXDLMS Director)
```

A build without this file still works but refuses to connect.

## Build

Requirements: JDK 17+ and Android SDK platform 37.1 (Android Studio does this for you).

```
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk` or copy the APK to
the phone. Phone needs Android 10+ with USB OTG support.

## Code map

- `dlms/MeterProfile.kt` – PVVNL connection settings (from the Director device profile)
- `dlms/DlmsConnection.kt` – HDLC/DLMS association, invocation counter, send/receive
- `dlms/FotaEngine.kt` – image transfer, verify, activate
- `FotaViewModel.kt` – job orchestration, resume, logs
- `ui/FotaScreen.kt` – Compose UI

Libraries: Gurux DLMS for Java and Gurux serial for Android (GPLv2; internal Kimbal use).
