# Devil Joystick

Android touchscreen controls send a compact binary Xbox 360 gamepad state to a Windows receiver. The wire packet is **16 bytes**: `<HhhhhBBHH` (sequence, four axes, two triggers, buttons, flags), little-endian. The format string contains 16 bytes; the contradictory 14-byte description is not used.

## Windows receiver setup

1. Install Python 3.10 or later and the ViGEmBus driver. The `vgamepad` package uses ViGEmBus to create the virtual Xbox 360 controller.
2. From the workspace root, create a virtual environment and install dependencies:

   ```powershell
   py -3.10 -m venv .venv
   .\.venv\Scripts\Activate.ps1
   python -m pip install -r pc-receiver\requirements.txt
   ```

3. Allow gamepad UDP and discovery traffic through Windows Defender Firewall on private networks. Run PowerShell as Administrator:

   ```powershell
   New-NetFirewallRule -DisplayName "Mobile Gamepad UDP" -Direction Inbound -Protocol UDP -LocalPort 5005,5006 -Action Allow -Profile Private
   ```

   The TCP listener binds to `127.0.0.1`; it is intended for ADB reverse and is not exposed to the LAN.
4. Start the receiver either in the console:

   ```powershell
   python pc-receiver\receiver.py
   ```

   The receiver listens on TCP `127.0.0.1:5005`, UDP `0.0.0.0:5005`, and discovery UDP `0.0.0.0:5006`. It supports up to four connected phones, creating a separate virtual Xbox controller and packet/watchdog state for each. UDP phones are identified by their source IP; TCP connections each receive their own player slot. The receiver log reports player connections and rejects additional devices when all four slots are occupied. An idle player slot is released after two seconds, while its gamepad inputs are neutralized after 200 ms. Laptop touchpad or mouse movement briefly drives the right stick only when one phone is connected, avoiding unwanted input to one player in multiplayer sessions.
   For the desktop window, run `python pc-receiver\desktop_app.py`. Select **Start host** to start the saved Windows hotspot, automatically fill its SSID/password, generate the pairing QR, and start the receiver. To use an already active hotspot manually, enter its SSID, password, and laptop IPv4 address (normally `192.168.137.1`), then select **Generate QR code** and **Start receiver**. The window also includes **Stop hotspot**, **Stop receiver**, and the receiver log. The QR resizes with the window; on short windows, scroll to reach the lower controls.

   Phone mouse cursor actions run on a separate worker so a stalled Windows mouse hook cannot block gamepad packet handling. Mouse or keyboard injection errors are reported in the receiver log; if you have an older receiver already running, stop and start it to load the updated code.

   Automatic Windows hotspot access requires the packaged MSIX version. From PowerShell, run `.\pc-receiver\build_msix.ps1`; it builds, locally signs, and installs the app. This requires the Windows 10/11 SDK. The MSIX declares Windows' `wiFiControl` capability; the portable `.py` version does not have the package identity required for this control. Stop any already-running console receiver before starting another receiver from the desktop window.

## Android app setup

Open `android-gamepad` in Android Studio with Android SDK 35 and JDK 17 selected under **Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK**, then build/run the `app` configuration. The app is named **Devil Joystick**, opens in landscape, and requires Android 8.0 (API 26) or later.

### USB over ADB

Connect the phone with USB debugging enabled, then run on the PC:

```powershell
adb reverse tcp:5005 tcp:5005
```

In the app, select **USB / ADB TCP** and connect. The connection bar shows the active transport, target, transmit rate, and the most recent send error.

### Router UDP or direct UDP

Choose **Router UDP** or **Direct UDP**, enter the PC's reachable IPv4 address, and connect. Router UDP also offers broadcast discovery (the PC and phone must be on the same LAN, with the private firewall rule enabled). The last IP is saved on the phone. Direct UDP defaults to `192.168.137.1` for the laptop hotspot setup shown in this project; use your laptop's actual hotspot adapter address if it differs.

Choose **GAME** for the virtual controller or **K+M** for computer input. **KEYS** displays a tappable QWERTY keyboard on the phone (letters, numbers, shifted symbols, space, backspace, delete, tab, enter, and escape); it does not open Android's text keyboard. Tap each phone key to send it to the PC. **MOUSE** uses the phone touchpad: one-finger movement moves the cursor, one-finger tap clicks, two-finger tap right-clicks, two-finger movement scrolls, and pinch zoom sends Ctrl+scroll. Three-finger swipes switch apps/show Task View/show desktop; a three-finger tap opens Windows Search. The held **LEFT CLICK / RIGHT CLICK** buttons support dragging. Held mouse buttons are released after a disconnect. In **GAME** mode, the right-side **STICK / PAD** selector chooses an analog stick or a touch surface mapped to the right stick. The laptop's physical touchpad/mouse also briefly overrides the right stick in joystick mode.

For local multiplayer, connect each phone to the same receiver and select **GAME** on each. Each phone is assigned its own virtual Xbox controller, up to four. Confirm they appear separately in `joy.cpl`, then assign each controller in a game that supports local multiplayer. Controller numbering follows connection/slot availability and may change after a disconnect.

In **GAME** mode, tap **EDIT** to customize the controller layout. Drag any outlined control to reposition it; drag its lower-right corner to resize it. The layout is saved on the phone when you leave edit mode. Use **SET → Reset control layout** to restore the default arrangement.

Button vibration is off by default. Change it with **SET → Button vibration**; the preference is saved on the phone.

To pair from the QR, tap **SCAN QR** in the Android app and scan the desktop receiver window. Android asks permission to use nearby Wi-Fi and shows its system prompt before joining the hotspot; after joining, the app selects Direct UDP and uses the receiver address from the QR. The QR contains your hotspot password, so keep it private.

## Verification

Run the receiver protocol, watchdog, stale-sequence, and TCP-framing checks from the workspace root:

```powershell
python -m unittest discover -s pc-receiver -p "test_*.py" -v
python pc-receiver\loopback_test.py
```

The loopback script includes the packet round-trip and watchdog checks as well as a fragmented TCP read check.

On Windows, start the receiver and run `joy.cpl`. Select the virtual Xbox 360 controller and verify sticks, triggers, and buttons. To verify the failsafe, hold a control and disconnect the phone; the control should return to neutral within 200 ms.

## Protocol and controls

Each packet is exactly 16 bytes (`struct.calcsize("<HhhhhBBHH") == 16`), little-endian:

| Field | Type | Meaning |
| --- | --- | --- |
| `seq` | `uint16` | Wrapping sequence counter |
| `lx`, `ly`, `rx`, `ry` | `int16` | Stick axes |
| `lt`, `rt` | `uint8` | Analog triggers |
| `buttons` | `uint16` | Gamepad controls in bits 0–13; mouse left/right held in bits 14–15 when mouse mode is active |
| `flags` | `uint16` | Bit 0 requests neutral state; bit 1 selects mouse mode; bit 6 marks a keyboard key event; bit 7 selects keyboard mode. Mouse left/right held states use bits 14–15 of `buttons`. In keyboard mode, `lx` and `ly` hold the low/high 16-bit halves of a Unicode code point; 8, 9, 13, 27, and 127 represent Backspace, Tab, Enter, Escape, and Delete. |

TCP reads are accumulated to full packet boundaries. UDP packets are accepted only at the exact protocol size, and sequence ordering is wrap-safe across both listeners. Touch sticks use pointer tracking, circular clamping, and an 8% deadzone. Gyro steering uses the game rotation vector and provides center calibration.
