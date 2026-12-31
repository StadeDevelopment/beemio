import Foundation
import StadeCrypto

public struct NodePolicy: Sendable {
    public var sendAttempts = 8
    public var retryDelay: @Sendable (Int) -> Duration = { .seconds(min(60, 5 << min($0 - 1, 4))) }
    public var question = Duration.seconds(300)
    public var openingMessage = Duration.seconds(300)
    public var inboundLimit = 8
    public var inboundPerMinute = 60
    public var ringInterval = Duration.seconds(900)
    public var textReply = Duration.seconds(60)
    public var beamAttempts = 3
    public var beamExpiryCheck = Duration.seconds(1)
    public var saveRetry = Duration.seconds(2)
    public var lanReply = Duration.seconds(30)
    public var lanConnect = Duration.milliseconds(2500)
    public var lanWindow = Duration.seconds(15)
    public var lanAttempts = 4

    public init() {}
}

public actor BeemioNode {
    struct Session {
        var state: LocalState
        var ring: DeviceRing
        let journal: ResumeJournal
        var invites = [String: PairingInvite]()
    }

    let storage: NodeStorage
    private let vault: DeviceVault
    let transport: any BeemioTransport
    private let platform: String
    private let localNetwork: any LocalNetwork
    let policy: NodePolicy
    private let clock: @Sendable () -> Int64

    var session: Session?
    var snapshot = NodeSnapshot()
    private var observers = [UUID: AsyncStream<NodeSnapshot>.Continuation]()
    var tasks = [UUID: Task<Void, Never>]()
    private var connections = [UUID: any Connection]()
    private var inbound = Set<UUID>()
    private var recentInbound = [Int64]()
    private var listener: Task<Void, Never>?
    private var stateFollower: Task<Void, Never>?
    private var ringLoop: Task<Void, Never>?
    private var pairing: Task<Void, Never>?
    private var pairingAnswer: Question<Bool>?
    private var offerAnswer: Question<Bool>?
    private var rows = [String: UUID]()
    private var rowTasks = [UUID: UUID]()
    private let promptGate = SerialGate()
    private var locking: Task<Void, Never>?
    private var saveRetry: Task<Void, Never>?
    private var isSyncing = false
    private var isSyncWanted = false
    private var usesLocalNetwork = false
    private var savingFolder: URL?
    var beam: ActiveBeam?
    var beamOpening: UUID?

    public init(
        root: URL,
        deviceKeys: any DeviceKeyStore,
        transport: any BeemioTransport = UnavailableTransport(),
        platform: String = "ios",
        localNetwork: any LocalNetwork = WifiNetwork(),
        policy: NodePolicy = NodePolicy(),
        clock: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) throws {
        storage = try NodeStorage(root: root)
        vault = DeviceVault(directory: storage.vault, deviceKeys: deviceKeys, clock: clock)
        self.transport = transport
        self.platform = platform
        self.localNetwork = localNetwork
        self.policy = policy
        self.clock = clock
        snapshot.transport = transport.availability
    }

    public var presence: VaultPresence { vault.presence }
    public var lockoutUntil: Int64 { vault.lockoutUntil }
    public var isUnlocked: Bool { session != nil }
    public var current: NodeSnapshot { snapshot }
    public var hasBiometric: Bool { vault.hasBiometric }

    public func updates() -> AsyncStream<NodeSnapshot> {
        let id = UUID()
        let (stream, continuation) = AsyncStream.makeStream(of: NodeSnapshot.self, bufferingPolicy: .bufferingNewest(1))
        observers[id] = continuation
        continuation.onTermination = { [weak self] _ in Task { await self?.removeObserver(id) } }
        continuation.yield(snapshot)
        return stream
    }

    public func create(label: String, pin: String) async throws {
        let cleaned = Self.cleanLabel(label)
        try vault.setUp(pin: pin)
        do {
            let state = LocalState(
                identity: try .generate(), label: cleaned, onion: try .generate(), peers: [], ring: nil, outgoing: []
            )
            try await begin(state)
            try persist()
        } catch {
            await lock()
            vault.wipe()
            throw error
        }
    }

    public func unlock(pin: String) async throws -> UnlockResult {
        guard session == nil else { return .success }
        return await afterUnlock { try vault.unlock(pin: pin) }
    }

    public func unlock(biometricSecret: SecretBytes) async throws -> UnlockResult {
        guard session == nil else { return .success }
        return await afterUnlock { try vault.unlock(biometricSecret: biometricSecret) }
    }

    public func lock() async {
        if let locking { return await locking.value }
        let closing = Task {
            await close()
            locking = nil
        }
        locking = closing
        await closing.value
    }

    public func suspend() async {
        guard session != nil else { return }
        await transport.suspend()
    }

    public func resume() async {
        guard session != nil else { return }
        await transport.resume()
    }

    private func close() async {
        await session?.journal.beginSuspension()
        vault.lock()
        session = nil
        pairingAnswer?.answer(false)
        offerAnswer?.answer(false)
        listener?.cancel()
        listener = nil
        stateFollower?.cancel()
        stateFollower = nil
        ringLoop?.cancel()
        ringLoop = nil
        saveRetry?.cancel()
        saveRetry = nil
        await transport.stop()
        for connection in connections.values { await connection.close() }
        let running = Array(tasks.values) + [pairing].compactMap { $0 }
        for task in running { task.cancel() }
        for task in running { await task.value }
        tasks.removeAll()
        pairing = nil
        await closeBeam(.cancelled)
        beamOpening = nil
        rows.removeAll()
        rowTasks.removeAll()
        inbound.removeAll()
        snapshot = NodeSnapshot()
        snapshot.transport = transport.availability
        publish()
    }

    public func wipe() async {
        vault.wipe()
        await lock()
        storage.eraseEverything()
    }

    public func changePin(current: String, new: String) throws -> PinProblem? {
        try requireSession()
        return try vault.changePin(current: current, new: new)
    }

    public func setDuressPin(current: String, duress: String) throws -> PinProblem? {
        try requireSession()
        let problem = try vault.setDuressPin(current: current, duress: duress)
        publishSession()
        return problem
    }

    public func clearDuressPin() throws {
        try requireSession()
        try vault.clearDuressPin()
        publishSession()
    }

    public func enableBiometric(secret: SecretBytes) throws {
        try requireSession()
        try vault.enableBiometric(secret: secret)
        publishSession()
    }

    public func disableBiometric() throws {
        try vault.disableBiometric()
        publishSession()
    }

    public func rename(_ label: String) throws {
        try saveChange {
            session!.state.label = Self.cleanLabel(label)
            updateOwnRecord()
        }
    }

    public func remove(device id: Data) throws {
        try requireSession()
        let wasOwn = allPeers().first { $0.identity.fingerprint == id }?.kind == .ownDevice
        let removed = session!.state.peers.filter { $0.identity.fingerprint == id }
        try saveChange {
            session!.state.peers.removeAll { $0.identity.fingerprint == id }
            if wasOwn { try session!.ring.remove(id, now: seconds) }
        }
        removed.forEach { $0.psk.erase() }
        if wasOwn { startRingLoop() }
    }

    public func createInvite(_ kind: PairKind) throws -> InviteSummary {
        try requireSession()
        let now = seconds
        if let live = session!.invites.values.first(where: { $0.kind == kind && !$0.isExpired(at: now + 60) }) {
            return try show(live)
        }
        let invite = PairingInvite(
            kind: kind,
            fingerprint: session!.state.identity.publicIdentity.fingerprint,
            psk: try BeemioCrypto.randomKey(),
            onionKey: session!.state.onion.publicKey,
            expiresAt: UInt32(clamping: now) + PairingInvite.lifetime
        )
        dropInvite()
        session!.invites[UUID().uuidString] = invite
        return try show(invite)
    }

    public func dropInvite() {
        session?.invites.values.forEach { $0.psk.erase() }
        session?.invites.removeAll()
        snapshot.invite = nil
        publish()
    }

    public func pair(code: String) throws {
        try requireSession()
        guard pairing == nil else { return }
        if let problem = problem(with: code) {
            snapshot.pairing = .failed(problem)
            publish()
            return
        }
        guard let invite = PairingInvite(decoding: code) else { return }
        snapshot.pairing = .connecting
        publish()
        pairing = Task {
            await self.dialForPairing(invite)
            self.pairing = nil
        }
    }

    public func answerPairing(matches: Bool) {
        pairingAnswer?.answer(matches)
    }

    public func cancelPairing() {
        pairingAnswer?.answer(false)
        pairing?.cancel()
    }

    public func clearPairingStatus() {
        snapshot.pairing = nil
        publish()
    }

    public func importFile(_ source: URL, named name: String) async throws -> OutboxItem {
        try requireSession()
        let item = try await Task.detached { [storage] in try storage.importFile(source, named: name) }.value
        guard session != nil else {
            discard([item])
            throw VaultFailure.locked
        }
        return item
    }

    public func discard(_ items: [OutboxItem]) {
        storage.discard(outbox: items.map(\.storedName))
    }

    @discardableResult
    public func send(_ items: [OutboxItem], to device: Data) throws -> UUID {
        try requireSession()
        guard transport.availability == .ready else { throw TransportFailure.notIncluded }
        guard !items.isEmpty, let peer = allPeers().first(where: { $0.identity.fingerprint == device }) else {
            throw TransportFailure.unreachable
        }
        let id = UUID()
        snapshot.transfers.insert(TransferSummary(
            id: id, direction: .outgoing, peerLabel: peer.label, firstName: items[0].path, fileCount: items.count,
            totalBytes: items.reduce(0) { $0 + $1.size }, status: .preparing
        ), at: 0)
        publish()
        tasks[id] = Task {
            await self.prepareAndSend(id, items, device)
            self.tasks[id] = nil
        }
        return id
    }

    public func answerOffer(accept: Bool) {
        offerAnswer?.answer(accept)
    }

    public func cancel(transfer id: UUID) async {
        if beam?.transfer == id { return await cancelBeam() }
        if snapshot.offerQuestion?.transfer == id { offerAnswer?.answer(false) }
        if let task = tasks[rowTasks[id] ?? id] {
            task.cancel()
        } else if let key = rows.first(where: { $0.value == id })?.key {
            finish(key, .cancelled)
            Task { [journal = session?.journal] in
                await journal?.refuse(key)
                await journal?.discard(key)
            }
        }
    }

    public func clearFinishedTransfers() {
        snapshot.transfers.removeAll { !$0.status.isActive }
        publish()
    }

    public func receivedFiles() -> [ReceivedFile] {
        storage.receivedFiles()
    }

    public func delete(_ file: ReceivedFile) throws {
        try requireSession()
        try FileManager.default.removeItem(at: file.url)
    }

    public func syncDevices() async {
        isSyncWanted = true
        guard !isSyncing else { return }
        isSyncing = true
        defer { isSyncing = false }
        while isSyncWanted {
            isSyncWanted = false
            await exchangeRingWithOwnDevices()
        }
    }

    private func exchangeRingWithOwnDevices() async {
        let own = allPeers().filter { $0.kind == .ownDevice }
        var isAnySynced = false
        for peer in own where (try? await exchangeRing(with: peer)) != nil { isAnySynced = true }
        guard isAnySynced, session != nil else { return }
        markSynced()
        publish()
    }

    private func markSynced() {
        snapshot.syncedAt = Date(timeIntervalSince1970: TimeInterval(seconds))
    }

    public func setLocalNetwork(enabled: Bool) {
        usesLocalNetwork = enabled
    }

    public func setSavingFolder(_ folder: URL?) {
        savingFolder = folder
    }

    var seconds: Int64 { clock() / 1000 }

    private static func cleanLabel(_ label: String) -> String {
        DeviceLabel.outgoing(DeviceLabel.incoming(Data(label.utf8)))
    }

    func requireSession() throws {
        guard session != nil else { throw VaultFailure.locked }
    }

    private func removeObserver(_ id: UUID) {
        observers[id] = nil
    }

    func publish() {
        for observer in observers.values { observer.yield(snapshot) }
    }

    private func afterUnlock(_ attempt: () throws -> UnlockResult) async -> UnlockResult {
        let result: UnlockResult
        do {
            result = try attempt()
        } catch {
            vault.lock()
            return error is VaultFailure ? .damaged : .storageUnavailable
        }
        if result == .wiped { storage.eraseEverything() }
        guard result == .success else { return result }
        do {
            guard let plain = try vault.readState() else { throw VaultFailure.damaged }
            try await begin(try LocalState.decode(plain, wrappingKey: vault.derivedKey(Self.identityInfo)))
            return .success
        } catch {
            vault.lock()
            session = nil
            return error is CocoaError ? .storageUnavailable : .damaged
        }
    }

    private static let identityInfo = "beemio opaque identity wrap v2"

    private func begin(_ state: LocalState) async throws {
        let ring = try DeviceRing(
            selfIdentity: state.identity.publicIdentity, saved: state.ring, label: state.label, platform: platform,
            onionKey: state.onion.publicKey, now: seconds
        )
        let journal = ResumeJournal(directory: storage.staging, key: try vault.derivedKey("beemio ios resume journal v1"), clock: clock)
        session = Session(state: state, ring: ring, journal: journal)
        storage.keepOnly(outbox: Set(state.outgoing.flatMap(\.items).map(\.storedName)))
        snapshot = NodeSnapshot()
        snapshot.transport = transport.availability
        publishSession()
        guard transport.availability == .ready else { return }
        await followTransport()
        guard session != nil, let stream = try? await transport.listen(as: state.onion) else { return }
        guard session != nil else { return await transport.stop() }
        listener = Task { [weak self] in
            for await connection in stream { await self?.accept(connection) }
        }
        startRingLoop()
        state.outgoing.forEach(resumeSending)
    }

    private func followTransport() async {
        let states = await transport.states()
        guard session != nil else { return }
        stateFollower?.cancel()
        stateFollower = Task { [weak self] in
            for await state in states {
                guard !Task.isCancelled else { return }
                await self?.show(state)
            }
        }
    }

    private func show(_ state: TransportState) {
        guard session != nil, snapshot.connection != state else { return }
        snapshot.connection = state
        publish()
    }

    private func startRingLoop() {
        guard transport.availability == .ready else { return }
        ringLoop?.cancel()
        ringLoop = Task { [weak self, interval = policy.ringInterval] in
            while !Task.isCancelled {
                await self?.syncDevices()
                guard (try? await Task.sleep(for: interval)) != nil else { return }
            }
        }
    }

    private func saveChange(_ change: () throws -> Void) throws {
        try requireSession()
        let state = session!.state
        let ring = session!.ring
        do {
            try change()
            try persist()
        } catch {
            session!.state = state
            session!.ring = ring
            throw error
        }
    }

    private func persist() throws {
        guard session != nil else { return }
        session!.state.ring = session!.ring.state
        try vault.writeState(session!.state.encoded(wrappingKey: vault.derivedKey(Self.identityInfo)))
        saveRetry?.cancel()
        saveRetry = nil
        snapshot.hasUnsavedChanges = false
        publishSession()
    }

    private func saveOrRetry() {
        do {
            try persist()
        } catch {
            guard session != nil else { return }
            snapshot.hasUnsavedChanges = true
            publishSession()
            saveRetry?.cancel()
            saveRetry = Task { [weak self, delay = policy.saveRetry] in
                guard (try? await Task.sleep(for: delay)) != nil else { return }
                await self?.saveOrRetry()
            }
        }
    }

    private func publishSession() {
        guard let session else { return }
        let identity = session.state.identity.publicIdentity
        let direct = Set(session.state.peers.map(\.identity.fingerprint))
        snapshot.beemId = identity.beemId
        snapshot.fingerprint = identity.fingerprint
        snapshot.label = session.state.label
        snapshot.hasDuressPin = vault.hasDuressPin
        snapshot.hasBiometric = vault.hasBiometric
        snapshot.devices = allPeers().map { peer in
            DeviceSummary(
                id: peer.identity.fingerprint, beemId: peer.identity.beemId, label: peer.label, platform: peer.platform, kind: peer.kind,
                isDirect: direct.contains(peer.identity.fingerprint), pairedAt: Date(timeIntervalSince1970: TimeInterval(peer.pairedAt))
            )
        }.sorted { ($0.label, $0.beemId) < ($1.label, $1.beemId) }
        publish()
    }

    func allPeers() -> [Peer] {
        guard let session else { return [] }
        let direct = session.state.peers.map { peer in
            guard peer.kind == .ownDevice, let record = session.ring.state.records[peer.identity.fingerprint] else { return peer }
            return Peer(
                identity: peer.identity, label: record.label, platform: record.platform, kind: peer.kind,
                onionKey: peer.onionKey, psk: peer.psk, pairedAt: peer.pairedAt
            )
        }
        let derived = (try? session.ring.derivedPeers(excluding: Set(direct.map(\.identity.fingerprint)))) ?? []
        return direct + derived
    }

    private func updateOwnRecord() {
        guard let state = session?.state else { return }
        session!.ring.updateSelf(label: state.label, platform: platform, onionKey: state.onion.publicKey, now: seconds)
    }

    private func adopt(_ remote: RingState) throws {
        guard let state = session?.state else { throw VaultFailure.locked }
        try session!.ring.adopt(remote, now: seconds)
        if session!.ring.isSelfRemoved {
            session!.state.peers.filter { $0.kind == .ownDevice }.forEach { $0.psk.erase() }
            session!.state.peers.removeAll { $0.kind == .ownDevice }
            session!.ring = try DeviceRing(
                selfIdentity: state.identity.publicIdentity, saved: nil, label: state.label, platform: platform,
                onionKey: state.onion.publicKey, now: seconds
            )
            snapshot.wasRemovedFromRing = true
        }
        let removed = session!.state.peers.filter { $0.kind == .ownDevice && session!.ring.state.isRemoved($0.identity.fingerprint) }
        removed.forEach { $0.psk.erase() }
        session!.state.peers.removeAll { peer in removed.contains { $0.identity == peer.identity } }
        saveOrRetry()
    }

    private func show(_ invite: PairingInvite) throws -> InviteSummary {
        let summary = InviteSummary(
            code: try invite.encoded(), kind: invite.kind, expiresAt: Date(timeIntervalSince1970: TimeInterval(invite.expiresAt))
        )
        snapshot.invite = summary
        publish()
        return summary
    }

    private func problem(with code: String) -> PairingProblem? {
        guard let invite = PairingInvite(decoding: code) else {
            return BeamLink(decoding: code) == nil ? .invalidCode : .beamLink
        }
        if invite.isExpired(at: seconds) { return .expiredCode }
        if invite.fingerprint == session?.state.identity.publicIdentity.fingerprint { return .ownCode }
        return transport.availability == .ready ? nil : .transportMissing
    }

    func track<Value>(_ connection: any Connection, _ body: () async throws -> Value) async rethrows -> Value {
        let id = UUID()
        connections[id] = connection
        defer { connections[id] = nil }
        return try await body()
    }

    private func dialForPairing(_ invite: PairingInvite) async {
        guard let identity = session?.state.identity else { return }
        do {
            let connection = try await transport.dial(onionKey: invite.onionKey)
            try await track(connection) {
                let channel = try await SecureChannel.initiate(
                    connection, identity: identity, mode: .pairing, psk: invite.psk, expectedFingerprint: invite.fingerprint
                )
                do {
                    try await runPairing(channel, kind: invite.kind, isInitiator: true)
                } catch {
                    await channel.close()
                    throw error
                }
                await channel.close()
            }
        } catch {
            guard session != nil else { return }
            snapshot.pairing = error is CancellationError || Task.isCancelled ? nil
                : .failed(error as? TransportFailure == .unreachable ? .unreachable : .rejected)
            publish()
        }
    }

    private func runPairing(_ channel: SecureChannel, kind: PairKind, isInitiator: Bool) async throws {
        guard let state = session?.state else { throw VaultFailure.locked }
        let device = DeviceInfo(label: state.label, platform: platform, onionKey: state.onion.publicKey)
        let outcome = try await PairingSession().run(channel, kind: kind, device: device, now: seconds) { prompt in
            await self.askPairing(prompt)
        }
        guard session != nil else { throw VaultFailure.locked }
        switch outcome {
        case .paired(let peer):
            let fingerprint = peer.identity.fingerprint
            guard !session!.ring.state.isRemoved(fingerprint) else {
                peer.psk.erase()
                snapshot.pairing = .failed(.removedDevice)
                break
            }
            try saveChange {
                session!.state.peers.removeAll { $0.identity.fingerprint == fingerprint }
                session!.state.peers.append(peer)
            }
            if kind == .ownDevice, (try? await shareRing(channel, isInitiator: isInitiator)) != nil, session != nil { markSynced() }
            snapshot.pairing = .paired(label: peer.label)
        case .declined, .peerDeclined: snapshot.pairing = .failed(.declined)
        case .timedOut: snapshot.pairing = .failed(.timedOut)
        }
        publish()
    }

    private func askPairing(_ prompt: PairingPrompt) async -> Bool {
        await promptGate.enter()
        let question = Question<Bool>()
        pairingAnswer = question
        snapshot.pairingQuestion = PairingQuestion(code: prompt.code, peerLabel: prompt.peerLabel, peerId: prompt.peerId)
        publish()
        let answer = session == nil ? false : await question.wait(policy.question, fallback: false)
        pairingAnswer = nil
        snapshot.pairingQuestion = nil
        publish()
        await promptGate.leave()
        return answer
    }

    private func shareRing(_ channel: SecureChannel, isInitiator: Bool) async throws {
        if isInitiator {
            guard let state = session?.ring.state else { return }
            try await channel.send(Ring.encode(state))
            guard let reply = try await withDeadline(.seconds(60), { try await channel.receive() }) ?? nil else { throw TransportFailure.connectionLost }
            try adopt(try Ring.decode(reply))
        } else {
            guard let first = try await withDeadline(.seconds(60), { try await channel.receive() }) ?? nil else { throw TransportFailure.connectionLost }
            try await answerRing(channel, first)
        }
    }

    private func answerRing(_ channel: SecureChannel, _ message: Data) async throws {
        try adopt(try Ring.decode(message))
        guard let state = session?.ring.state else { return }
        try await channel.send(Ring.encode(state))
    }

    private func exchangeRing(with peer: Peer) async throws {
        try await withTrustedChannel(to: peer) { channel in try await self.shareRing(channel, isInitiator: true) }
    }

    func withTrustedChannel<Value: Sendable>(
        to peer: Peer,
        _ body: @Sendable (SecureChannel) async throws -> Value
    ) async throws -> Value {
        let (connection, channel) = try await openTrusted(peer) { [transport] in try await transport.dial(onionKey: peer.onionKey) }
        return try await use(channel, on: connection, body)
    }

    private func withDataChannel<Value: Sendable>(
        to peer: Peer,
        _ body: @Sendable (SecureChannel, TransferRoute) async throws -> Value
    ) async throws -> Value {
        guard usesLocalNetwork else { return try await withTrustedChannel(to: peer) { try await body($0, .tor) } }
        return try await withTrustedChannel(to: peer) { channel in
            guard let (connection, direct) = try await self.openDirect(peer, over: channel) else { return try await body(channel, .tor) }
            await channel.close()
            return try await self.use(direct, on: connection) { try await body($0, .local) }
        }
    }

    private func openDirect(_ peer: Peer, over channel: SecureChannel) async throws -> (any Connection, SecureChannel)? {
        try await channel.send(LanMessage.probe)
        guard let reply = try await withDeadline(policy.lanReply, { try await channel.receive() }) ?? nil else {
            throw TransportFailure.connectionLost
        }
        guard let offer = LanOffer(decoding: reply) else { return nil }
        for address in offer.addresses {
            let opened = try? await openTrusted(peer) { [localNetwork, limit = policy.lanConnect] in
                guard let connection = try await withDeadline(limit, { try await localNetwork.connect(to: address, port: offer.port) })
                else { throw TransportFailure.unreachable }
                return connection
            }
            guard let opened else {
                try Task.checkCancellation()
                continue
            }
            try? await channel.send(LanMessage.used)
            return opened
        }
        return nil
    }

    private func openTrusted(
        _ peer: Peer,
        _ dial: @Sendable () async throws -> any Connection
    ) async throws -> (any Connection, SecureChannel) {
        guard let session else { throw VaultFailure.locked }
        let fingerprint = peer.identity.fingerprint
        let isDirect = session.state.peers.contains { $0.identity.fingerprint == fingerprint }
        let previous = isDirect ? nil : try session.ring.previousPsk(fingerprint)
        var failure: any Error = TransportFailure.unreachable
        for psk in [peer.psk, previous].compactMap({ $0 }) {
            let connection = try await dial()
            do {
                let channel = try await track(connection) {
                    try await SecureChannel.initiate(
                        connection, identity: session.state.identity, mode: .trusted, psk: psk, expectedFingerprint: fingerprint
                    )
                }
                guard self.session != nil else {
                    await channel.close()
                    throw VaultFailure.locked
                }
                return (connection, channel)
            } catch {
                failure = error
            }
        }
        throw failure
    }

    private func use<Value: Sendable>(
        _ channel: SecureChannel,
        on connection: any Connection,
        _ body: @Sendable (SecureChannel) async throws -> Value
    ) async throws -> Value {
        try await track(connection) {
            do {
                let value = try await body(channel)
                await channel.close()
                return value
            } catch {
                await channel.close()
                throw error
            }
        }
    }

    private func candidates() -> [PskCandidate] {
        guard let session else { return [] }
        var output = [PskCandidate]()
        let direct = Set(session.state.peers.map(\.identity.fingerprint))
        for peer in allPeers() {
            let fingerprint = peer.identity.fingerprint
            let reference = fingerprint.hexadecimal
            output.append(PskCandidate(reference: reference, mode: .trusted, psk: peer.psk, expectedPeer: peer.identity))
            if !direct.contains(fingerprint), let previous = try? session.ring.previousPsk(fingerprint) {
                output.append(PskCandidate(reference: reference, mode: .trusted, psk: previous, expectedPeer: peer.identity))
            }
        }
        if let beamCandidate { output.append(beamCandidate) }
        for (reference, invite) in session.invites where !invite.isExpired(at: seconds) {
            output.append(PskCandidate(reference: reference, mode: .pairing, psk: invite.psk, expectedPeer: nil))
        }
        return output
    }

    func accept(_ connection: any Connection) async {
        let now = clock()
        recentInbound.removeAll { now - $0 >= 60_000 }
        guard session != nil, inbound.count < policy.inboundLimit, recentInbound.count < policy.inboundPerMinute else {
            await connection.close()
            return
        }
        let id = UUID()
        inbound.insert(id)
        recentInbound.append(now)
        tasks[id] = Task {
            await self.track(connection) { await self.serve(connection, id) }
            self.tasks[id] = nil
            self.inbound.remove(id)
        }
    }

    private func serve(_ connection: any Connection, _ id: UUID) async {
        guard let identity = session?.state.identity,
              let channel = try? await SecureChannel.respond(connection, identity: identity, candidates: { await self.candidates() })
        else { return }
        do {
            switch channel.mode {
            case .pairing: try await servePairing(channel)
            case .trusted: try await serveTrusted(channel, id)
            case .beam: await serveBeam(channel, id)
            }
        } catch {}
        await channel.close()
    }

    private func servePairing(_ channel: SecureChannel) async throws {
        guard let reference = channel.candidateReference, let invite = session?.invites.removeValue(forKey: reference) else { return }
        snapshot.invite = nil
        snapshot.pairing = .connecting
        publish()
        do {
            try await runPairing(channel, kind: invite.kind, isInitiator: false)
        } catch {
            guard session != nil else { return }
            snapshot.pairing = .failed(.rejected)
            publish()
        }
    }

    private func serveTrusted(_ channel: SecureChannel, _ id: UUID) async throws {
        guard let peer = allPeers().first(where: { $0.identity == channel.peer }) else { return }
        guard let message = try await opening(of: channel) else { return }
        guard message == LanMessage.probe else { return try await serve(message, on: channel, from: peer, id, .tor) }
        try await answerProbe(channel, peer, id)
    }

    private func opening(of channel: SecureChannel) async throws -> Data? {
        try await withDeadline(policy.openingMessage) { try await channel.receive() } ?? nil
    }

    private func answerProbe(_ channel: SecureChannel, _ peer: Peer, _ id: UUID) async throws {
        let addresses = usesLocalNetwork ? localNetwork.addresses() : []
        guard !addresses.isEmpty, let listener = try? await localNetwork.listen() else {
            try await channel.send(LanMessage.unavailable)
            guard let message = try await opening(of: channel) else { return }
            return try await serve(message, on: channel, from: peer, id, .tor)
        }
        defer { listener.close() }
        async let arrival = acceptDirect(listener, peer)
        try await channel.send(LanOffer(port: listener.port, addresses: addresses).encoded)
        guard let message = try await opening(of: channel) else { return }
        guard message == LanMessage.used else {
            listener.close()
            return try await serve(message, on: channel, from: peer, id, .tor)
        }
        await channel.close()
        guard let (connection, direct) = await arrival else { return }
        try await use(direct, on: connection) { direct in
            guard let message = try await self.opening(of: direct) else { return }
            try await self.serve(message, on: direct, from: peer, id, .local)
        }
    }

    private func acceptDirect(_ listener: LanListener, _ peer: Peer) async -> (any Connection, SecureChannel)? {
        let limit = policy.lanWindow
        return try? await withDeadline(limit) { () -> (any Connection, SecureChannel)? in
            var attempts = 0
            for await connection in listener.connections {
                attempts += 1
                if let channel = await self.greet(connection, peer) { return (connection, channel) }
                await connection.close()
                if attempts >= self.policy.lanAttempts { return nil }
            }
            return nil
        } ?? nil
    }

    private func greet(_ connection: any Connection, _ peer: Peer) async -> SecureChannel? {
        guard let identity = session?.state.identity else { return nil }
        let reference = peer.identity.fingerprint.hexadecimal
        var timeouts = HandshakeTimeouts()
        timeouts.hello = .seconds(10)
        timeouts.step = .seconds(10)
        let limits = timeouts
        return try? await track(connection) {
            try await SecureChannel.respond(connection, identity: identity, timeouts: limits) {
                await self.candidates().filter { $0.mode == .trusted && $0.reference == reference }
            }
        }
    }

    private func serve(_ message: Data, on channel: SecureChannel, from peer: Peer, _ id: UUID, _ route: TransferRoute) async throws {
        if Ring.isRingMessage(message) {
            guard peer.kind == .ownDevice, session?.ring.isMember(peer.identity.fingerprint) == true else { return }
            try await answerRing(channel, message)
        } else if message.first == TextMessage.tag {
            try await receiveText(channel, from: peer, message)
        } else {
            await receive(channel, from: OfferSource(label: peer.label, route: route), message, id)
        }
    }

    func receive(_ channel: SecureChannel, from source: OfferSource, _ message: Data, _ id: UUID) async {
        guard let journal = session?.journal, let key = try? TransferReceiver.resumeKey(sender: channel.peer, offer: message) else { return }
        let receiver = TransferReceiver(store: IncomingStore(staging: storage.staging, received: storage.received), journal: journal)
        do {
            let outcome = try await receiver.receive(channel, offer: message) { offer in
                await self.decide(offer, from: source, id: id, key: key)
            } onProgress: { progress in
                await self.report(progress, for: key, source.route)
            }
            switch outcome {
            case .completed(let saved, let failed):
                await deliver(Array(saved.values))
                finish(key, failed.isEmpty ? .done : .failed, by: id)
            case .declined: finish(key, .declined, by: id)
            case .cancelled: finish(key, .cancelled, by: id)
            case .parked where !source.isResumable:
                await journal.release(key)
                await journal.discard(key)
                finish(key, .failed, by: id)
            case .parked:
                guard isServing(key, id) else { return }
                update(key) { $0.status = .resuming }
                expireLater(key, journal)
            }
        } catch is CancellationError {
            finish(key, .cancelled, by: id)
        } catch {
            finish(key, .failed, by: id)
        }
    }

    private func deliver(_ paths: [String]) async {
        guard let savingFolder, !paths.isEmpty else { return }
        await Task.detached { [storage] in storage.move(received: paths, to: savingFolder) }.value
    }

    private func isServing(_ key: String, _ task: UUID) -> Bool {
        rows[key].map { rowTasks[$0] == task } ?? false
    }

    private func finish(_ key: String, _ status: TransferStatus, by task: UUID) {
        if isServing(key, task) { finish(key, status) }
    }

    private func expireLater(_ key: String, _ journal: ResumeJournal) {
        Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(ResumeJournal.lifetimeMilliseconds + 60_000))
            await journal.sweep()
            await self?.expire(key)
        }
    }

    private func expire(_ key: String) {
        guard let id = rows[key], snapshot.transfers.first(where: { $0.id == id })?.status == .resuming else { return }
        finish(key, .failed)
    }

    private func decide(_ offer: IncomingOffer, from source: OfferSource, id: UUID, key: String) async -> OfferDecision {
        let everything = OfferDecision.accept(Set(offer.entries.map(\.index)))
        if offer.isResumed, let row = rows[key] {
            rowTasks[row] = id
            update(key) { $0.status = .transferring }
            return everything
        }
        rows[key] = id
        rowTasks[id] = id
        snapshot.transfers.insert(TransferSummary(
            id: id, direction: .incoming, peerLabel: source.label, firstName: offer.entries[0].displayPath, fileCount: offer.entries.count,
            totalBytes: offer.totalBytes, status: offer.isResumed ? .transferring : .waiting
        ), at: 0)
        publish()
        if offer.isResumed { return everything }
        await promptGate.enter()
        let question = Question<Bool>()
        offerAnswer = question
        snapshot.offerQuestion = OfferQuestion(
            transfer: id, peerLabel: source.label, peerId: offer.sender.beemId,
            files: offer.entries.map { OfferedFile(path: $0.displayPath, size: $0.size, isRisky: $0.isRisky) },
            totalBytes: offer.totalBytes, note: offer.note
        )
        publish()
        let accepted = session == nil ? false : await question.wait(policy.question, fallback: false)
        offerAnswer = nil
        snapshot.offerQuestion = nil
        publish()
        await promptGate.leave()
        return accepted ? everything : .decline(.user)
    }

    private func report(_ progress: TransferProgress, for key: String, _ route: TransferRoute) {
        update(key) { row in
            row.status = .transferring
            row.route = route
            row.bytesDone = progress.bytesDone
            row.totalBytes = progress.totalBytes
        }
    }

    private func finish(_ key: String, _ status: TransferStatus) {
        update(key) { row in
            row.status = status
            if status == .done { row.bytesDone = row.totalBytes }
        }
        if let id = rows.removeValue(forKey: key) { rowTasks[id] = nil }
    }

    private func update(_ key: String, _ change: (inout TransferSummary) -> Void) {
        guard let id = rows[key] else { return }
        update(id, change)
    }

    func update(_ id: UUID, _ change: (inout TransferSummary) -> Void) {
        guard let index = snapshot.transfers.firstIndex(where: { $0.id == id }) else { return }
        change(&snapshot.transfers[index])
        publish()
    }

    private func prepareAndSend(_ id: UUID, _ items: [OutboxItem], _ device: Data) async {
        do {
            let stored = items.map { OutgoingRecord.Item(path: $0.path, size: $0.size, storedName: $0.storedName) }
            let files = diskFiles(stored)
            var hashes = [Data]()
            for file in files { hashes.append(try await FileDigest.compute(file)) }
            let identifier = try CoreCrypto.randomBytes(TransferLimits.identifierLength)
            let offer = try TransferSender.offer(files: files, hashes: hashes, note: "", identifier: identifier)
            let record = OutgoingRecord(identifier: identifier, peer: device, items: stored, offer: offer, touchedAt: clock())
            try remember(record)
            update(id) { $0.status = .waiting }
            await deliver(id, record, isResumable: false)
        } catch {
            guard session != nil else { return }
            update(id) { $0.status = error is CancellationError ? .cancelled : .failed }
            storage.discard(outbox: items.map(\.storedName))
        }
    }

    private func resumeSending(_ record: OutgoingRecord) {
        guard let peer = allPeers().first(where: { $0.identity.fingerprint == record.peer }),
              (0...ResumeJournal.lifetimeMilliseconds).contains(clock() - record.touchedAt)
        else {
            forget(record)
            return
        }
        guard !record.isWithdrawn else { return withdraw(record) }
        let id = UUID()
        snapshot.transfers.insert(TransferSummary(
            id: id, direction: .outgoing, peerLabel: peer.label, firstName: record.items[0].path, fileCount: record.items.count,
            totalBytes: record.items.reduce(0) { $0 + $1.size }, status: .resuming
        ), at: 0)
        publish()
        tasks[id] = Task {
            await self.deliver(id, record, isResumable: true)
            self.tasks[id] = nil
        }
    }

    private func deliver(_ id: UUID, _ record: OutgoingRecord, isResumable: Bool) async {
        let files = diskFiles(record.items)
        var resumable = isResumable
        var attempt = 0
        var status = TransferStatus.failed
        var isUnannounced = isResumable
        var isUnreachable = false
        attempts: while attempt < policy.sendAttempts {
            attempt += 1
            do {
                guard let peer = allPeers().first(where: { $0.identity.fingerprint == record.peer }) else { break }
                let outcome = try await withDataChannel(to: peer) { channel, route in
                    try await TransferSender().send(channel, files: files, offer: record.offer) { progress in
                        await self.reportSending(progress, id, record, route)
                    }
                }
                switch outcome {
                case .completed(_, let failed):
                    status = failed.isEmpty ? .done : .failed
                    break attempts
                case .declined:
                    status = .declined
                    break attempts
                case .cancelled:
                    status = .cancelled
                    break attempts
                case .interrupted:
                    resumable = true
                    isUnannounced = true
                }
            } catch let cancelled as SenderCancelled {
                status = .cancelled
                isUnannounced = !cancelled.isAnnounced
                break
            } catch where error is CancellationError || Task.isCancelled {
                status = .cancelled
                break
            } catch {
                guard resumable, !(error is OutgoingFileFailure) else {
                    isUnreachable = error as? TransportFailure == .unreachable
                    break
                }
            }
            guard session != nil, attempt < policy.sendAttempts, resumable else { break }
            update(id) { $0.status = .resuming }
            if (try? await Task.sleep(for: policy.retryDelay(attempt))) == nil {
                status = .cancelled
                break
            }
        }
        guard session != nil else { return }
        update(id) { row in
            row.status = status
            row.isUnreachable = status == .failed && isUnreachable
            if status == .done { row.bytesDone = row.totalBytes }
        }
        if status == .cancelled, isUnannounced { withdraw(record) } else { forget(record) }
    }

    private func withdraw(_ record: OutgoingRecord) {
        guard session != nil else { return }
        storage.discard(outbox: record.items.map(\.storedName))
        if let index = session!.state.outgoing.firstIndex(where: { $0.identifier == record.identifier }) {
            session!.state.outgoing[index] = session!.state.outgoing[index].withdrawn()
            saveOrRetry()
        }
        let id = UUID()
        tasks[id] = Task {
            await self.deliverWithdrawal(of: record)
            self.tasks[id] = nil
        }
    }

    private func deliverWithdrawal(of record: OutgoingRecord) async {
        var attempt = 0
        while session != nil,
              let live = session?.state.outgoing.first(where: { $0.identifier == record.identifier }),
              (0...ResumeJournal.lifetimeMilliseconds).contains(clock() - live.touchedAt),
              let peer = allPeers().first(where: { $0.identity.fingerprint == record.peer }) {
            attempt += 1
            let isDelivered: Void? = try? await withTrustedChannel(to: peer) { channel in
                try await TransferSender.withdraw(channel, offer: record.offer)
            }
            if Task.isCancelled { return }
            if isDelivered != nil { break }
            guard (try? await Task.sleep(for: policy.retryDelay(attempt))) != nil else { return }
        }
        guard session != nil else { return }
        forget(record.withdrawn())
    }

    private func reportSending(_ progress: TransferProgress, _ id: UUID, _ record: OutgoingRecord, _ route: TransferRoute) {
        update(id) { row in
            row.status = .transferring
            row.route = route
            row.bytesDone = progress.bytesDone
            row.totalBytes = progress.totalBytes
        }
        guard let index = session?.state.outgoing.firstIndex(where: { $0.identifier == record.identifier }),
              clock() - session!.state.outgoing[index].touchedAt > 60_000
        else { return }
        session!.state.outgoing[index].touchedAt = clock()
        saveOrRetry()
    }

    private func remember(_ record: OutgoingRecord) throws {
        try saveChange { session!.state.outgoing.append(record) }
    }

    private func forget(_ record: OutgoingRecord) {
        session?.state.outgoing.removeAll { $0.identifier == record.identifier }
        storage.discard(outbox: record.items.map(\.storedName))
        saveOrRetry()
    }

    func diskFiles(_ items: [OutgoingRecord.Item]) -> [DiskOutgoingFile] {
        items.map { DiskOutgoingFile(path: $0.path, size: $0.size, location: storage.outbox.file($0.storedName)) }
    }
}

struct OfferSource: Sendable {
    let label: String
    var route = TransferRoute.tor
    var isResumable = true
}

final class Question<Answer: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Answer?
    private var waiter: CheckedContinuation<Answer, Never>?

    func answer(_ answer: Answer) {
        lock.lock()
        guard value == nil else {
            lock.unlock()
            return
        }
        value = answer
        let waiter = waiter
        self.waiter = nil
        lock.unlock()
        waiter?.resume(returning: answer)
    }

    func wait(_ limit: Duration, fallback: Answer) async -> Answer {
        let timer = Task {
            try await Task.sleep(for: limit)
            answer(fallback)
        }
        defer { timer.cancel() }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                lock.lock()
                if let value {
                    lock.unlock()
                    continuation.resume(returning: value)
                } else {
                    waiter = continuation
                    lock.unlock()
                }
            }
        } onCancel: {
            answer(fallback)
        }
    }
}
