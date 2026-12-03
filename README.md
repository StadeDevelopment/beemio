# Beemio

Beemio sends files between your devices and to other people without a server in the middle. Every byte travels over **Tor onion services**, end to end encrypted with the **Stade Core** suite, so there is no account to create, no cloud to upload to, and nobody between the two devices who can read, log, or keep what you send.

The name comes from *beam* and *I/O*. Built with Kotlin Multiplatform and Compose Multiplatform, Beemio runs natively on **Android**, **Windows**, **macOS**, and **Linux** from one shared codebase, and uses the same transport as [Stade](https://stade.dev) and [Wault](https://github.com/StadeDevelopment/wault).

## Core principles

- **No servers.** Devices connect to each other's onion services. There is nothing to breach, subpoena, or go down.
- **No accounts.** A device is identified by keys it generates, not by a login someone issues you.
- **You decide what lands.** Every incoming transfer asks first: *"You received files from X. Download?"*

## Security

- **Stade Core primitives.** Hybrid X25519 + **ML-KEM-768** key agreement, dual **Ed25519 + ML-DSA-65** signatures, BLAKE2b-256, HKDF and HMAC over BLAKE2b, and ChaCha20-Poly1305 for every frame.
- **Three-message hybrid handshake** bound to a pre-shared key from pairing. A device that does not hold one of your keys gets no reply at all.
- **Face-to-face pairing.** One device shows a QR code that is valid for ten minutes and works once; the other scans it, and both show a six-digit code that must match.
- **Every file is verified.** The sender hashes each file before offering it, and the receiver streams the BLAKE2b-256 and compares in constant time before the file is saved. Names are sanitised, risky types are flagged, and downloads are marked as coming from the internet.
- **Encrypted at rest.** Identity, keys, and peers live in a vault sealed with a key derived from your PIN with Argon2id and a device secret held in the Keychain, Android Keystore, DPAPI, or Secret Service. Partial downloads are staged encrypted. Escalating lockout, a duress PIN that wipes everything, auto-lock, and biometric unlock on Android.
- **Signed, Tor-only updates.** Releases carry a manifest signed with both Ed25519 and ML-DSA-65. The app checks it over Tor with no local DNS and refuses anything whose signature or hash does not match.

## Features

- **Your own devices stay in sync.** Pair two of your devices and the rest learn about each other automatically. Removing a device rotates the shared key.
- **Beam links.** Send to someone you have never paired with through a single-use link that opens a temporary onion service and uses throwaway identities on both ends.
- **Resume.** If Tor drops in the middle of a large file, the transfer continues from the last byte that arrived instead of starting over.
- **Text and links.** Send what is on your clipboard to another device, and copy it there with one tap.
- **Share from anywhere.** *Share → Beemio* on Android, *Open With → Beemio* on macOS, or drag and drop on the desktop.
- **Local network boost (optional, off by default).** When both devices are on the same Wi-Fi, a transfer can go directly between them after the Tor handshake, still end to end encrypted. Local addresses are only ever shared with an already-paired device.

## Platforms

| Platform | Package format |
|---|---|
| Android | native APK |
| Windows | `.exe` installer |
| macOS | `.dmg` |
| Linux | `.deb`, `.rpm` |

## Building

You need **JDK 17 or newer**. For Android you also need the Android SDK, pointed at by `local.properties` in the repository root:

```properties
sdk.dir=/path/to/Android/sdk
```

```bash
./gradlew :composeApp:compileKotlinDesktop        # desktop
./gradlew :composeApp:compileDebugKotlinAndroid   # Android
./gradlew :composeApp:run                         # run the desktop app
./gradlew :composeApp:assembleDebug               # debug APK
./gradlew :composeApp:desktopTest                 # tests (JVM, no device)
./gradlew :composeApp:torEndToEnd                 # full end-to-end run over real Tor
```

The first build that packages or runs the app downloads the Tor binaries that ship inside it, one per architecture, around 400 MB on disk, once. Every archive is checked against a pinned SHA-256 and the build fails on a mismatch. While you are only compiling or running tests you can skip it with `-x downloadTorBinaries -x downloadAndroidTorBinaries`.

## What Beemio deliberately doesn't do

- **No relay, no cloud fallback.** If both devices cannot be online over Tor at the same time, the transfer waits.
- **No accounts, no directory, no contact discovery.**
- **No LAN discovery.** Nothing is broadcast on your network, even with the local network boost turned on.
- **No previews of incoming files** before you accept them, and nothing opens on its own afterwards.
- **No analytics, telemetry, or crash reporting.**

## Status

Early, but the protocol is real and tested: 107 JVM tests cover the handshake, transfer, resume, device ring, beam links, vault, release signing, and fuzzing of every parser. A separate run drives several complete instances over real Tor through pairing, ring introduction, direct and ring transfers, beam links, removal, text, update checks, and the local network path. [BEEMIO.md](BEEMIO.md) documents the design and states exactly what is and is not done.

## License

GPL-3.0, like Stade and Wault. See [LICENSE](LICENSE).
