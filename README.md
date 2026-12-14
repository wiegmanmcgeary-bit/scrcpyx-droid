# ScrcpyX for Android

ScrcpyX mirrors and controls a remote Android device through a ScrcpyX manager.

## Download

Download the Android APK and its checksum from [GitHub Releases](https://github.com/wiegmanmcgeary-bit/scrcpyx-droid/releases). See [Publishing Android releases](docs/releases.md) for CI and signing details.

## Connect

1. Enter the manager address and port.
2. Tap **Browse** to search for devices, choose a recent device on the connection screen, or type a device ID.
3. Open **Session settings** to set the maximum resolution, choose view-only mode, show remote navigation buttons, select an app to open, or provide server arguments.
4. Tap **Start mirroring**. Hide the viewer controls to give the mirrored screen more space, or use **Disconnect** to return to the connection screen.

The manager handles remote server startup. Run the manager and make the target device available to it before connecting from the app.

## Build

Run `./gradlew :app:assembleScrcpyDebug` for the Android client. The standalone Android server still builds separately with `./gradlew :server:assembleDebug`.

## Code references

- [scrcpy-android](https://gitlab.com/las2mile/scrcpy-android)
- [scrcpy](https://github.com/Genymobile/scrcpy)
