# Contributing to Beemio

Thanks for taking an interest in Beemio. This file explains how to get the project running, what we expect in a pull request, and which changes need a conversation before you spend time on them.

Beemio is built by the same people as [Stade](https://stade.dev) and [Wault](https://github.com/StadeDevelopment/wault) and follows the same conventions. If you have contributed there, none of this will surprise you.

## Everything is in English

Beemio is developed in English. That means **code, identifiers, commit messages, pull request titles and descriptions, and issues**, all of it in English, regardless of the language you and the maintainers happen to share.

**Beemio is a product name and is never translated** or transliterated in any locale. The same goes for *Beam* as the name of a link.

The exceptions to English are the obvious ones: translated interface strings live in `AppStrings.kt`, a language's own name stays in its own language, and test fixtures may contain whatever text the test is actually about.

## Getting it building

You need **JDK 17 or newer**. For Android you also need the Android SDK, pointed at by a `local.properties` file in the repository root:

```properties
sdk.dir=/path/to/Android/sdk
```

```bash
./gradlew :composeApp:compileKotlinDesktop        # desktop
./gradlew :composeApp:compileDebugKotlinAndroid   # Android
./gradlew :composeApp:run                         # run the desktop app
./gradlew :composeApp:assembleDebug               # debug APK
```

The first build that packages or runs the app downloads the Tor binaries that ship inside it, one per architecture. Expect around 400 MB on disk, once. Every archive is checked against a pinned SHA-256 before it is unpacked, and the build fails on a mismatch, so a download that does not match is a real problem, not something to work around.

While you are only compiling or running tests, `-x downloadTorBinaries -x downloadAndroidTorBinaries` skips it.

## Tests

```bash
./gradlew :composeApp:desktopTest                 # JVM, no device
./gradlew :composeApp:torEndToEnd                 # several instances over real Tor
./gradlew :composeApp:connectedDebugAndroidTest   # needs a device
```

The first is plain JVM tests and is what CI runs on every pull request. Run it before you push. The second starts complete Beemio instances, each with its own embedded Tor, and drives them through pairing and transfers; run it if you touched the transport, the handshake, or the service. A green JVM suite says nothing about whether the Android app starts, so **if you touched anything under `androidMain`, run the connected test.**

If you are fixing a bug, **add a test that fails without your fix**. Anything that can only be checked by hand (a QR scan, a fingerprint prompt, a share sheet) should say so explicitly, along with what you did check.

## Before you open a pull request

- **Both targets have to compile.** Most of the code is shared, and it is easy to change common code in a way that only breaks one platform.
- **Keep it to one subject.** A bug fix and a refactor in the same pull request take much longer to review than two pull requests.
- **Match the surrounding code.** Naming, formatting, and structure should look like the file you are editing.
- **No code comments.** This is deliberate and universal in the codebase. Prefer a well-named function or variable over a comment explaining an unnamed one. If something genuinely cannot be made self-explanatory, put the explanation in [BEEMIO.md](BEEMIO.md), where reviewers will read it.

## Adding or changing interface text

Never hard-code text that a user will see. Every string goes through `AppStrings.kt`: declare it, then add it to both the English and the Turkish set. The build will not compile until every locale has it.

## Changes that need a discussion first

Open an issue before writing code if your change touches any of these. These areas carry the guarantees the app makes, and a change here can be correct code that we still cannot take.

- **Cryptography**: the handshake, the session frames, pairing, the vault format, release signing.
- **The transfer protocol and resume.** A change that is right on one side and wrong on the other corrupts files.
- **Transport**: Tor, beam links, the local network boost. Much of this cannot be verified without real devices.
- **Anything that contacts a server.** Beemio has none apart from the signed update check over Tor, and a new outbound endpoint is a change to the threat model rather than a feature.
- **New dependencies**, especially ones with their own network behaviour.

## What we will not merge

- **Analytics, telemetry, or crash reporting that leaves the device.**
- **Relays, cloud fallback, accounts, or a central directory.**
- **A transport that is not Tor by default**, or local network discovery that broadcasts.
- **Receiving without asking.** Every incoming transfer is approved by the person receiving it.
- **Unauthenticated pairing.** A pairing flow without a compared short authentication string is a machine-in-the-middle waiting to happen.

If you think one of these deserves reconsidering, open an issue and make the case there.

## Reporting a security problem

Do not open a public issue for a vulnerability. Contact us privately and give us a chance to ship a fix first.
