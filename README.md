# BetterJet

BetterJet is an independent, unofficial, local-first controller designed
to be compatible with **BedJet 3** hardware. It uses native SwiftUI on iOS
and Jetpack Compose on Android, with shared Kotlin Multiplatform protocol logic.

**We are not BedJet.** BetterJet is not affiliated with, endorsed by,
or supported by BedJet or its manufacturer. BedJet is a trademark of its
respective owner and is referenced solely to identify compatible hardware.
BetterJet is a working name, not a claim of trademark availability.

## A note on this project

BetterJet is fully vibe-coded with AI assistance and is primarily intended
for personal use. The source is available under GPLv3 for anyone who wants
to experiment with it, but this is a hobby project, not a professionally
developed or supported product. Use it at your own discretion.

**Early development:** the implementation is based on the public protocol
documentation. Basic iOS Bluetooth control has been tested on a physical
BedJet through TestFlight. The Android client is new and needs on-device
validation. Do not rely on the app as your only means of controlling the device.

## Features in the initial implementation

- Direct local Bluetooth discovery, connection and remembered-device reconnection.
- Dark, bedside-friendly dashboard with target, outlet and room temperatures.
- Native Liquid Glass controls on iOS 26 and newer, with an iOS 17 fallback.
- Native Material 3 controls on Android 12 and newer.
- Mode, temperature, fan, timer, and existing M1/M2/M3 memory recall.
- Device-reported temperature and runtime limits; no firmware modifications.
- Live device status, command confirmation and explicit errors when changes
  cannot be verified.
- Fahrenheit and Celsius display, configurable provisional remote-style rounding.
- Instant temperature adjustment with a bounded latest-wins command queue.
- Remembered and renameable devices, automatic local clock sync, and a native device picker.
- Device memory and Biorhythm names and recall, firmware information, LED and beep settings where reported by the device.
- Human-readable runtime limits, quick timer presets and end-time estimates.
- Simulation mode and shareable raw status packets for hardware diagnostics.
- Apple Shortcuts / Siri actions for mode, off, temperature, fan, timer,
  memory recall, status, and combined configuration.
- No accounts, telemetry, or cloud service.

## Build

JDK 21 and the checked-in Gradle wrapper are required.

```sh
./gradlew -PenableAndroid=false :shared:jvmTest
```

If the checkout path contains an apostrophe, Gradle's JVM test worker may
fail to load classes. Use a checkout path without apostrophes (e.g. `BetterJet`).

On a Mac with Xcode installed:

```sh
brew install xcodegen
xcodegen generate --spec iosApp/project.yml
open iosApp/BetterJet.xcodeproj
```

The Xcode build phase compiles and links the Kotlin framework automatically.
Set an appropriate bundle identifier and development team for an on-device
development build. iOS 17 or later is required.

