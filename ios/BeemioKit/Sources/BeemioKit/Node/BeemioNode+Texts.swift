import Foundation

extension BeemioNode {
    static let keptTexts = 5
    public static var textLimit: Int { TransferLimits.textUnits }

    public static func fitted(text: String) -> String {
        DeviceLabel.truncated(text, units: textLimit, bytes: .max)
    }

    public static func fitted(label: String) -> String { DeviceLabel.outgoing(label) }

    @discardableResult
    public func sendText(_ text: String, to device: Data) throws -> UUID {
        try requireSession()
        guard transport.availability == .ready else { throw TransportFailure.notIncluded }
        guard let peer = allPeers().first(where: { $0.identity.fingerprint == device }) else { throw TransportFailure.unreachable }
        let kept = Self.limited(text)
        try require(!Self.isBlank(kept), "text length")
        let message = try TextMessage.encoded(kept)
        let id = UUID()
        let size = Int64(kept.utf8.count)
        snapshot.transfers.insert(TransferSummary(
            id: id, direction: .outgoing, peerLabel: peer.label, firstName: Self.preview(kept), fileCount: 1, totalBytes: size, status: .waiting
        ), at: 0)
        publish()
        tasks[id] = Task {
            let (status, isUnreachable) = await self.deliverText(message, to: peer)
            self.update(id) { row in
                row.status = status
                row.isUnreachable = isUnreachable
                if status == .done { row.bytesDone = size }
            }
            self.tasks[id] = nil
        }
        return id
    }

    public func dismissText(_ id: UUID) {
        snapshot.texts.removeAll { $0.id == id }
        publish()
    }

    private func deliverText(_ message: Data, to peer: Peer) async -> (TransferStatus, isUnreachable: Bool) {
        let limit = policy.textReply
        do {
            let reply = try await withTrustedChannel(to: peer) { channel in
                try await channel.send(message)
                return try await withDeadline(limit) { try await channel.receive() } ?? nil
            }
            return (reply == TextMessage.receipt ? .done : Task.isCancelled ? .cancelled : .failed, false)
        } catch {
            if error is CancellationError || Task.isCancelled { return (.cancelled, false) }
            return (.failed, error as? TransportFailure == .unreachable)
        }
    }

    func receiveText(_ channel: SecureChannel, from peer: Peer, _ message: Data) async throws {
        let text = Self.limited(try TextMessage.decode(message))
        guard !Self.isBlank(text) else { return }
        try await channel.send(TextMessage.receipt)
        guard session != nil else { return }
        let id = UUID()
        let size = Int64(text.utf8.count)
        snapshot.transfers.insert(TransferSummary(
            id: id, direction: .incoming, peerLabel: peer.label, firstName: Self.preview(text), fileCount: 1,
            totalBytes: size, bytesDone: size, status: .done
        ), at: 0)
        snapshot.texts = (snapshot.texts + [ReceivedText(id: id, peerLabel: peer.label, text: text)]).suffix(Self.keptTexts)
        publish()
    }

    private static func limited(_ text: String) -> String {
        DeviceLabel.truncated(text, units: TransferLimits.textUnits, bytes: TransferLimits.text)
    }

    private static func isBlank(_ text: String) -> Bool {
        CodeUnits.trimmed(Array(text.utf16)).isEmpty
    }

    private static func preview(_ text: String) -> String {
        let line = text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }.first { !$0.isEmpty } ?? ""
        return "“" + line.prefix(60) + (line.count > 60 ? "…" : "") + "”"
    }
}
