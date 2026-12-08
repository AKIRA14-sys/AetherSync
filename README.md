# SwipeDrop

**Offline device-to-device file sharing for Android — pair with a code, swipe up, done.**

SwipeDrop is a native Android application (Kotlin + Jetpack Compose) that sends photos, videos, audio, documents, APKs and any other file directly between two Android devices over **Wi-Fi Direct + TCP**. No internet, no accounts, no cloud, no backend: files travel over the local peer-to-peer link only.

> **Status:** the app is implemented through all five development stages and builds in CI. Automated tests cover the protocol, crypto and transfer engine (see [Testing](#testing)). **Two-physical-device testing has not been performed yet** — see [Known limitations](#known-limitations).

---

## Features

| Area | What is implemented |
| --- | --- |
| Discovery | Wi-Fi Direct peer discovery with live device list, refresh, radar searching animation and failure handling |
| QR pairing | Host shows a QR code containing **only** a short-lived one-time code (no IP addresses, ports or other network data); guest scans it with the built-in camera scanner |
| Manual pairing | Host shows a 6-digit one-time code; guest types it in |
| Security | Codes expire after 2 minutes or after one use. The TCP handshake proves knowledge of the code with **HMAC-SHA256**, then derives an **ECDH P-256 → HKDF → AES-256-GCM** encrypted channel. Failed handshakes are rate-limited (5 per minute) |
| Mutual approval | Both devices must tap **Accept** — the peer's name is shown — before the session exists |
| Session | Trusted session lasts until a disconnect, a 30-minute idle expiry, or the user taps **End**. Files flow both ways without re-pairing |
| Transfer | Multi-file sending, original bytes (no re-compression), 64 KiB streaming chunks (large files are never loaded into memory), SHA-256 integrity check before a received file is published, progress / speed / ETA, cancel, retry, resume of interrupted files |
| SwipeDrop UX | Swipe a file card **upward** to send it — the gesture triggers the real transfer. Received files land with a cinematic 3D animation (depth, tilt, spring, shadows), with different treatments for images, video and documents; reduced-motion settings are respected |
| Background | Foreground service (`dataSync`) with a persistent progress notification, completion/failure notifications and a **Cancel all** action |
| Storage | Received files are written to `Download/SwipeDrop/` via MediaStore (Android 10+) or the public Downloads folder (Android 8–9). Incomplete files are never visible as finished downloads; duplicate names get ` (1)`, ` (2)` suffixes |

**Supported content:** photos, videos, audio, documents, PDFs, APKs, archives — any MIME type, multiple files per transfer.

---

## How devices connect

```
Device A (host)                          Device B (guest)
────────────────                         ─────────────────
1. "Host a session"                      2. Scan QR / type code
   creates Wi-Fi Direct group               ("Join a session")
   starts TCP server (port 9877)          3. Discovers nearby devices
   issues one-time code + QR                and taps the host
                                           4. Joins the Wi-Fi Direct group
5. TCP connect <───────────────────────────   dials the group-owner IP
6. ECDH/HMAC handshake (proves the code)
7. Both devices show Accept / Decline
8. Session established → files flow both ways over AES-256-GCM frames
```

The QR code and the manual code carry **only the pairing code** — the network endpoint is discovered through Wi-Fi Direct itself.

---

## Building the APK (GitHub Actions)

No local Android SDK is required:

1. Push to `master`/`main` or open a pull request — the **Android CI** workflow runs automatically.
2. Open the **Actions** tab → **Android CI** → the latest run.
3. When the run succeeds, open **Artifacts** at the bottom of the run page.
4. Download **`swipedrop-debug-apk`** — it contains `app-debug.apk`.
5. The **`reports`** artifact contains unit-test and lint reports.

The workflow runs `testDebugUnitTest`, then `lintDebug`, then `assembleDebug`, fails on any error and publishes the failing Gradle output as a check-run annotation.

Release signing is intentionally not configured: the workflow only produces the debug APK (no secrets are used or required).

---

## Permissions

| Permission | Why | When |
| --- | --- | --- |
| `NEARBY_WIFI_DEVICES` (Android 13+) / `ACCESS_FINE_LOCATION` (Android 8–12) | Wi-Fi Direct peer discovery | When you start hosting or join |
| `CAMERA` | Scan the pairing QR code | When you tap Scan |
| `POST_NOTIFICATIONS` (Android 13+) | Transfer progress/completion notifications | On first launch |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC` | Keep transfers visible in the background | Always (service only runs during a session) |
| `INTERNET`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | Local socket + Wi-Fi Direct plumbing | Always (install-time) |
| `WRITE_EXTERNAL_STORAGE` (Android 8–9 only) | Save to public Downloads | Only if you deny it, files fall back to app storage |

No broad storage access (`MANAGE_EXTERNAL_STORAGE`) is requested; pickers use the Storage Access Framework.

---

## Testing

### Automated (run on every CI push)

- `MessageCodecTest` — control-message framing round-trips and hostile input
- `PairingTest` — code generation, format checks, throttle behaviour
- `SecureChannelTest` — handshake success, wrong code rejection, forged hello rejection, frame tampering detection, oversized frames
- `PeerLinkTest` — approval lifecycle, decline, expiry, control/data routing
- `TransferFlowTest` — **end-to-end loopback transfers over real sockets**: single file, multiple files, cancel-mid-transfer + resume, integrity-failure rejection, simultaneous two-way transfer
- `TransferSessionTest`, `QRManagerTest` — model and QR payload rules

### Requires two physical Android devices (not yet performed)

- [ ] Devices discover each other via Wi-Fi Direct
- [ ] QR pairing works end to end (scan → handshake → mutual approval)
- [ ] Manual code pairing works; wrong/expired codes are rejected; lockout engages
- [ ] System Wi-Fi Direct invitation is accepted on the host
- [ ] Photo / video / document / multi-file transfers both directions without internet
- [ ] Cancel, retry and resume on a real transfer
- [ ] Background transfer + notifications with the app closed or screen locked
- [ ] Landing animation on the receiving device

---

## Known limitations / remaining tasks

1. **Physical-device verification pending** (list above). Everything else is covered by CI tests.
2. **Resume is per app-run on the sender**: the receiver keeps partial files across restarts, but a sender that is force-stopped loses the outgoing queue (a new send of the same file starts from byte 0).
3. Wi-Fi Direct requires the user to accept the **system** connection invitation on the host on first pairing (OS behaviour; SwipeDrop's own mutual approval happens on top of it).
4. On Android 8–9, saving to public Downloads needs the storage permission; without it files are saved to app-specific storage (still openable/shareable from the app's files).
5. Empty (0-byte) files are not transferable in v1.
6. Bluetooth-assisted discovery was intentionally **not** added: Wi-Fi Direct discovery alone covers the requirement and avoids extra permissions and radio usage.
7. Release signing is not configured (debug APK only).

---

## Development stages

- **Stage 1 — Native foundation:** Compose UI, navigation, branding, theming, permissions, real file pickers, CI hardening. ✅ build verified
- **Stage 2 — Discovery & pairing:** Wi-Fi Direct transport, QR + manual codes, mutual approval, encrypted session. ✅ build verified
- **Stage 3 — Transfers:** streaming engine, integrity, resume, cancel/retry, two-way. ✅ build verified
- **Stage 4 — SwipeDrop experience:** swipe-to-send, 3D landing animation, transitions. ✅ build verified
- **Stage 5 — Background & polish:** foreground service, notifications, permission review. ✅ build verified (device tests pending)

---

## Repository

- Package id: `com.aethersync.app` (unchanged for compatibility)
- App label: **SwipeDrop**
- Minimum Android: 8.0 (API 26) · Target: API 34
- Stack: Kotlin, Jetpack Compose (Material 3), Navigation Compose, Wi-Fi Direct, raw TCP + AES-GCM, ZXing (QR)
