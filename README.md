# MTZ Icon Maker (Android)

Pick a background picture -> the app finds its main color -> every icon of the
bundled template pack (purplelol) is recolored -> a ready-to-install .mtz is saved
to Downloads. Optionally the picture is also put in the theme as the home/lock
wallpaper. A different template MTZ can be chosen inside the app.

## Get the APK

### Option A - GitHub (no Android Studio)
1. Create a new GitHub repository and upload everything from this folder
   (including the hidden `.github` folder and the `gradle` folder).
2. Open the repo's **Actions** tab -> **Build APK** (it also runs on every push).
3. When it is green, open the run and download the **MtzIconMaker-apk** artifact.
   Unzip it and install `app-debug.apk` (allow "install unknown apps").

### Option B - Android Studio
Open this folder, wait for the Gradle sync, then
**Build > Build Bundle(s) / APK(s) > Build APK(s)**.
The file is `app/build/outputs/apk/debug/app-debug.apk`.

## Notes
- Requires Android 10 or newer (saves through MediaStore, no permissions needed).
- Output goes to **Downloads**. Use "Share / open the MTZ…" to hand it to the
  Themes app or a file manager.
- The code in `Core.kt` has no Android dependencies; all Android-specific code
  is in `MainActivity.kt`.
