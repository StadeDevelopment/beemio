import Foundation
import StadeCrypto
import StadeStorage

struct IncomingEntry: Equatable, Sendable {
    let index: Int
    let segments: [String]
    let size: Int64
    let hash: Data
    let isRisky: Bool

    var displayPath: String { segments.joined(separator: "/") }
}

struct IncomingOffer: Sendable {
    let identifier: Data
    let sender: PublicIdentity
    let entries: [IncomingEntry]
    let note: String
    let isResumed: Bool

    var totalBytes: Int64 { entries.reduce(0) { $0 &+ $1.size } }
}

enum OfferDecision: Sendable {
    case accept(Set<Int>)
    case decline(DeclineReason)
}

enum ReceiveOutcome: Equatable, Sendable {
    case completed(saved: [Int: String], failed: Set<Int>)
    case declined
    case cancelled(CancelReason)
    case parked
}

struct IncomingStore: Sendable {
    static let spaceMargin: Int64 = 64 * 1024 * 1024
    let staging: ProtectedDirectory
    let received: ProtectedDirectory
    var freeBytes: @Sendable (URL) -> Int64 = { url in
        let values = try? url.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage ?? 0
    }

    func hasSpace(for sizes: [Int64]) -> Bool {
        let (needed, overflow) = sizes.reduce(0, &+).addingReportingOverflow(sizes.max() ?? 0)
        return !overflow && freeBytes(staging.url) - Self.spaceMargin > needed
    }
}

struct TransferReceiver: Sendable {
    let store: IncomingStore
    let journal: ResumeJournal
    var timeouts = TransferTimeouts()

    static func resumeKey(sender: PublicIdentity, offer: Data) throws -> String {
        try BeemioCrypto.hash(sender.encoded, offer).hexadecimal
    }

    func receive(
        _ channel: SecureChannel,
        offer bytes: Data,
        decide: @escaping @Sendable (IncomingOffer) async -> OfferDecision,
        onProgress: @escaping @Sendable (TransferProgress) async -> Void = { _ in }
    ) async throws -> ReceiveOutcome {
        guard case .offer(let offer) = try TransferMessage(decoding: bytes) else { throw ProtocolFailure("expected an offer") }
        let key = try Self.resumeKey(sender: channel.peer, offer: bytes)
        if await journal.isRefused(key) {
            try await TransferSender.cancelAndAwaitClose(channel)
            return .cancelled(.user)
        }
        let claim = await journal.claim(key)
        do {
            let session = ReceiveSession(
                receiver: self, channel: channel, offer: offer, key: key,
                isJournaled: claim.isExclusive, onProgress: onProgress
            )
            let outcome = try await session.run(resuming: claim.record, decide: decide)
            if claim.isExclusive { await journal.release(key) }
            return outcome
        } catch {
            if claim.isExclusive { await journal.release(key) }
            throw error
        }
    }
}

