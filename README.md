# BT Guard (Sentinel)

Futuristic radar app: alarm when you walk away from a Bluetooth watch or tracker, distance choice (2 / 5 / 12 m or disconnect), hot/cold locate, last-seen map. Works on Samsung and Google Pixel phones (Android 8+).

## Get the APK (no Android Studio needed)
1. Create a new empty GitHub repository.
2. Upload every file in this folder, keeping the structure (including `.github/workflows/build.yml`).
3. Open the Actions tab > Build APK > latest run > download `BTGuard-debug-apk` at the bottom.
4. Unzip it, copy `app-debug.apk` to your phone, tap it, allow "install unknown apps".

## Or with Android Studio
File > Open > this folder > wait for Gradle sync > Build > Build APK(s).

## First run
1. Allow Nearby devices, Location and Notifications.
2. Tap ADD DEVICE and pick your watch. Choose 2 M, 5 M, 12 M or LINK.
3. Tap OFFLINE to arm. Tap ALLOW BACKGROUND and follow the Samsung or Pixel tip on screen.
