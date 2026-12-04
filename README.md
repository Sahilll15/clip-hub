# Clip Hub

Clip Hub turns an Android phone into a clipboard server on your home Wi-Fi. Anything you copy on a paired device goes to the phone, and every paired device can read it back. There is no cloud and no Apple ID involved, so it works across Macs and iPhones signed into different accounts.

```
  Mac (work)  ─┐                          ┌─ iPhone (Back Tap Shortcuts)
  Mac (home)  ─┼──  Android phone hub  ───┼─ any browser: http://<phone-ip>:8765/
               │   HTTP + WebSocket :8765 │
               │   mDNS _cliphub._tcp     │
```

What is in the repo:

- `app/` is the Android hub (Kotlin, no AndroidX). It runs a foreground service with the HTTP and WebSocket server, advertises itself over mDNS, keeps the history, writes incoming clips to the phone clipboard and picks up copies made on the phone.
- `hub-core/` is the server itself (NanoHTTPD), plain Kotlin/JVM. The Android app embeds it, and it also runs on a laptop for development and tests.
- `mac/` is the menu bar client (Swift, macOS 13+).
- The web page served at `/` works on any phone or laptop browser, including iPhone Safari.

Text only for now. Images are a later step.

## 1. Android phone (the hub)

### Install

Get the APK. Either build it (`./gradlew :app:assembleDebug`, output in `app/build/outputs/apk/debug/app-debug.apk`) or take it from a release.

On the phone, turn on Developer options (Settings, About phone, tap Build number seven times) and then USB debugging. Connect it to the Mac with a cable, accept the "Allow USB debugging" prompt, then run:

```bash
brew install --cask android-platform-tools
```

```bash
adb devices
```

```bash
adb install -r app-debug.apk
```

No cable? Use wireless debugging instead: Developer options, Wireless debugging, Pair device with pairing code, then `adb pair <ip>:<port>` and `adb connect <ip>:<port>` with the numbers it shows.

### The one-time ADB step (automatic capture)

Since Android 10 an app in the background cannot read the clipboard. Clip Hub gets around this without root. It listens for the line ClipboardService writes to the system log whenever it refuses Clip Hub's clipboard listener, which happens on every copy. Then it opens an invisible 1x1 screen for a fraction of a second, which is allowed to read the clipboard, sends the text and closes.

Reading the system log needs a permission only ADB can grant, and opening the invisible screen from the background needs "display over other apps". Run these once:

```bash
adb shell pm grant ai.chalkesahil.cliphub android.permission.READ_LOGS
```

```bash
adb shell appops set ai.chalkesahil.cliphub SYSTEM_ALERT_WINDOW allow
```

```bash
adb shell dumpsys deviceidle whitelist +ai.chalkesahil.cliphub
```

The last one stops battery optimisation from killing the hub. On OnePlus and other aggressive skins, also lock Clip Hub in the recent apps screen.

The grants survive app updates and reboots. They are lost if you uninstall the app.

Android 13 and later may show "Allow Clip Hub to access all device logs?" when the hub starts. Tap "Allow one-time access". That approval lasts until the hub service restarts, for example after a reboot. If you tap "Don't allow", capture stops and the app waits longer between retries so the dialog does not keep coming back.

If you skip the ADB step, copies made on the phone can still reach the hub three ways:

- Share sheet: share any text to "Clip Hub".
- Text selection menu: select text, then pick "Clip Hub" from the menu.
- Quick Settings tile: add "Send clipboard" to Quick Settings and tap it after copying.

### Run it

Open Clip Hub. It starts the hub and shows the address (for example `http://192.168.1.50:8765`), a QR code and a 6-digit pairing code that changes every 5 minutes and after each pairing. Give the phone a fixed IP in your router's DHCP settings so the address never changes. The Mac finds the phone over mDNS when you pair, but a changed address means pairing again, and iPhone Shortcuts need a fixed address.

Settings in the app:

- "Detect copies automatically" turns capture on or off.
- "Put incoming clips on this phone's clipboard" controls whether clips from other devices land on the phone clipboard.
- "Start the hub when the phone boots".
- Tap a device to change its mode or unpair it.
- "Clear history" deletes every stored clip. The notification has the same button.

## 2. Mac

Build the app and copy it to Applications:

```bash
cd mac && ./build-app.sh
```

```bash
cp -R "dist/Clip Hub.app" /Applications/
```

Open it. A clipboard icon appears in the menu bar and a pairing window asks for the hub address (filled in automatically when the phone is found over mDNS) and the code from the phone. Allow the "find devices on your local network" prompt.

It checks the Mac clipboard a few times a second, sends new text to the hub, and puts clips from other devices on the Mac clipboard. Clips that password managers mark as concealed or transient are never sent. The menu has the mode, "Send clipboard now", recent clips, "Open hub in browser", "Start at login" and Unpair.

The second Mac works the same way, whatever Apple ID it uses. Each Mac pairs on its own and gets its own token. If you copy the .app to the other Mac instead of building there, clear the download quarantine first:

```bash
xattr -dr com.apple.quarantine "/Applications/Clip Hub.app"
```

The token and settings live in `~/Library/Application Support/ClipHub/config.json`, readable only by your user.

### Work Mac and company policy

A work Mac may be managed (MDM), and your company may not allow its clipboard to be copied to personal devices. Check the policy before pairing a work Mac. Each device has a mode, set both in the Mac menu and on the phone (tap the device):

