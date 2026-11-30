# Notification Relay

A Kotlin Android 8.0+ (API 26+) app that sends newly posted or updated notification titles and text to one Bluetooth Low Energy (BLE) central. It uses Android's `NotificationListenerService`, not an accessibility service. The phone is the BLE peripheral/GATT server; the receiver must implement the protocol below. No existing receiver protocol was assumed.

## Build and install

Open this directory in Android Studio, install Android SDK Platform 35 and use JDK 17. Allow Gradle to download its dependencies. Or set `ANDROID_HOME` to an SDK with platform 35 and build tools 34.0.0, then run `gradlew.bat testDebugUnitTest assembleDebug` on Windows or `sh gradlew testDebugUnitTest assembleDebug` on macOS/Linux. The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. Install it using Android Studio or `adb install -r app/build/outputs/apk/debug/app-debug.apk`. A debug APK is for testing; sign a release build separately for distribution.

The phone must support BLE peripheral advertising; not all phones do. A receiver must support BLE central mode, bonding and GATT indications. Neither an emulator nor a desktop Bluetooth connection is a substitute for testing the actual phone and receiver.

## Start and stop

1. Open the app and tap **Grant notification access**; enable Notification Relay in Android's settings and return to the app. This grants access to potentially sensitive notifications from other apps.
2. Turn Bluetooth on. Tap **Start relay**, grant Nearby devices/Bluetooth permissions if prompted (Android 12+), then tap **Start relay** again. If prompted to turn on Bluetooth, accept and tap **Start relay** again. On Android 13+, optionally tap **Allow relay status notification** so the ongoing status and Stop action appear in the notification drawer. Denying that permission does not prevent the foreground service from running; Android's active-apps/Task Manager still shows it.
3. Scan on the receiver for the service UUID below, connect, and complete Android's pairing prompt and any receiver-side pairing confirmation. The phone attempts to initiate bonding on connection. Discover services and enable **indications**, not notifications, on the event characteristic's CCC descriptor. If subscription fails while pairing is in progress, retry after bonding completes. The app displays its status.
4. Post a new notification from another app while connected and subscribed. Tap **Stop relay** in the app or the foreground notification to stop sharing. Notification access can also be revoked in system settings. If the listener disconnects, the relay stops.

The service is explicitly started by the user and is not automatically restarted after a reboot, force-stop, process termination, or OS stop. Restart it from the app. Only events received while running and subscribed are sent: there is no history, replay, or delivery guarantee. The phone's OS, notification access settings, work profiles, application behavior, power management, and BLE implementation may affect availability. The app ignores its own notifications and does not send removals, actions, images or attachments. Other apps may omit or redact fields.

## BLE protocol v1

All UUIDs are 128-bit. The advertising payload contains the service UUID, without a device name.

| Item | UUID / value |
|---|---|
| Primary service | `6c0b9a00-7c37-46a9-81a2-d7c43d064821` |
| Event characteristic | `6c0b9a01-7c37-46a9-81a2-d7c43d064821` |
| Event property | Indicate (not read, write, or notify) |
| Client characteristic configuration descriptor (CCC) | `00002902-0000-1000-8000-00805f9b34fb` |
| Subscribe | Write `02 00` to CCC over an encrypted connection after bonding; `00 00` unsubscribes. |

The CCC requires an encrypted link and the app additionally checks Android's bonded state. A receiver that cannot pair or encrypt cannot subscribe. Only one central is accepted at a time. Pairing is initiated on connection; pairing UI and support vary by device. A previously bonded device can reconnect and subscribe again; the CCC subscription does not persist across connections.

Each GATT indication is a fragment; the receiver confirms each indication according to BLE, then reassembles bytes in index order before decoding UTF-8. Multi-byte integers are unsigned big-endian.

| Offset | Bytes | Meaning |
|---|---:|---|
| 0 | 1 | Protocol version, `01` |
| 1 | 4 | Record ID, incrementing modulo 2^32 per service run |
| 5 | 2 | Zero-based fragment index |
| 7 | 2 | Total fragment count |
| 9 | remaining | UTF-8 JSON bytes |

Fragment payload is at most negotiated ATT MTU minus 12 bytes (3-byte ATT indication overhead and 9-byte header); default MTU 23 gives 11 payload bytes. Concatenate all fragments with the same ID; IDs can restart when the service restarts. On disconnect, missing/duplicate/out-of-order fragments, invalid version/count, or a receiver-defined timeout, discard the incomplete record. Bounds-check all data. No fragment should be interpreted as a complete JSON document by itself.

The JSON has this shape (the actual bytes are compact JSON):

```json
{"v":1,"package":"com.example.mail","postedAt":1730000000000,"title":"Example","text":"Hello"}
```

`postedAt` is Android's notification post time in milliseconds since the Unix epoch; `package`, `title`, and `text` are strings. Missing title/text become empty strings; big text is preferred over ordinary text. Title is limited to 256 Unicode code points and text to 1024. The encoded record is capped at 8192 bytes and dropped if it exceeds that cap. At most 1024 fragments are queued in memory; an entire new record is dropped if it won't fit. One indication is in flight at a time; send errors or lack of confirmation for 10 seconds disconnect the receiver and discard queued fragments. BLE confirmation is not proof that the receiver application processed or stored a record.

## Privacy and security

The app has access to notifications from other apps, including potentially private messages, one-time codes, and financial or health information. It forwards every available title/text while a receiver is subscribed; there are no per-app filters. The app does not intentionally persist or log notification contents and has no internet permission. The receiver can of course store or forward what it receives.

Only a bonded device can subscribe, and the CCC requires link encryption. **This is not an application-level identity or allowlist:** any device already bonded with the phone that can connect and subscribe can receive data. Unpair untrusted devices in Android's Bluetooth settings; only approve pairing requests you recognize. BLE pairing security depends on both devices' I/O capabilities: Just Works pairing does not protect against active man-in-the-middle attacks. Use a receiver supporting authenticated pairing where needed, avoid pairing in untrusted environments, and do not treat this relay as suitable for high-security secrets. Advertisements reveal that the service is present. Stop the relay and revoke notification access when not needed.
