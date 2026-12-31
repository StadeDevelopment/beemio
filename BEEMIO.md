# Beemio

Beemio is Stade Development's serverless file transfer app. A file leaves one device and arrives on another, a MacBook to a Samsung phone or a Linux desktop to a Windows laptop, travelling only over Tor onion services and protected end to end by **Stade Core**. There is no account, no relay, no upload, and no server that could keep a copy.

This file is the architecture and security reference. The codebase carries no comments; design rationale lives here. Every section ends with its implementation status, so it is always clear what is built, what is tested, and what is still a plan.

## Stack

| Layer | Choice |
|---|---|
| Language | Kotlin 2.0, Kotlin Multiplatform, one Gradle module (`composeApp`) |
| UI | Compose Multiplatform + Material 3, Wault's palette, shapes and type scale |
| Crypto | BouncyCastle 1.84 (`jvmCommonMain`) behind `CryptoApi` / `PqCrypto` |
| Network | Embedded Tor (Tor Expert Bundle, SHA-256 pinned at build time), ported from Wault |
| Platforms | Android (API 26+), Windows, macOS, Linux (Compose Desktop on the JVM) |
| Package | `dev.stade.beemio` |

Source sets: `commonMain` holds the protocol, the transfer engine and all UI and contains no `java.*`; `jvmCommonMain` holds BouncyCastle, Tor, disk I/O and the runtime service; `androidMain` and `desktopMain` hold only the platform glue (file pickers, drag and drop, app directories, the Tor binary loader).

## Threat model

Beemio defends against:

| Adversary | What they can do | What stops them |
|---|---|---|
| The network (ISP, Wi-Fi owner, state) | Watch and modify all traffic | Tor hides who talks to whom; Stade Core encrypts and authenticates inside Tor |
| Tor relays, including the rendezvous point | See and modify cells | Onion services are end-to-end; Stade Core runs inside them anyway |
| Someone who learns a device's onion address | Connect to it at will | Without a pre-shared key the device never answers (see *PSK hint*) |
| An attacker in the middle of pairing | Substitute keys | Fingerprint in the QR code, PSK in the key schedule, six-digit comparison |
| A quantum computer, later, on recorded traffic | Break X25519 / Ed25519 | ML-KEM-768 in every handshake, ML-DSA-65 next to every Ed25519 signature |
| A paired but malicious sender | Send hostile files and names | Size, offset and hash checks; file-name sanitising; containment check; quarantine marks; executable warnings |
| Someone holding a stolen PSK | Impersonate a paired device | The handshake also requires the paired identity's dual signature |

Beemio does **not** defend against: a compromised operating system on either end, a recipient who forwards what they received, or traffic-analysis attacks against Tor itself (timing correlation by an adversary watching both ends). File sizes are visible to the recipient before accepting, by design.

## Stade Core primitives

Identical to Stade and StaDesk:

| Purpose | Primitive |
|---|---|
| Classical signature | Ed25519 |
| Post-quantum signature | ML-DSA-65 (FIPS 204) |
| Classical key agreement | X25519, all-zero (non-contributory) results rejected |
| Post-quantum KEM | ML-KEM-768 (FIPS 203) |
| Hash | BLAKE2b-256 |
| KDF / MAC | HKDF and HMAC over BLAKE2b-256 |
| AEAD | ChaCha20-Poly1305 |

Every signature is a dual signature: `ed25519_sig (64) || mldsa65_sig (3309)`, and both must verify. A forged Ed25519 half with a valid ML-DSA half fails, and the other way round.

Wault's `JvmCrypto` uses HKDF/HMAC over SHA-256; Beemio's copy was moved to BLAKE2b-256 to match the Stade Core table. The two are not wire compatible and do not need to be.

**Status:** implemented and tested (`HandshakeTest.dualSignatureNeedsBothHalves`).

## Identity and BEEM ID

An identity is an Ed25519 key and an ML-DSA-65 key. The public identity is `ed25519_pk (32) || mldsa65_pk (1952)` = 1984 bytes.

```
fingerprint = BLAKE2b-256("beemio-fp-v1\0" || public identity)        32 bytes, used for pinning
digest      = BLAKE2b-256("beemio-id-v1\0" || public identity)
BEEM ID     = "BEEM-" + top 60 bits of digest as 12 Crockford base32 characters, grouped XXXX-XXXX-XXXX
```

The BEEM ID is for people to read and compare. It is never used to make a trust decision: every check compares the full 32-byte fingerprint or the full public identity in constant time. The separate domain tags mean a Beemio ID can never collide with a Stade or StaDesk ID derived from the same keys.

**Status:** implemented and tested.

## Pre-shared keys and the PSK hint

Every Beemio connection is keyed by a 32-byte pre-shared key in addition to the ephemeral key agreement. There are three kinds:

| Mode | Code | Where the PSK comes from | Lifetime |
|---|---|---|---|
| Trusted | 1 | Derived at pairing: `HKDF(channel_binding, "", "beemio trusted psk v1")` | Until the peer is removed |
| Pairing | 2 | 32 random bytes inside the QR code | Single use, 10 minutes |
| Beam | 3 | 32 random bytes inside a beam link | Single use, sender-chosen expiry |

The initiator never names which key it is using. It sends a 16-byte **hint**:

```
hint = HKDF(psk, salt = nonce || eI_x25519, info = "beemio psk hint v1" || mode, 16)
```

The responder recomputes the hint for every candidate key of that mode (paired peers, the live pairing code, live beam links) and compares in constant time. No match means the responder closes the connection **without sending a single byte**. Consequences:

- A scanner that finds a Beemio onion address learns nothing, not even that it is Beemio.
- The hint is fresh per connection (it depends on the nonce and the ephemeral key), so two connections from the same peer cannot be linked by an observer of the responder.
- The mode is inside the hint, so a pairing key cannot be replayed as a trusted key or the other way round (`HandshakeTest.modeIsBoundIntoTheHint`).

