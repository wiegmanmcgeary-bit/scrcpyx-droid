# ScrcpyX for Android

ScrcpyX mirrors and controls a remote Android device through a ScrcpyX manager.

## Download

Download the Android APK and its checksum from [GitHub Releases](https://github.com/wiegmanmcgeary-bit/scrcpyx-droid/releases). See [Publishing Android releases](docs/releases.md) for CI and signing details.

## Connect

1. Open **Settings** and enter the manager address and port.
2. Tap **Start control** on a device card. Use **Enter device ID** to connect by identifier, or **Options** to choose View only, launch an app, or change stream settings.
3. When video arrives, the viewer opens full screen. Tap **Controls** for remote navigation, viewer orientation, and **Disconnect**. Android Back opens or closes the controls while full screen is active.

Phones follow the remote screen’s orientation by default. Tablets keep their local orientation, and the viewer fits the full remote image to the available space.

The manager handles remote server startup. Run the manager and make the target device available to it before connecting from the app.

## Build

Run `./gradlew :app:assembleScrcpyDebug` for the Android client. The standalone Android server still builds separately with `./gradlew :server:assembleDebug`.

## Code references

- [scrcpy-android](https://gitlab.com/las2mile/scrcpy-android)
- [scrcpy](https://github.com/Genymobile/scrcpy)