| Mode | Mac sends its copies | Mac receives clips |
| --- | --- | --- |
| Sync both ways | yes | yes |
| Send only | yes | no |
| Receive only | no | yes |
| Paused / Disabled | no | no |

For a work Mac under a no-export policy, use "Receive only". Nothing copied on that Mac leaves it, and you can still paste things from your personal devices. The Mac client enforces its own mode before anything leaves the machine, and the hub enforces the mode set on the phone as well. If even receiving is not allowed, use Paused, or do not install it there.

## 3. iPhone

### Web page

Scan the QR code on the phone with the iPhone camera. It opens the hub page and pairs on its own. Or open `http://<phone-ip>:8765/` in Safari and type the code. Add the page to the Home Screen. It shows the history live. Tap a clip to copy it, or paste into the box and tap Send.

Then tap "Show token for iOS Shortcuts". It shows this browser's token and copies it. The Shortcuts below use it.

### Back Tap Shortcuts

iOS does not let apps sync the clipboard in the background, so the iPhone uses two Shortcuts on Back Tap.

**Paste from Hub** (hub to iPhone clipboard)

1. Open Shortcuts, tap +, name it "Paste from Hub".
2. Add "Get Contents of URL". URL: `http://192.168.1.50:8765/clip` with your phone's address.
3. Tap the arrow on that action. Method: GET. Headers: add `Authorization` with value `Bearer <your token>`.
4. Add "Copy to Clipboard" (it takes the previous result).
5. Optional: add "Show Notification" with the text "Copied from hub".

**Send to Hub** (iPhone clipboard to hub)

1. New shortcut, name it "Send to Hub".
2. Add "Get Clipboard".
3. Add "Get Contents of URL". Same URL. Method: POST. Same `Authorization` header. Request Body: JSON, add a Text field with key `text` and the value set to the Clipboard variable.
4. Optional: add "Show Notification" with the text "Sent to hub".

Bind them to Back Tap: Settings, Accessibility, Touch, Back Tap. Set Double Tap to "Paste from Hub" and Triple Tap to "Send to Hub".

The first run asks to allow local network access and clipboard access. Choose Allow, and in each Shortcut's settings (the i button, Privacy) set clipboard access to "Always Allow" so it stops asking.

A custom iOS keyboard that pastes from the hub directly is a stretch goal and not in v1.

## Security

- Pairing needs the 6-digit code shown on the phone. Five wrong codes lock pairing for 30 seconds and issue a new code.
- Each device gets its own random 256-bit token, sent with every request (`Authorization: Bearer ...`; the WebSocket uses `?token=` because browsers cannot set headers there). The hub keeps only a SHA-256 of each token.
- If the hub stops answering, the Mac looks for it over mDNS but never switches on its own, because any device can advertise `_cliphub._tcp`. It offers "Pair again", and the pairing window asks you to check the address against the one shown on the phone, because a rogue device could accept any code. Real hub identity pinning (TLS or a key fingerprint) is not in v1. A fixed IP for the phone avoids this.
- The hub answers only requests from private, loopback and link-local addresses, so a misconfigured port forward still gets refused. It does not use TLS, and tokens travel in plain HTTP, so someone actively attacking your Wi-Fi could read them. Treat it as trusted home Wi-Fi only, not café or office Wi-Fi.
- Clip text lives only in the app's private storage on the phone (`files/hub/clips.json`, newest 200 clips). App backup is off. "Clear history" on the phone, in the notification or on the web page deletes it all.
- Clips marked sensitive on Android, and concealed or transient clips on the Mac (password managers), are not sent.

## API

| Method and path | Auth | What it does |
| --- | --- | --- |
| `GET /` | none | Web page |
| `GET /health` | none | `{"ok":true}` |
| `POST /pair` | none | Body `{"code":"123456","name":"Mac"}`, returns `{"token","deviceId","name"}` |
| `GET /clip` | receive | Latest clip as `text/plain` (204 when empty) |
| `POST /clip` | send | Body as `text/plain`, or JSON `{"text":"..."}` |
| `GET /clips?limit=50` | receive | `{"clips":[{id,text,deviceId,deviceName,ts}]}` |
| `DELETE /clips` | send | Clear history |
| `GET /me` | any | This device's name and mode |
| `GET /ws?token=` | receive | WebSocket: `{"type":"clip","clip":{...}}` and `{"type":"cleared"}` |

## Development

Requires JDK 17 or newer and the Android SDK (set `sdk.dir` in `local.properties`).

Run the hub on a laptop, without a phone:

```bash
./gradlew :hub-core:run --args="8765 data"
```

It prints the pairing code. Pair the Mac client against it without the dialog, using a separate config folder:

```bash
CLIPHUB_HOME=/tmp/cliphub-test mac/.build/release/ClipHubMac --pair 127.0.0.1:8765 <code>
```

Tests for pairing, auth, modes, UTF-8 and dedupe:

```bash
./gradlew :hub-core:test
```

Verified on 4 Dec 2026: Mac client to desktop hub to browser and back, live over WebSocket; the APK on an Android 17 phone, reachable from the Mac over Wi-Fi, found over mDNS, and capturing a copy made in Chrome automatically. The iPhone Shortcuts are documented but were not run on a device.

## License

MIT. See [LICENSE](LICENSE).