**Status:** implemented and tested (`unknownPskGetsNoReplyAtAll` asserts the responder sends zero frames).

## Handshake

StaDesk's three-message hybrid handshake, extended with the PSK and the hint. The initiator is whoever dials the onion address; the responder is the onion service.

```
1. I → R  hello  = version u16 (1) || mode u8 || hint (16) || eI_x25519 (32) || eI_mlkem768_ek (1184) || nonce (32)
2. R → I  reply  = eR_x25519 (32) || mlkem_ct (1088) || AEAD(k_hs_R, nonce 0, R_public || R_dual_sig, aad = th2)
3. I → R  finish = AEAD(k_hs_I, nonce 0, I_public || I_dual_sig, aad = th3)
```

Key schedule (`H` = BLAKE2b-256):

```
ikm  = X25519(eI, eR) || ML-KEM-768 shared secret || psk
th1  = H("beemio-hs-v1\0" || hello)
th2  = H(th1 || eR_x25519 || mlkem_ct)
k_hs_R, k_hs_I = HKDF(ikm, salt = th2, "beemio hs responder" / "beemio hs initiator")
R signs "beemio-auth-v1\0" || "R" || th2
th3  = H(th2 || sealed responder auth)
I signs "beemio-auth-v1\0" || "I" || th3
th4  = H(th3 || finish)
send/receive keys = HKDF(ikm, salt = th4, "beemio session initiator to responder" / "... responder to initiator")
channel_binding   = HKDF(ikm, salt = th4, "beemio channel binding")
```

Each handshake key encrypts exactly one message, so the all-zero nonce is safe.

Properties:

- **Hybrid post-quantum.** The session key depends on X25519, ML-KEM-768 *and* the PSK. Breaking one is not enough.
- **Forward secrecy per transfer.** Both ephemeral key pairs are generated per connection and their private halves are zeroed as soon as `ikm` is built. Seizing a device later does not decrypt recorded transfers, even with the long-term identity and PSKs.
- **Mutual authentication.** Both sides dual-sign the transcript. The initiator always pins the responder's fingerprint (from the pairing record, the QR code or the beam link). In trusted mode the responder also requires the initiator's full public identity to equal the paired peer bound to that PSK, so a stolen PSK alone is useless (`responderRejectsAnInitiatorThatIsNotThePairedDevice`).
- **Identity hiding.** Identities travel only inside AEAD under keys that need the PSK.
- **Downgrade resistance.** Version and mode are inside `th1`.
- **No plaintext fallback.** Wault's LAN link layer silently falls back to plaintext if its key exchange frame is missing. Beemio has no such path: any handshake or frame failure closes the connection.

**Status:** implemented and tested, including a tampered reply, a wrong responder and a wrong initiator.

## Session frames

```
frame = counter u64 BE (8) || ChaCha20-Poly1305(key_dir, nonce = 0^4 || counter, aad = counter)
```

- Each direction has its own key, so counters never collide across directions.
- Tor streams are reliable and ordered, so the receiver requires `counter == expected` exactly. A replayed, reordered or dropped frame is a protocol error that tears the channel down; no sliding window is needed.
- `u64::MAX` is never used; reaching it requires a new handshake.
- Plaintext frames are capped at 1 MiB; the TCP layer refuses length prefixes above 2 MiB before allocating.

**Status:** implemented and tested (`replayedAndReorderedFramesAreRejected`, `forgedFrameIsRejected`).

## Pairing

Pairing is face to face. Device A shows a QR code; device B scans it (camera on Android, paste on desktop).

```
QR text = "BEEMIO:P1:" || base32( kind u8 || A_fingerprint (32) || psk (32) || A_onion_key (32) || expires u32 )
```

The payload is 101 bytes. Upper-case base32 and the `BEEMIO:P1:` prefix keep it inside QR alphanumeric mode, so the code stays small and easy to scan. The onion address is carried as its raw 32-byte ed25519 key and re-encoded with the v3 checksum on the other side.

1. B dials A's onion and runs the handshake in **pairing** mode with the QR PSK, pinning A's fingerprint from the QR. A accepts any initiator identity: possession of the QR is the credential.
2. A deletes the code the moment a handshake with it succeeds, so it cannot be used twice.
3. Inside the channel both sides send `0x10 || label || platform || onion_key (32)`.
4. Both screens show a six-digit code derived from `channel_binding` and the other device's name and BEEM ID. The users compare them. This is defence in depth for the case where someone photographed the QR code first: they would get the pairing, but the real user's scan would then fail and the numbers on the two real screens would not match.
5. Both send `0x11 || accepted`. Only if both accepted, each stores the peer with `psk = HKDF(channel_binding, "beemio trusted psk v1")`.

The QR also carries the **kind**: *my device* or *a person*. Files from a person always ask before they are accepted; files from your own devices can be accepted silently if you turn the prompt off.

**Status:** implemented and tested end to end over an in-memory pipe (`pairingRunsEndToEndAndBothSidesDeriveTheSamePsk`, `pairingDeclinedOnOneSideIsDeclinedOnBoth`). Verified on the real Tor network by `torEndToEnd`.

## Transfer protocol

Messages inside the secure channel. The sender is whoever has files, independent of who dialled.

```
0x01 OFFER        transfer_id (16) || count u32 || count × (path u16-len UTF-8 || size u64 || BLAKE2b-256 (32)) || note u16-len UTF-8
0x02 ACCEPT       count u32 || count × (state u8 || resume_offset u64)   state: 0 skip · 1 send · 2 already delivered · 3 already failed
0x03 DECLINE      reason u8      1 user · 2 too large · 3 busy · 4 timed out · 5 invalid
0x04 CHUNK        index u32 || offset u64 || data (1..65536 bytes)
0x05 FILE_END     index u32
0x06 FILE_RESULT  index u32 || ok u8
0x07 CANCEL       reason u8
0x08 DONE
```