On Linux, [xcross](https://github.com/Sidpatchy/xcross) also supports building
the shared framework and SwiftUI host against a locally installed Darwin SDK:

```sh
xcross compose doctor
xcross compose build
```

The Darwin SDK must match the installed Swift toolchain. Xcode remains
the reference build for App Intents metadata, signing and TestFlight.
Use an xcross version with Kotlin/Native 2.4.20 support and iOS 17 deployment
target support. Older xcross versions hard-code iOS 15 for the Swift runner;
they can build `BedJetCore.framework` but cannot compile BetterJet's UI.
On newer Apple SDKs, SwiftUI's `@State` macro also needs a compatible
OpenAppleMacrosServer when compiling outside Xcode.

GitHub Actions runs the Kotlin tests on Linux and builds iOS simulator
applications and an unsigned release IPA using the Xcode 27 runner.
TestFlight uses the same iOS 27+ SDK while retaining iOS 17 as the minimum
deployment target.

### Android

Install JDK 21 and the Android SDK (platform 37.0 and build tools 37.0.0),
then set `ANDROID_HOME` or configure `sdk.dir` in `local.properties`.

```sh
./gradlew -PenableAndroid=true :androidApp:assembleDebug :androidApp:lintDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

For normal UI and performance testing, prefer the optimized preview APK
(non-debuggable, minified, signed with the local debug key):

```sh
./gradlew -PenableAndroid=true :androidApp:assemblePreview
adb install -r androidApp/build/outputs/apk/preview/androidApp-preview.apk
```

Both APKs are also available from successful CI runs as
`BetterJet-android-debug` and `BetterJet-android-preview`. The two variants
can replace one another if they use the same signing key. Android 12
(API 31) or newer is required.
Allow Nearby devices when connecting to a real BedJet; demo mode does not
require Bluetooth permission. Device information is fetched automatically
on connection and can be refreshed from Settings. Android voice/automation
integrations are not implemented yet.

### Sideloading

1. Open the repository's **Actions** tab and select a successful **Build and test** run.
2. Download and extract the `BetterJet-unsigned-ipa` artifact to obtain `BetterJet.ipa`.
3. Import the IPA into your preferred sideloading/signing tool, such as AltStore
   or SideStore, and sign it using your own Apple account.

The IPA contains an unsigned `Payload/BetterJet.app`; it cannot be directly
installed on a normal iPhone without signing. No Apple signing credentials
are required for the ordinary CI build.

See [TestFlight setup](docs/testflight.md) for the optional manual signed
build/upload workflow, and the [hardware validation checklist](docs/hardware-testing.md)
for the first physical-device test.

## Architecture

```text
SwiftUI / App Intents                 Jetpack Compose
         |                                   |
BedJetClient (Swift)               BedJetAndroidClient (Kotlin)
         |                                   |
CoreBluetooth (iOS)                  Android BluetoothGatt
         \                                   /
          BedJetSession / TemperatureQueue
          shared Kotlin protocol / validation
```

`shared/` contains platform-independent wire encoding, status decoding,
temperature conversion, command validation, and per-device state.
`iosApp/` owns the iOS transport, UI and App Intents.
`androidApp/` owns the Android GATT transport, UI, runtime permissions and local
device preferences. Both use the same shared protocol and temperature queue.

## Known limitations and next steps

- Temperature truncation is a hypothesis, not a verified remote mapping.
- BedJet may stop sending status while off; an unconfirmed command is reported
  as such instead of guessing that it succeeded.
- Only one BLE client can connect to a BedJet at a time. Disconnect the
  official app if needed.
- Shortcuts target the last connected physical device. Background and
  locked-screen Bluetooth execution require on-device testing; iOS may
  suspend or refuse a connection.
- Combined Shortcut configuration is sequential, not atomic. Earlier
  successful steps are not rolled back if a later step fails.
- Multiple units can be discovered, remembered and selected, but simultaneous
  dual-zone management, device memory and Biorhythm editing, widgets and Android
  automation are future work. The public protocol documents memory/Biorhythm recall
  and metadata, but not the program write payload; no speculative writes are used.

## License and acknowledgements

GPL-3.0-only, see [LICENSE](LICENSE). Provided without warranty.

Protocol information was referenced from the GPLv3 C++ BedJet implementation
in [ESPHome](https://github.com/esphome/esphome/tree/dev/esphome/components/bedjet),
including `bedjet_codec.h`, `bedjet_codec.cpp`, `bedjet_const.h`, and
`bedjet_hub.h`. Thanks to ESPHome and its contributors for documenting the
BedJet 3 BLE protocol. The implementation here is in Kotlin and Swift.
Device clock, metadata, and Biorhythm recall support also reference the
[enhanced-bedjet BLE protocol documentation](https://github.com/duoi/enhanced-bedjet/blob/main/docs/BEDJET_BLE_API_REFERENCE.md).

Android uses Google's [Material Symbols](https://github.com/google/material-design-icons)
under the Apache 2.0 license (bundled in the Android app).

Before public App Store distribution, review GPLv3 compatibility with Apple's
distribution terms and any needed permissions from copyright holders.
