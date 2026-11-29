# Initial BedJet 3 hardware validation

Record the firmware version, iPhone model, iOS version, and whether the
physical remote keeps working while the app is connected.

## Connection and basic controls

1. Close/disconnect the official app. Keep the physical remote nearby.
2. Open BetterJet and select your own BedJet. Check that status appears; if
   it is idle, use the remote to start a normal mode and check again.
3. Change mode, target temperature, fan speed and timer on the remote. The
   app should update without touching its controls.
4. Test the reverse direction with ordinary, comfortable settings while
   monitoring the remote. A successful app command should match the remote.
5. Turn the unit off and check what status is reported. Keep the remote
   available to stop the unit if a command cannot be confirmed.
6. Disconnect, reopen the app, and test reconnection. Try briefly going out
   of Bluetooth range and coming back.

If connection fails during Bluetooth control discovery, open Settings →
Diagnostics and use **Share Bluetooth diagnostics**. The report lists the
characteristic UUIDs, advertised read/write/notification properties, and
discovery errors from the most recent connection attempt.

## Temperature mapping

Using a comfortable range in one mode, set adjacent temperatures on the remote.
For each, record:

| Remote display (°F) | App display (°F) | Raw target step | Exact °F |
| --- | --- | --- | --- |
| 78 | | | |
| 79 | | | |
| 80 | | | |

The app's Settings → Diagnostics shows the raw step and mathematical °F.
Try switching the **Truncate Fahrenheit** option; note which matches each
remote value. Share the table or the status packet with the developer only
if you choose to do so.

## Shortcuts

After connecting at least once, open Shortcuts and add BetterJet actions.
Test with the app visible first, then with it backgrounded, then with the
phone locked. Check each outcome against the remote.

- Set mode, target temperature, fan speed and timer.
- Get status and use its returned text in a subsequent action.
- Turn off.
- Try a combined configuration with limits appropriate to the chosen mode.
- Try a saved memory only if you know its contents.

Record confirmation errors and whether the physical device actually changed.
Do not assume success just because a BLE packet was written.

## Responsive controls and device settings

- In both demo and real mode, tap minus and plus repeatedly. Every accepted
  tap should change the displayed temperature immediately; the device should
  converge to the final value without replaying each intermediate tap.
- Switch modes or turn off while a setpoint is pending. Verify the pending
  change is discarded. While off, the target reads `--°`, but room and outlet
  readings remain visible (marked last known when stale).
- Check the clock after a safe power cycle and reconnection. The app reports
  the time update was sent, but the physical remote is the confirmation.
- Try a known M1–M3 memory and existing Biorhythm. Selection is only a
  last-requested indicator; verify the actual program on the remote.
- Check firmware and program names, LEDs and mute in Settings. Missing
  metadata is reported as unavailable; share diagnostics if needed.

## Android first-device validation

- Install the debug APK on Android 12 or newer. Deny Nearby devices permission
  initially and check that demo mode still works; then grant it and scan.
- Select, rename, disconnect, reconnect and forget a unit. Verify switching
  devices does not replay pending commands on the new connection.
- Check the above responsive-control and settings tests on Android, including
  rapid taps followed by Off. Verify the actual device, not just the UI.
- Return to the app after a connection loss or power cycle and check clock sync.
- Check that M1–M3/Biorhythm names populate automatically after connection.
  Refresh device information manually and share diagnostics if names or flags
  are missing. Android background execution is not guaranteed.
- Prefer the optimized preview APK when evaluating scrolling and animations.
  In demo mode, test rapid temperature taps in both directions, transitions
  across multiple digits, Celsius/Fahrenheit switching, and the system's
  reduced-animation setting. Actual device settings should remain untouched.
