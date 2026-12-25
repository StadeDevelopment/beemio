import Foundation
import StadeCrypto

struct ActiveBeam: Sendable {
    let id = UUID().uuidString
    let transfer: UUID
    let items: [OutboxItem]
    let expiresAt: Int64
    var link: PublishedBeam?
    var sending: UUID?
    var attempts = 0
}

struct PublishedBeam: Sendable {
    let identity: LocalIdentity
    let psk: SecretBytes
    let service: PrivateService
    let offer: Data
    let code: String
}

extension BeemioNode {
    static let beamLabel = "Beam"

    @discardableResult
    public func createBeam(_ items: [OutboxItem], lifetime: BeamLifetime) throws -> UUID {
        try requireSession()
        guard transport.availability == .ready else { throw TransportFailure.notIncluded }
        try require(!items.isEmpty && beam == nil, "beam is not possible now")
        let id = UUID()
        let total = items.reduce(0) { $0 + $1.size }
        let created = ActiveBeam(transfer: id, items: items, expiresAt: seconds + lifetime.rawValue)
        beam = created
        snapshot.transfers.insert(TransferSummary(
            id: id, direction: .outgoing, peerLabel: Self.beamLabel, firstName: items[0].path, fileCount: items.count,
            totalBytes: total, status: .preparing
        ), at: 0)
        snapshot.beam = BeamSummary(
            code: nil, expiresAt: Date(timeIntervalSince1970: TimeInterval(created.expiresAt)), phase: .preparing,
            fileCount: items.count, totalBytes: total
        )
        publish()
        tasks[id] = Task {
            await self.runBeam(created)
            self.tasks[id] = nil
        }
        return id
    }

    public func cancelBeam() async {
        guard let current = beam else { return }
        let sending = current.sending.flatMap { tasks[$0] }
        tasks[current.transfer]?.cancel()
        await closeBeam(.cancelled)
        sending?.cancel()
    }

    public func dismissBeam() {
        guard beam == nil else { return }
        snapshot.beam = nil
        publish()
    }

    public func openBeam(code: String) throws {
        try requireSession()
        guard beamOpening == nil else { return }
        if let problem = beamProblem(with: code) {
            snapshot.beamOpening = .failed(problem)
            publish()
            return
        }
        guard let link = BeamLink(decoding: code) else { return }
        let id = UUID()
        beamOpening = id
        snapshot.beamOpening = .connecting
        publish()
        tasks[id] = Task {
            await self.fetchBeam(link, id)
            if self.beamOpening == id { self.beamOpening = nil }
            self.tasks[id] = nil
        }
    }

    public func cancelBeamOpening() {
        guard let beamOpening else { return }
        tasks[beamOpening]?.cancel()
    }

    public func clearBeamOpening() {
        guard beamOpening == nil else { return }
        snapshot.beamOpening = nil
        publish()
    }

    var beamCandidate: PskCandidate? {
        guard let beam, let link = beam.link, beam.sending == nil, seconds < beam.expiresAt else { return nil }
        return PskCandidate(reference: beam.id, mode: .beam, psk: link.psk, expectedPeer: nil, responderIdentity: link.identity)
    }

    func serveBeam(_ channel: SecureChannel, _ id: UUID) async {
        guard let current = beam, let link = current.link, current.id == channel.candidateReference, current.sending == nil else { return }
        beam?.sending = id
        snapshot.beam?.code = nil
        snapshot.beam?.phase = .sending
        snapshot.beam?.needsRetry = false
        publish()
        let files = diskFiles(current.items.map { OutgoingRecord.Item(path: $0.path, size: $0.size, storedName: $0.storedName) })
        let outcome = try? await TransferSender().send(channel, files: files, offer: link.offer) { progress in
            await self.reportBeam(progress, current.transfer)
        }
        guard beam?.id == current.id else { return }
        switch outcome {
        case .completed(_, let failed) where failed.isEmpty: await closeBeam(.done)
        case .declined: await closeBeam(.done, transfer: .declined)
        case .completed(let delivered, _) where !delivered.isEmpty: await closeBeam(.failed)
        default: await reopenBeam()
        }
    }

    func closeBeam(_ phase: BeamPhase, transfer status: TransferStatus? = nil) async {
        guard let current = beam else { return }
        beam = nil
        let final = status ?? Self.transferStatus(of: phase)
        update(current.transfer) { row in
            row.status = final
            if final == .done { row.bytesDone = row.totalBytes }
        }
        snapshot.beam?.code = nil
        snapshot.beam?.phase = phase
        snapshot.beam?.needsRetry = false
        publish()
        discard(current.items)
        guard let link = current.link else { return }
        link.psk.erase()
        await link.service.close()
    }

    private static func transferStatus(of phase: BeamPhase) -> TransferStatus {
        switch phase {
        case .done: .done
        case .expired, .cancelled: .cancelled
        case .preparing, .ready, .sending, .failed: .failed
        }
    }