A trusted channel's first message is `0x01 OFFER`, `0x20 RING_STATE` (see *Device ring*), `0x30 TEXT` (see *Text*) or `0x40 LAN_PROBE` (see *Local network boost*). The sender hashes every file before offering it. Accepted files are sent strictly in index order. The receiver enforces, per message:

| Check | On failure |
|---|---|
| Offer has 1..4096 files, paths 1..4096 bytes of valid UTF-8, sizes ≤ 2^46, note ≤ 2000 bytes, no trailing bytes | Protocol error |
| A chunk belongs to the next accepted file, not a skipped one | Protocol error |
| `offset` equals the bytes already written | Protocol error |
| Written bytes never exceed the declared size | Protocol error, partial file deleted |
| At `FILE_END`, written bytes equal the declared size | Protocol error, partial file deleted |
| At `FILE_END`, the streamed BLAKE2b-256 equals the offered hash (constant time) | File discarded, `FILE_RESULT ok = 0`, transfer continues |
| Enough free space for everything accepted, plus 64 MiB | `DECLINE too large` |

The sender reads results on a separate coroutine, so the receiver can cancel mid-file.

**Status:** implemented and tested: intact multi-file transfer including an empty file, subset acceptance, decline, hash mismatch, oversize, skip-ahead, sending a skipped file, malformed messages. A non-zero `resume_offset` is only valid on a file in state `send`; see *Resuming*.

### Resuming

Over Tor a circuit can die in the middle of a large file. Starting over from byte zero each time makes big videos impractical, so an interrupted transfer between paired devices continues where it stopped.

- **Receiver.** If the connection drops or stalls after acceptance, the receiver does not discard its state. It parks it in a `ResumeCache`: the open encrypted staging file, the running BLAKE2b state, the files already saved, and the byte count. The key is `BLAKE2b(sender identity || exact OFFER bytes)`, so only the same authenticated sender with a byte-identical offer (same transfer id, names, sizes, hashes and note) can pick it up. Parked transfers live in memory only, expire after 30 minutes, are capped at 8, and are wiped on lock. A protocol violation or a user cancel never parks; it discards as before.
- **Sender.** The sender keeps the transfer id and the hashes it already computed, and redials with backoff (5, 10, 20, 40, 60 s; 8 attempts). It retries only after the receiver has accepted once, so a declined or never-answered offer is never repeated.
- **On reconnect** the receiver recognises the offer, skips the prompt (the user already accepted it), and answers `ACCEPT` with, per file, `delivered`, `failed`, `send` with the byte offset of the partial file, or `send` from zero. The sender reads and discards up to the offset and continues. The hash covers the whole file, so a file that changed on the sender's disk in between fails verification rather than producing a spliced copy.
- Beam links do not resume: both ends use throwaway identities per attempt, and the link is single-use.

**Status:** implemented and tested with a pipe cut mid-file (`ResumeTest`): the second session starts at the cut, the result is byte-identical, a different sender or a changed manifest starts over, parked state expires, protocol violations never park.

### Text

`0x30 TEXT || length u32 || UTF-8 (1..65536 bytes)`, answered with `0x31 RECEIVED`. Only paired devices can send it. Control characters except newline and tab are stripped. The receiver shows the text in a dialog with *Copy* and *Close*; it is never opened, followed or put on the clipboard on its own. The Android notification says who sent text but never contains it. Android's share sheet sends shared text here too.

**Status:** implemented; codec tests and a real-Tor run (Mac → Phone, receipt confirmed).

## Receiving safely

A paired device is trusted to *reach* you, not to write wherever it wants.

- **File names** are rebuilt segment by segment (`FileNames.sanitizeRelativePath`): `.` and `..` are dropped, `/` and `\` are separators only, `< > : " | ? *` become `_`, C0/C1 controls, DEL, zero-width characters, the BOM and every bidi control (U+202A–202E, U+2066–2069, U+200E/F, U+061C) are removed, so `invoice‮fdp.exe` arrives as `invoicefdp.exe` and is flagged. Leading dots become `_` so nothing arrives hidden. Windows device names (`CON`, `NUL`, `COM1`… with any extension) are prefixed. Names are cut to 200 UTF-8 bytes keeping the extension; depth is capped at 16.
- **Containment.** On commit, every directory and the final file are resolved with `canonicalFile` and must stay under the download folder; a symlink planted inside the folder cannot redirect a write out of it.
- **No overwrite.** Existing names get ` (1)`, ` (2)`…
- **Staging.** Data is written encrypted to `incoming/<uuid>.part` in the app's private directory (mode 0600) under a per-file key that exists only in memory, and only decrypted into the download folder after the hash matches (see *Local storage*). The staging folder is emptied at start-up.
- **Executables are marked, never opened.** Files whose extension can run code (`exe`, `msi`, `ps1`, `apk`, `app`, `dmg`, `pkg`, `sh`, `desktop`, `jar`, macro-enabled Office files, and the same inside `.zip`/`.gz`/…) are tagged in the offer dialog. On macOS every received file gets `com.apple.quarantine` so Gatekeeper checks it; on Windows a `Zone.Identifier` stream with `ZoneId=3` so SmartScreen and Office Protected View apply. Files are stored `rw-r-----` without the execute bit. Beemio never opens a received file by itself.
- **Always asked.** Every offer, from your own devices too, shows who is sending, how many files, the total size and every name, and nothing is written until the user taps *Download*. On Android an offer that arrives while the app is in the background raises a notification that lists the sender, count, size and first names, with *Download* and *Decline* actions. *Download* requires the device to be unlocked (`setAuthenticationRequired`), the lock-screen version shows only "Files received", and each action carries the offer's id so a stale notification can never answer a newer offer. On desktop the window comes to the front.
- **Shared storage on Android.** After verification and decryption the file is handed to MediaStore: images and videos go to `Pictures/Beemio`, which the gallery shows as a *Beemio* album; audio to `Music/Beemio`; everything else to `Download/Beemio`. The private copy is deleted afterwards. On Android 8–9 files stay in the app's external files directory.