private actor ReceiveSession {
    private let receiver: TransferReceiver
    private let channel: SecureChannel
    private let entries: [IncomingEntry]
    private let offer: TransferOffer
    private let isJournaled: Bool
    private let onProgress: @Sendable (TransferProgress) async -> Void
    private var record: ResumeRecord
    private var part: StagedFile?
    private var ahead: Task<Data?, any Error>?
    private var isWithdrawn = false
    private var done: Int64 = 0
    private var total: Int64 = 0

    init(
        receiver: TransferReceiver,
        channel: SecureChannel,
        offer: TransferOffer,
        key: String,
        isJournaled: Bool,
        onProgress: @escaping @Sendable (TransferProgress) async -> Void
    ) {
        self.receiver = receiver
        self.channel = channel
        self.offer = offer
        self.isJournaled = isJournaled
        self.onProgress = onProgress
        entries = offer.entries.enumerated().map { index, entry in
            let segments = FileNames.relativePath(entry.path)
            return IncomingEntry(
                index: index, segments: segments, size: entry.size, hash: entry.hash, isRisky: FileNames.isRisky(segments.last ?? "")
            )
        }
        record = ResumeRecord(key: key, accepted: [], cursor: 0, saved: [:], failed: [], touchedAt: 0)
    }

    func run(
        resuming parked: ResumeRecord?,
        decide: @escaping @Sendable (IncomingOffer) async -> OfferDecision
    ) async throws -> ReceiveOutcome {
        defer { ahead?.cancel() }
        return try await receive(resuming: parked, decide: decide)
    }

    private func receive(
        resuming parked: ResumeRecord?,
        decide: @escaping @Sendable (IncomingOffer) async -> OfferDecision
    ) async throws -> ReceiveOutcome {
        let resumable = parked.flatMap { isConsistent($0) ? $0 : nil }
        if let parked, resumable == nil {
            await receiver.journal.forget(parked.key)
        }
        let note = offer.note.unicodeScalars.filter { $0 == "\n" || $0.value >= 0x20 }
        let incoming = IncomingOffer(
            identifier: offer.identifier,
            sender: channel.peer,
            entries: entries,
            note: DeviceLabel.truncated(String(String.UnicodeScalarView(note)), units: TransferLimits.noteUnits, bytes: .max),
            isResumed: resumable != nil
        )
        if let resumable { await reopen(resumable) }

        let decision: OfferDecision
        do {
            if resumable == nil {
                decision = try await answerUnlessWithdrawn(incoming, decide)
                try Task.checkCancellation()
                if isWithdrawn { return try await withdrawn() }
            } else {
                decision = try await withDeadline(receiver.timeouts.decision) { await decide(incoming) } ?? .decline(.timedOut)
                try Task.checkCancellation()
            }
        } catch let failure where isWithdrawn {
            throw failure
        } catch {
            if resumable != nil, await receiver.journal.isSuspending { return try await park(after: .connectionLost) }
            await abandon()
            await TransferSender.announce(.decline(.user), on: channel)
            throw error
        }
        switch decision {
        case .decline(let reason): return try await refuse(reason)
        case .accept(let chosen):
            if resumable == nil {
                record = ResumeRecord(
                    key: record.key, accepted: chosen.filter(entries.indices.contains).sorted(), cursor: 0, saved: [:], failed: [], touchedAt: 0
                )
                guard !record.accepted.isEmpty else { return try await refuse(.user) }
                guard receiver.store.hasSpace(for: record.accepted.map { entries[$0].size }) else { return try await refuse(.tooLarge) }
            }
        }
        total = record.accepted.reduce(0) { $0 + entries[$1].size }
        done = record.accepted.prefix(record.cursor).reduce(0) { $0 + entries[$1].size }
        let written = await part?.length ?? 0
        done += written
        do {
            try await channel.send(TransferMessage.accept(decisions(written: written)).encoded())
            return try await receiveFiles()
        } catch let failure as ProtocolFailure {
            await abandon()
            await TransferSender.announce(.cancel(.failure), on: channel)
            throw failure
        } catch is CancellationError {
            if await receiver.journal.isSuspending { return try await park(after: .connectionLost) }
            await abandon()
            await receiver.journal.refuse(record.key)
            await TransferSender.announce(.cancel(.user), on: channel)
            throw CancellationError()
        } catch let failure as TransportFailure {
            return try await park(after: failure)
        } catch {
            await abandon()
            await TransferSender.announce(.cancel(.failure), on: channel)
            throw error
        }
    }

    private func answerUnlessWithdrawn(
        _ incoming: IncomingOffer,
        _ decide: @escaping @Sendable (IncomingOffer) async -> OfferDecision
    ) async throws -> OfferDecision {
        let limit = receiver.timeouts.decision
        let channel = channel
        let answer = Task { try await withDeadline(limit) { await decide(incoming) } ?? .decline(.timedOut) }
        ahead = Task {
            let result: Result<Data?, any Error>
            do { result = .success(try await channel.receive()) } catch { result = .failure(error) }
            if !Task.isCancelled, Self.endsTheOffer(result) {
                isWithdrawn = true
                answer.cancel()
            }
            return try result.get()
        }
        return try await withTaskCancellationHandler {
            do { return try await answer.value } catch where isWithdrawn { return .decline(.user) }
        } onCancel: {
            answer.cancel()
        }
    }

    private func withdrawn() async throws -> ReceiveOutcome {
        await abandon()
        guard let bytes = try? await ahead?.value else { throw TransportFailure.connectionLost }
        guard case .cancel(let reason) = try TransferMessage(decoding: bytes) else {
            throw ProtocolFailure("unexpected message before an answer")
        }
        return .cancelled(reason)
    }

    private static func endsTheOffer(_ message: Result<Data?, any Error>) -> Bool {
        guard case .success(let bytes?) = message else { return true }
        guard case .cancel = try? TransferMessage(decoding: bytes) else { return false }
        return true
    }

    private func nextMessage() async throws -> Data? {
        let channel = channel
        let waiting = ahead
        ahead = nil
        guard let waiting else {
            return try await withDeadline(receiver.timeouts.idle) { try await channel.receive() } ?? nil
        }
        return try await withDeadline(receiver.timeouts.idle) {
            try await withTaskCancellationHandler { try await waiting.value } onCancel: { waiting.cancel() }
        } ?? nil
    }

    private func receiveFiles() async throws -> ReceiveOutcome {
        while true {
            guard let bytes = try await nextMessage() else {
                try Task.checkCancellation()
                throw TransportFailure.connectionLost
            }
            switch try TransferMessage(decoding: bytes) {
            case .chunk(let index, let offset, let data):
                let entry = try expected(index)
                let part = try await openPart()
                let written = await part.length
                try require(offset == written, "chunk offset mismatch")
                try require(written + Int64(data.count) <= entry.size, "file exceeds declared size")
                try await part.append(data)
                done += Int64(data.count)
                await onProgress(TransferProgress(bytesDone: done, totalBytes: total, fileIndex: index))
            case .fileEnd(let index):
                let succeeded = try await finishFile(try expected(index))
                try await channel.send(TransferMessage.fileResult(index: index, succeeded: succeeded).encoded())
            case .cancel(let reason):
                await abandon()
                return .cancelled(reason)
            case .done:
                try require(record.cursor == record.accepted.count, "transfer ended early")
                await receiver.journal.forget(record.key)
                return .completed(saved: record.saved, failed: record.failed)
            default: throw ProtocolFailure("unexpected message from sender")
            }
        }
    }

    private func finishFile(_ entry: IncomingEntry) async throws -> Bool {
        let part = try await openPart()
        try require(await part.length == entry.size, "file shorter than declared")
        let matches = try await part.matches(entry.hash)
        if matches {
            record.saved[entry.index] = try await part.publish(to: receiver.store.received.url, segments: entry.segments)
        } else {
            await part.discard()
            record.failed.insert(entry.index)
        }
        self.part = nil
        record.partName = nil
        record.partKey = nil
        record.cursor += 1
        try await checkpoint()
        return matches
    }

    private func openPart() async throws -> StagedFile {
        if let part { return part }
        let created = try StagedFile(creatingIn: receiver.store.staging)
        part = created
        record.partName = created.name
        record.partKey = try created.key.withData { Data($0) }
        try await checkpoint()
        return created
    }

    private func expected(_ index: Int) throws -> IncomingEntry {
        try require(record.cursor < record.accepted.count && record.accepted[record.cursor] == index, "message for unexpected file")
        return entries[index]
    }

    private func decisions(written: Int64) -> [EntryDecision] {
        let pending = Set(record.accepted.dropFirst(record.cursor))
        return entries.indices.map { index in
            if record.saved[index] != nil { return EntryDecision(state: .delivered) }
            if record.failed.contains(index) { return EntryDecision(state: .failed) }
            if pending.contains(index) {
                return EntryDecision(state: .send, offset: index == record.accepted[record.cursor] ? written : 0)
            }
            return .skip
        }
    }

    private func reopen(_ parked: ResumeRecord) async {
        record = parked
        guard let name = parked.partName, var key = parked.partKey, parked.cursor < parked.accepted.count else { return }
        let reopened = try? StagedFile(reopening: name, key: SecretBytes(consuming: &key), in: receiver.store.staging)
        if let reopened, await reopened.length <= entries[parked.accepted[parked.cursor]].size {
            part = reopened
        } else {
            await reopened?.discard()
            record.partName = nil
            record.partKey = nil
        }
    }

    private func isConsistent(_ parked: ResumeRecord) -> Bool {
        let finished = Set(parked.saved.keys).union(parked.failed)
        return !parked.accepted.isEmpty && parked.accepted == Set(parked.accepted).sorted()
            && parked.accepted.allSatisfy(entries.indices.contains)
            && (0...parked.accepted.count).contains(parked.cursor)
            && finished == Set(parked.accepted.prefix(parked.cursor))
    }

    private func checkpoint() async throws {
        guard isJournaled else { return }
        try await receiver.journal.save(record)
    }

    private func park(after failure: TransportFailure) async throws -> ReceiveOutcome {
        if record.cursor == record.accepted.count {
            return .completed(saved: record.saved, failed: record.failed)
        }
        guard isJournaled else {
            await abandon()
            throw failure
        }
        await part?.suspend()
        part = nil
        try await checkpoint()
        return .parked
    }

    private func refuse(_ reason: DeclineReason) async throws -> ReceiveOutcome {
        await abandon()
        try await channel.send(TransferMessage.decline(reason).encoded())
        return .declined
    }

    private func abandon() async {
        await part?.discard()
        part = nil
        if isJournaled { await receiver.journal.forget(record.key) }
    }
}