    private func reopenBeam() async {
        beam?.attempts += 1
        beam?.sending = nil
        guard let current = beam, let link = current.link, current.attempts < policy.beamAttempts, seconds < current.expiresAt else {
            return await closeBeam(.failed)
        }
        update(current.transfer) { row in
            row.status = .waiting
            row.bytesDone = 0
        }
        snapshot.beam?.code = link.code
        snapshot.beam?.phase = .ready
        snapshot.beam?.needsRetry = true
        publish()
    }

    private func reportBeam(_ progress: TransferProgress, _ id: UUID) {
        guard beam?.transfer == id else { return }
        update(id) { row in
            row.status = .transferring
            row.bytesDone = progress.bytesDone
            row.totalBytes = progress.totalBytes
        }
    }

    private func runBeam(_ created: ActiveBeam) async {
        do {
            let link = try await publishBeam(created)
            guard beam?.id == created.id, session != nil else {
                link.psk.erase()
                return await link.service.close()
            }
            beam?.link = link
            update(created.transfer) { $0.status = .waiting }
            snapshot.beam?.code = link.code
            snapshot.beam?.phase = .ready
            publish()
            let listener = Task { for await connection in link.service.connections { await self.accept(connection) } }
            defer { listener.cancel() }
            while let current = beam, current.id == created.id {
                if current.sending == nil, seconds >= current.expiresAt { return await closeBeam(.expired) }
                try await Task.sleep(for: policy.beamExpiryCheck)
            }
        } catch {
            guard beam?.id == created.id else { return }
            await closeBeam(error is CancellationError ? .cancelled : .failed)
        }
    }

    private func publishBeam(_ created: ActiveBeam) async throws -> PublishedBeam {
        let files = diskFiles(created.items.map { OutgoingRecord.Item(path: $0.path, size: $0.size, storedName: $0.storedName) })
        var hashes = [Data]()
        for file in files { hashes.append(try await FileDigest.compute(file)) }
        let offer = try TransferSender.offer(
            files: files, hashes: hashes, note: "", identifier: try CoreCrypto.randomBytes(TransferLimits.identifierLength)
        )
        let client = try BeemioCrypto.agreementKeyPair()
        defer { client.privateKey.erase() }
        let authorization = try Self.clamped(client.privateKey)
        defer { authorization.erase() }
        let identity = try LocalIdentity.generate()
        let psk = try BeemioCrypto.randomKey()
        let service = try await transport.openPrivateService(authorizedClient: client.publicKey)
        do {
            try Task.checkCancellation()
            let code = try BeamLink(
                onionKey: service.onionKey, clientAuthorization: authorization, psk: psk,
                senderFingerprint: identity.publicIdentity.fingerprint, expiresAt: UInt32(clamping: created.expiresAt)
            ).encoded()
            return PublishedBeam(identity: identity, psk: psk, service: service, offer: offer, code: code)
        } catch {
            psk.erase()
            await service.close()
            throw error
        }
    }

    private static func clamped(_ key: SecretBytes) throws -> SecretBytes {
        var bytes = try key.withData { Data($0) }
        bytes[bytes.startIndex] &= 248
        bytes[bytes.startIndex + 31] = bytes[bytes.startIndex + 31] & 127 | 64
        return SecretBytes(consuming: &bytes)
    }

    private func beamProblem(with code: String) -> BeamProblem? {
        guard let link = BeamLink(decoding: code) else {
            return PairingInvite(decoding: code) == nil ? .invalidLink : .pairingCode
        }
        if seconds >= Int64(link.expiresAt) { return .expiredLink }
        return transport.availability == .ready ? nil : .transportMissing
    }

    private func fetchBeam(_ link: BeamLink, _ id: UUID) async {
        defer {
            link.psk.erase()
            link.clientAuthorization.erase()
        }
        do {
            let connection = try await transport.dialPrivateService(onionKey: link.onionKey, authorization: link.clientAuthorization)
            try await track(connection) {
                let channel = try await SecureChannel.initiate(
                    connection, identity: .generate(), mode: .beam, psk: link.psk, expectedFingerprint: link.senderFingerprint
                )
                do {
                    guard let offer = try await withDeadline(policy.openingMessage, { try await channel.receive() }) ?? nil else {
                        throw TransportFailure.connectionLost
                    }
                    snapshot.beamOpening = .connected
                    publish()
                    await receive(channel, from: OfferSource(label: Self.beamLabel, isResumable: false), offer, id)
                } catch {
                    await channel.close()
                    throw error
                }
                await channel.close()
            }
            snapshot.beamOpening = nil
        } catch {
            guard session != nil else { return }
            snapshot.beamOpening = error is CancellationError || Task.isCancelled ? nil
                : .failed(error as? TransportFailure == .unreachable ? .unreachable : .rejected)
        }
        publish()
    }
}