**Status:** sanitiser implemented and tested (`FileNamesTest`, 11 cases). Containment, staging and quarantine are implemented in `DiskIncomingStore`. The quarantine marks are not yet verified on real macOS and Windows file systems.

## Device ring

Your own devices form a **ring** and keep each other's list up to date, the way Wault devices keep one vault. Pair the phone with the MacBook once, pair the Linux desktop with the MacBook once, and the phone and the desktop can beam to each other without ever having scanned a code between them. *People* are never part of it.

### State

Every device holds, inside the vault:

```
ring_key  = 32 bytes, generation u64, updatedAt, updatedBy (fingerprint)
previous  = the ring key it replaced, kept for one generation
records   = fingerprint → (public identity, label, platform, onion key, revision, updatedAt, updatedBy, removed)
```

A device writes only its own record (name, platform, onion key) and tombstones for devices it removes. It creates a fresh ring key of its own at setup; when two rings meet, the newer key wins.

### Merge

Records merge last-writer-wins on `(revision, updatedAt, removed, updatedBy)`, the same order as Wault's `MergeEngine`, with one change: **a tombstone is final.** Once any device has seen a record as removed it stays removed, whatever revision arrives later. A stolen device cannot put itself back by bumping its own revision (`aRemovedDeviceCannotResurrectItself`).

Ring keys merge on `(generation, updatedAt, updatedBy)`. If the winning key was written by a device that is now tombstoned, the merging device immediately replaces it with a fresh key one generation higher. A device that was removed cannot leave a key it knows behind (`aKeyPlantedByARemovedDeviceIsReplaced`).

Two devices exchange their whole state; the responder merges and answers with the merged result, the initiator merges that, and both end identical. Any order of exchanges converges.

### Keys between devices that never met

```
psk(A, B) = HKDF(ring_key, salt = lower_fp || higher_fp, "beemio ring psk v1" || generation)
```

Every ring member can derive the same pairwise PSK for any other member, so a device learned through the ring is a normal trusted peer: the handshake still pins its full public identity, dual signatures and all. Devices paired directly keep the PSK from their own pairing.

After a rotation, a device that has not synced yet still holds the previous generation. Responders accept both the current and the previous derived PSK for ring members, and initiators fall back to the previous one, so the new key can always reach the device that is behind (`previousGenerationStillReachesALaggingDevice`).

### Wire

```
0x20 RING_STATE  ring_key (32) || generation u64 || updatedAt u64 || updatedBy (32) || count u32 (1..256)
                 || count × (public identity (1984) || label u16-len || platform u16-len || onion key (32)
                             || revision u64 || updatedAt u64 || updatedBy (32) || removed u8)
```

Fingerprints are recomputed from the public identities on receipt; duplicates, trailing bytes and bad flags are protocol errors.

A trusted channel now carries either a transfer or a ring sync; the first message decides (`0x01` offer or `0x20` ring state). **A ring state is accepted only from a peer that is one of your own devices and a live member of the ring.** A contact that sends `0x20` gets the connection closed and learns nothing, because the ring key would otherwise let it derive keys for all of your devices.

### When it runs

- Straight after pairing *my device*, over the same channel, then with every other member.
- When Tor becomes ready after unlock, and every 15 minutes while unlocked.
- After a local change: rename, removal. *Sync now* in Devices triggers it by hand.

### Removing a device

Removing one of *my devices*:

1. writes a tombstone for it,
2. replaces the ring key with a fresh one, one generation higher,
3. deletes its direct PSK, if any,
4. pushes the new state to every other member.

The removed device can still try the previous-generation PSK, but no responder has a candidate for its identity, so it gets no reply. Its own fingerprint stays tombstoned for good: to bring it back, reset Beemio on it (a new identity) and pair again. Pairing a tombstoned identity is refused with that explanation. A device that learns it was removed drops its own-device peers, starts a new ring of its own and says so in Devices.

Known limit: until a removal has reached every member, a compromised member can still sync with the ones that have not heard of it, and it can tombstone honest devices. That needs a quorum, which a serverless ring of two or three devices cannot provide.

**Status:** implemented. `RingTest` (9 cases) covers three devices learning each other through a mutual device, a trusted handshake on a derived PSK between devices that never met, removal locking the device out at the handshake, final tombstones, replacement of a key planted by a removed device, previous-generation fallback, rename propagation, detecting your own removal, and the codec. Verified on the real Tor network by `torEndToEnd`.

## Beam links

For sending to someone you have not paired with: a one-off link, OnionShare-style, but under Stade Core.

```
link = "BEEMIO:B1:" || base32( onion_key (32) || client_auth_x25519_private (32) || psk (32) || sender_beam_fingerprint (32) || expires u32 )
```

Sender:

1. Picks files and an expiry (10 minutes, 1 hour by default, or 24 hours). The files are hashed first.
2. Generates a clamped X25519 client-authorisation key pair and asks Tor, on a **dedicated control connection**, for a brand-new service:
   `ADD_ONION NEW:ED25519-V3 Flags=DiscardPK,V3Auth Port=7911,127.0.0.1:<inbound port> ClientAuthV3=<public key>`.
   `DiscardPK` means the service's private key never leaves Tor and is never written anywhere. It is not detached, so if Beemio exits or the control connection drops, the service is gone. With v3 client authorisation, Tor will not even decrypt the service descriptor for anyone without the private half, so the address alone is useless.
3. Generates a **throwaway Stade Core identity** for this link only and a random PSK, waits for the descriptor to be uploaded, and shows the link as a QR code and copyable text with a countdown.
4. The service points at the same local listener as the device's normal onion. The PSK hint routes the connection: a beam candidate is offered in **beam** mode with the throwaway identity as responder.
5. The first successful handshake **consumes** the link: the candidate disappears, the files are sent through the normal transfer engine, and then the service is deleted (`DEL_ONION`), the PSK zeroed and the throwaway identity wiped. Expiry, cancel and app lock do the same without sending.

Recipient (*Open link* on the Beam screen, camera scan on Android or paste anywhere):

