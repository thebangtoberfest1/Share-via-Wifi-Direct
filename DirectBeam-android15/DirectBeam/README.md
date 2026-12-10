# DirectBeam — Android 15 "Share via Wi-Fi Direct"

This project registers **Share via Wi-Fi Direct** in the native Android 15 (API 35) system Share Sheet using `ACTION_SEND` and `ACTION_SEND_MULTIPLE`, transfers files peer-to-peer over Wi-Fi Direct (`WifiP2pManager`) on TCP port `8988`, and requires **no Location permission** on Android 13–15 thanks to `NEARBY_WIFI_DEVICES` (`neverForLocation`).

## Build & Install
1. Unzip this folder and open it in **Android Studio Ladybug (2024.2+)** or newer.
2. Connect an Android 15 device with USB Debugging enabled (or install on two devices to test P2P transfer).
3. Click **Run** or execute:
   ```bash
   ./gradlew assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
4. Open **Photos** or **Files**, tap **Share**, and select **Share via Wi-Fi Direct**.
5. Long-press **Share via Wi-Fi Direct** inside the Android 15 Share Sheet and tap **Pin** to keep it at the top of your share menu.