1. Decodes the link, refuses it if it has expired.
2. `ONION_CLIENT_AUTH_ADD <service> x25519:<private key>` on its own Tor, dials the service, and runs the handshake in beam mode with the PSK, **pinning the sender's throwaway fingerprint** from the link. The recipient also uses a throwaway identity, so neither side learns the other's BEEM ID.
3. Always shows the offer (sender shown as *Beam*, every file name, size and risky marker) before anything is written; the receiving rules are the same as for paired devices.
4. Afterwards `ONION_CLIENT_AUTH_REMOVE`, and the link's keys and the throwaway identity are zeroed.

Control commands are built only from validated values (service IDs `[a-z2-7]{56}`, keys as fixed-length base32/base64), so nothing from a link can inject a second control command.

**Retry.** A link is consumed by a *successful* delivery or by the recipient declining, not by a connection that breaks. If an attempt fails before any file was confirmed saved (the recipient's app died, a circuit dropped), the link goes back to *ready*, the sender sees "the last attempt did not finish", and it can be opened again, at most three attempts and never after expiry. Only one session is served at a time: while a transfer runs the beam's key is not offered to any other connection. Because Tor's `SIGNAL NEWNYM` (used by the dial retry, see *Tor*) also drops client-authorisation keys added over the control port, the recipient re-adds the link's key right after every refresh; without that, the first retry would lose access to the descriptor for good.

Limits: anyone holding the link before it is used can download once, so it must travel over a channel the user trusts. Both devices must be online at the same time; there is no store-and-forward. Requesting files from someone (a reverse link) is not built.

**Status:** implemented. `BeamTest` (4 cases: throwaway identities on both sides, the link pins the beam identity rather than the device identity, files flow from the service to whoever opened the link, clamped client-auth key in the link) and `TorControlClientTest` (2 cases against a fake control port: exact `ADD_ONION` / `ONION_CLIENT_AUTH_ADD` / `ONION_CLIENT_AUTH_REMOVE` lines, and injected commands refused before sending). Verified on the real Tor network by `torEndToEnd` (see *Real Tor test*).

## Tor

Ported from Wault: the Tor Expert Bundle ships inside the app for every desktop platform and Android ABI, each archive checked against a SHA-256 pinned in `gradle.properties` (Tor 15.0.23); obfs4 bridges are supported; the onion service key persists so the address stays stable for paired peers. Tor starts only after the first unlock. Inbound connections arrive on a local port that is only reachable through the onion service. Onion virtual port: `7911`.

Changes from Wault:

- **Tor only.** The LAN transport, multicast discovery and the `EncryptedLinkConnection` plaintext fallback were removed. Beemio never opens a listening socket on the local network.
- The TCP frame cap dropped from 8 MiB to 2 MiB.
- The onion service key is no longer a plaintext `tor/onion.key`; `EmbeddedTorManager` reads and writes it through `OnionKeyStore`, which Beemio backs with the vault.
- `TorTransport.stop()` also shuts the embedded Tor process down. In Wault it only closed the local listener, so the onion service stayed published; for a duress wipe that is not acceptable.

Dialling an onion address uses a 4-minute budget instead of three fixed attempts: each attempt waits up to 45 seconds, the delay between attempts grows to 10 seconds, and after the first failure (and every third one after that) Beemio sends `SIGNAL NEWNYM`, which makes Tor drop its cached onion descriptors and circuits. This matters when the other device restarted: its address stays the same, but the old descriptor still names introduction points that died with the previous Tor process. If the budget runs out the user sees "the other device could not be reached; make sure Beemio is open and unlocked there".

**Nothing piles up after a failure.** A responder that never finishes its handshake is closed after 20 seconds (the hello wait was 60). At most 8 inbound handshakes run at once and at most 60 are accepted per minute (`InboundAcceptLimiter`, the same shape as Stade's); excess connections are closed before any key material is touched. Outbound, there is one dial per address at a time and four in total; a second dial to the same device waits for the first and then reuses its warm circuit. Pairing, opening a beam link and waiting for a pairing code each run as a single job that a new request replaces and locking cancels, so pressing *Connect* repeatedly does not start parallel four-minute dials. Every failed handshake closes its socket, and every beam service, client-authorisation key and staged file is released on every exit path.

On Android a `dataSync` foreground service with a silent notification runs while Beemio is unlocked, so the system does not freeze the process and its Tor while the app is in the background. It stops when the app locks (a locked app refuses every connection anyway) and on Android 15's six-hour `dataSync` limit.

**Status:** desktop verified on the real Tor network (`torEndToEnd`); Android APK packages Tor and lyrebird for all four ABIs but has not run on a phone yet.

## Local network boost

Off by default, in *Settings → Network*. Tor is the only path unless both devices turn this on.

1. The sender dials over Tor as usual and, if its own switch is on, sends `0x40 LAN_PROBE` inside the secure channel.
2. A receiver with the switch off answers `0x42 LAN_NONE`. With it on, it opens a TCP listener on a random port and answers `0x41 LAN_OFFER || port u16 || count u8 || count × (len u8 || address)` with up to 8 of its private addresses (IPv4 site-local, IPv6 ULA `fc00::/7`).
3. The sender drops every address that is not private, so a paired device cannot steer it into revealing its IP to a public host. It tries each one for 2.5 s and runs the full Trusted handshake over it, with the same PSK and pinned identity as over Tor. On success it sends `0x43 LAN_USED` over Tor, closes the Tor channel and continues on the LAN channel; otherwise it sends its real first message over Tor.
4. The receiver accepts at most 4 connections within 15 s, offers only that peer's PSK candidates, and closes the listener in every case.

What this gives away: the receiver's private LAN addresses, only to a device it has already paired with, and only inside the encrypted channel. There is no broadcast, multicast or mDNS, so other devices on the network learn nothing until a transfer actually runs; then they can see two local IPs exchanging encrypted traffic. Activity rows show "Over the local network".

**Status:** implemented; codec tests (`LanLinkTest`) and a real run: 20 MB between two instances in under a second after the Tor handshake.

## Vault and PIN

Everything secret that Beemio keeps (the identity keys, every paired peer with its PSK, the onion service key) lives in one sealed file. Opening it needs two things at once: a **device secret** held by the platform's secure storage, and the **PIN**.

```
device_secret = 32 random bytes in secure storage (see table)
stretched     = Argon2id(PIN, salt, params)                         32 bytes
wrap_key      = HKDF(device_secret || stretched, salt, "beemio vault wrap v1")
vault.meta    = { device store kind, Argon2id params + salt, AEAD(wrap_key, DEK, aad "beemio-dek-v1"), duress tag, lockout state }
vault.bin     = AEAD(DEK, state, aad "beemio-state-v1")          identity, label, peers + PSKs, onion key
```

| Platform | Device secret held by | Fallback |
|---|---|---|
| Android | Android Keystore AES-256-GCM key (StrongBox when the phone has it), non-exportable; it encrypts the device secret | file |
| macOS | login Keychain generic password, written through `security -i` on stdin so the secret never appears in a process list | file |
| Windows | DPAPI (`CryptProtectData`, bound to the Windows user) | file |
| Linux | Secret Service through `secret-tool` (GNOME Keyring, KWallet) | file |

The store that worked at setup is recorded in `vault.meta` and shown in Settings → Security → *Key protection*. If no secure storage works, the secret goes to a 0600 file and Settings says so in amber.

What this buys:

- **A copied disk, a backup, a stolen laptop with the disk removed** does not contain the device secret in usable form, so the PIN cannot be brute-forced offline. On Android with StrongBox or a TEE the secret never leaves the hardware at all.
- **Someone with the device secret but not the PIN** (malware reading the Keychain as the user) still has to get through Argon2id: 64 MiB, t = 3, p = 4 on desktop; Stade's 19 MiB, t = 2, p = 1 on Android.
- **No verifier.** A wrong PIN is detected only because the AEAD on the wrapped DEK fails; there is no PIN hash to attack separately.

PIN rules: 6–16 digits; all-same digits and straight ascending or descending runs are refused.

**Lockout** uses Stade's schedule and is counted on every PIN check, including *change PIN* and *set duress PIN*, so an unlocked, unattended app cannot be used to guess the PIN either: after failure 3: 5 s, 4: 15 s, 5: 30 s, 6: 1 min, 7: 5 min, 8: 15 min, 9: 1 h, 10+: 24 h. The counter lives in `vault.meta`; someone who can write that file can roll it back. Offline guessing is still blocked by the device secret, so this only matters for an attacker who already runs code as the user on the device.

**Duress PIN.** Optional, must differ from the PIN. It is stored only as `HKDF(device_secret || Argon2id(duress, own salt), "beemio duress v1")` and is checked before the real PIN on every unlock. A match deletes the device secret from secure storage, overwrites and deletes `vault.meta` and `vault.bin`, stops Tor, deletes the Tor data and staging folders, and returns to the first-run screen as if Beemio had just been installed.

**Locking** zeroes the DEK, the identity private keys and every PSK in memory, drops live pairing codes and the file selection, and declines any open prompt. Tor stays up so the onion address stays published, but every inbound connection is closed before the handshake, exactly as for an unknown PSK. Transfers already running finish, because they hold only their own session keys. Auto-lock starts when the app goes to the background (Android `onStop`, desktop window deactivated or minimised): immediately, 1, 5 (default), 15 or 60 minutes, or never. The lock screen can use a **scrambled keypad** (Stade's option) and accepts typed digits on desktop.

### Biometric unlock

Biometric unlock is a second slot for the same DEK, not a stored PIN:

```
bio_secret  = 32 random bytes, encrypted by an Android Keystore AES-256-GCM key created with
              setUserAuthenticationRequired(true) and setInvalidatedByBiometricEnrollment(true);
              the key only decrypts inside a BiometricPrompt (BIOMETRIC_STRONG) CryptoObject
bio_key     = HKDF(device_secret || bio_secret, bio_salt, "beemio vault bio v1")
vault.meta  += { bio_salt, AEAD(bio_key, DEK, aad "beemio-dek-bio-v1") }
```

- The PIN is never stored anywhere, so changing the PIN does not break biometric unlock and biometric unlock never reveals the PIN.
- Both secrets are needed: a copied disk lacks both, and a stolen Keystore blob is useless without the device secret and a live biometric match on that phone.
- Enrolling a new fingerprint or face invalidates the Keystore key. Beemio notices, removes the slot and asks for the PIN.
- **The PIN is still required** every 72 hours (`lastPinUnlockMillis` is updated only by a PIN unlock) and while a PIN lockout is running.
- The duress PIN only works when typed. Someone who can force a finger onto the sensor gets in, which is why the 72-hour rule exists and why biometric unlock is off by default.
- Wiping (reset or duress) deletes the Keystore key, the sealed secret and the slot.

On desktop the switch is shown but disabled. A Touch ID or Windows Hello prompt that only answers yes or no would let any process running as the user skip it and use the device secret directly, bypassing the PIN's Argon2id. Doing it properly needs a key that only biometrics release: a Secure Enclave key with `.biometryCurrentSet` (which needs a signed macOS build with Keychain entitlements, on hold with Stade Development's Apple account) or a Windows Hello `KeyCredentialManager` key. Linux has no equivalent standard.

**Status:** vault slot implemented and tested (`AppVaultTest`, 7 more cases: unlock without the PIN, both secrets required with no lockout counting, the 72-hour rule, blocked during lockout, survives a PIN change, removed on disable and wipe, cannot be enabled while locked). Android `BiometricPrompt` code is ported from Wault and compiles into the APK but has not run on a phone in this repository.

If the device secret is gone (Keychain entry deleted, data copied to another machine) or `vault.bin` fails authentication, the lock screen says which one and offers a confirmed reset. It never retries with weaker settings.

**Status:** implemented. `AppVaultTest` (11 cases) covers round trip, no plaintext on disk, device secret required, the full lockout schedule across restarts, duress wipe, PIN change, duress/PIN clash, tampering, fallback store and PIN rules. Verified on macOS with the real Keychain: setup, wrong PIN, correct PIN after restart. Android Keystore, DPAPI and Secret Service compile but have not run on a device yet.

## Real Tor test

`./gradlew :composeApp:torEndToEnd` starts four complete Beemio instances in one JVM, each with its own data directory, vault (file device key, small Argon2id parameters) and its own embedded Tor process, and drives them through the production `BeemService`:

1. all four bootstrap Tor and publish their onion services;
2. *Phone* and *Desktop* each pair with *Mac* as own devices, and the six-digit codes must match on both screens;
3. the ring introduces *Phone* and *Desktop* to each other;
4. *Mac* sends 3 MiB to *Phone* (direct PSK) and *Phone* sends 1.5 MB to *Desktop* (ring-derived PSK, the two never paired); both copies must be byte-identical;
5. *Mac* creates a beam link and *Stranger* (unpaired) opens it, sees the offer under a throwaway BEEM ID, accepts it and gets an identical file; the onion service is closed afterwards and opening the same link again fails;
6. *Mac* removes *Desktop*; *Phone* drops it after the ring sync, and *Desktop* can no longer get a handshake reply from *Phone*;
7. *Mac* locks; its vault files contain no plaintext peer labels and there is no `tor/onion.key`.

`-Pe2e=beam` runs only the beam step with progress output.

`-Pe2e=extras` covers the newer paths on two instances: fetching `github.com` through Tor with remote DNS and certificate checks, the update-host allow-list, an update check, text, and a 20 MB local-network transfer. Passed on 2026-11-29 in 50 s.

Result on 2026-11-27 (Tor 15.0.23, macOS, M-series): all checks passed. Tor ready in 9–23 s per instance; each pairing 5–6 s; ring introduction under 1 s; 3 MiB in about 10 s; beam service published in about 5 s, opened by the stranger in about 28 s, delivered in about 30 s.

An earlier run stalled at the beam step: the offer arrived, the acceptance never reached the sender, and both sides only gave up when the 5-minute decision timeout ran out. It did not reproduce, and the beam-only run completes in 10 s, so the most likely cause is a rendezvous circuit that died mid-transfer. That points to a real gap: the transfer engine has no idle timeout, so a dead circuit costs up to five minutes before the user sees a failure. Fixed since: transfers now fail after 90 seconds without progress in either direction (`IDLE_TIMEOUT_MS`) instead of waiting out the 5-minute decision timeout. 

## Local storage

| File | Content | Protection |
|---|---|---|
| `vault.meta` | store kind, KDF parameters, wrapped DEK, duress tag, lockout counter | no secrets in clear; 0600 |
| `vault.bin` | identity secret keys, device label, peers with PSKs, onion service key | ChaCha20-Poly1305 under the DEK; 0600, atomic replace |
| `settings.properties` | theme, language, prompt preference, auto-lock, keypad, bridges | ordinary file, nothing secret |
| `incoming/*.part` | partial downloads | each chunk ChaCha20-Poly1305 under a per-file key that exists only in memory; 0600; emptied at start |
| Tor data directory | Tor's consensus cache and state | no keys: the onion key comes from the vault through `OnionKeyStore` |
| Activity list | — | memory only, gone when the app closes |

Staged chunks are decrypted and authenticated again on commit into a hidden temporary file next to the destination, `fsync`ed and renamed into place. A transfer that fails, is cancelled or does not match its hash never touches the disk in readable form. Earlier development builds wrote `identity.json` and `tor/onion.key` in clear; both are overwritten and deleted at start-up if found.

## Platform hardening

- **Android:** `FLAG_SECURE` on the activity (no screenshots, no recent-apps thumbnail), `allowBackup=false` and data-extraction rules excluding everything, no cleartext traffic, received files in the app's external files directory. Release builds are minified and signed the same way as Stade.
- **Desktop:** app data under the platform's per-user data directory with owner-only permissions; `BEEMIO_DIR` overrides it, which is how two instances run side by side on one machine for testing.
- **Releases:** signed like Stade and Wault; Tor binaries hash-pinned at build time.

## What Beemio deliberately doesn't do

- **No LAN discovery.** The local-network boost never broadcasts; addresses are only exchanged inside an already-authenticated channel.
- **No relay, no cloud fallback.** If both devices cannot be online over Tor at the same time, the transfer waits. A store-and-forward relay would change the threat model and is not a feature.
- **No accounts, no directory, no contact discovery.**
- **No previews of incoming files** before they are accepted and verified, and no auto-open afterwards.
- **No analytics, telemetry or crash reporting.**
- **No persistent history.** The activity list lives in memory.
- **No code comments.** Rationale lives in this file.

## Sharing into Beemio

- **Android:** Beemio is a target for `SEND` and `SEND_MULTIPLE` of any type, so it appears in *Share* from the gallery and file managers. Files land in the selection, text lands in the text box, and the app opens on *Send*. If the vault is locked, shared files wait in memory and are added after unlock.
- **Desktop:** files passed on the command line, through macOS *Open With* (registered as an alternate handler for every type), or dropped on the window are added the same way. A second launch does not start a second Tor: it finds the running instance through a lock file in the data directory and hands the paths over a loopback socket (base64 paths, at most 4 clients, 5 s read timeout, 256 KiB), then exits.

## Updates and releases

- **Signed manifest.** Each release carries `beemio-release.txt` (format version, app version, and for each asset its name, size and BLAKE2b-256) and `beemio-release.sig`: an Ed25519 signature followed by an ML-DSA-65 signature over `"Beemio release manifest v1\0" || manifest`. Both public keys are compiled in (`update/ReleaseKeys.kt`) and **both** signatures must verify. Asset names are restricted to `[A-Za-z0-9._+-]`, sizes to 800 MB, and hashes to lowercase hex.
- **Over Tor only.** The checker speaks HTTPS through Tor's SOCKS port with the host name resolved by Tor (no local DNS), full certificate and host-name verification, TLS 1.2/1.3, and an allow-list of `github.com` and `githubusercontent.com` that also applies to redirects. It does not use the platform HTTP stack, because that can resolve names locally.
- **Flow.** *Settings → About → Updates* has a manual check and an automatic check (off by default, at most once a day after Tor is ready). The download is streamed into the app directory, and its size and BLAKE2b must match the signed manifest before anything is opened. Then the platform installer opens it: `.dmg` with `open`, `.exe` directly, `.deb`/`.rpm` with `xdg-open`, `.apk` through the package installer (`REQUEST_INSTALL_PACKAGES`, `FileProvider`). Android additionally refuses an APK not signed with the same key. A failed signature check is shown as such and the file is deleted.
- **Google Play build.** `./gradlew :composeApp:bundleRelease -Pbeemio.playStore=true` builds the bundle for Google Play. Google Play updates that copy, so the build has no *Updates* section, never contacts the release page, and its manifest carries neither `REQUEST_INSTALL_PACKAGES` nor the `FileProvider`. Every other build keeps the in-app updater.
- **Release key.** Generated with `./gradlew :composeApp:releaseTool -PreleaseArgs="keygen <private key file> <ReleaseKeys.kt>"`; it refuses to overwrite an existing key. The private key is the `BEEMIO_RELEASE_KEY` secret. Losing it means installed copies can no longer verify updates.
- **CI.** `tests.yml` runs the desktop tests on every push. `release.yml` runs on a `v*.*.*` tag:
  - checks the tag against `APP_VERSION`;
  - builds `.deb`, `.rpm`, `.exe` and `.dmg` on their own runners (the `.dmg` is signed and notarized if the `MAC_*` secrets exist);
  - builds the release APK, refusing to build without the `ANDROID_KEYSTORE` secrets;
  - signs and verifies the manifest over all assets;
  - publishes the GitHub release.
- **Secrets.**
  - Required: `BEEMIO_RELEASE_KEY`, `ANDROID_KEYSTORE` (base64 `.jks`), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.
  - Optional (macOS signing): `MAC_CERT_P12` (base64), `MAC_CERT_PASSWORD`, `MAC_SIGNING_IDENTITY`, `MAC_NOTARY_APPLE_ID`, `MAC_NOTARY_PASSWORD`, `MAC_NOTARY_TEAM_ID`.
  - Windows builds are not Authenticode-signed.

**Status:** manifest, dual signature, parser and version logic covered by `ReleaseTest`. HTTPS over Tor checked against `github.com` in the real-Tor run. The end-to-end update flow can only be exercised after the first signed release exists in `StadeDevelopment/beemio`.

## Fuzzing

`ParserFuzzTest` feeds every parser a fixed-seed mix of random bytes and mutations of valid messages: bit flips, truncation, insertion, `0x00`/`0x7F`/`0x80`/`0xFF` bytes, saturated length fields and duplicated bytes, 4000 inputs each. Covered: transfer messages, text, ring state, public identities, pairing invites and beam links (character-level mutations), LAN offers, release manifests, and the handshake responder fed garbage frames up to 5 KB. The rule is that a parser either returns or throws `ProtocolException`, and the responder never completes a handshake or hangs. The first run passed. Reviewing the parsers for it found one gap: `ByteReader.text()` threw a `CharacterCodingException` on invalid UTF-8 instead of `ProtocolException`. It now throws `ProtocolException` and has its own test.

## Brand

The mark is a heraldic shield on the same 100 × 100 grid as the Stade and Wault shields, opened at the apex by a vertical beam that ends in a 45° downward chevron: a beam that drops. One flat colour, meaning carried only by negative space. Sources live in `assets/logo/` (master SVG, positive and inverse, app tile, Android adaptive and notification vectors, Windows `.ico`, macOS 1024 px). In code it is `BeemioMark` in `BrandMarks.kt`, next to `StadeMark`.

Where it is used: Android adaptive launcher icon with a themed (monochrome) layer on Android 13+, the notification small icon, the desktop window icon, the packaged `.ico` / `.icns` / `.png`, the lock screen, onboarding and the About page.

## Workspace layout

```
composeApp/src/commonMain/.../core       identity, BEEM ID, handshake, session cipher, secure channel, pairing, invites, onion codec
composeApp/src/commonMain/.../transfer   wire format, transfer engine, file-name sanitiser
composeApp/src/commonMain/.../ui         Compose UI (screens, components, theme, strings EN/TR), BeemController contract
composeApp/src/jvmCommonMain/.../crypto  BouncyCastle implementation of Stade Core
composeApp/src/commonMain/.../security   PIN rules and lockout schedule
composeApp/src/jvmCommonMain/.../security AppVault, device key stores (file fallback)
composeApp/src/jvmCommonMain/.../service BeemService (runtime), DiskIncomingStore, vault state codec
composeApp/src/jvmCommonMain/.../transport  Tor transport and embedded Tor manager (from Wault)
composeApp/src/desktopMain               desktop entry point, file dialog, drag and drop, Tor binary loader, Keychain / DPAPI / Secret Service
composeApp/src/androidMain               activity, application, SAF picker, CameraX QR scanner, Tor loader, Android Keystore
composeApp/src/desktopTest               JVM test suite
```

## Building

JDK 17+ (Android Studio's bundled JBR works). For Android, `local.properties` must point at the SDK.

```bash
./gradlew :composeApp:desktopTest -x downloadTorBinaries          # tests, no Tor download
./gradlew :composeApp:run                                          # desktop app (downloads Tor once, ~400 MB)
./gradlew :composeApp:assembleDebug                                # Android APK
./gradlew :composeApp:packageDistributionForCurrentOS              # .dmg / .exe / .deb / .rpm
BEEMIO_DIR=/tmp/beem-b ./gradlew :composeApp:run                 # a second, independent desktop instance
```
