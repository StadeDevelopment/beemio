import Foundation

struct TransferTimeouts: Sendable {
    var decision = Duration.seconds(300)
    var result = Duration.seconds(120)
    var idle = Duration.seconds(90)
}

struct TransferProgress: Equatable, Sendable {
    let bytesDone: Int64
    let totalBytes: Int64
    let fileIndex: Int
}

enum SendOutcome: Equatable, Sendable {
    case completed(delivered: Set<Int>, failed: Set<Int>)
    case declined(DeclineReason)
    case cancelled(CancelReason)
    case interrupted(delivered: Set<Int>, failed: Set<Int>)
}

struct SenderCancelled: Error, Sendable {
    let isAnnounced: Bool
}

struct TransferSender: Sendable {
    var timeouts = TransferTimeouts()

    static func offer(files: [any OutgoingFile], hashes: [Data], note: String, identifier: Data) throws -> Data {
        try require((1...TransferLimits.files).contains(files.count), "file count")
        try require(files.count == hashes.count, "hash count")
        try require(identifier.count == TransferLimits.identifierLength, "transfer id length")
        let entries = zip(files, hashes).map { ManifestEntry(path: $0.path, size: $0.size, hash: $1) }
        let trimmed = DeviceLabel.truncated(note, units: TransferLimits.noteUnits, bytes: TransferLimits.note)
        let bytes = try TransferMessage.offer(TransferOffer(identifier: identifier, entries: entries, note: trimmed)).encoded()
        try require(bytes.count <= FrameSealer.plaintextLimit, "too many files for one transfer")
        return bytes
    }

    func send(
        _ channel: SecureChannel,
        files: [any OutgoingFile],
        offer: Data,
        onProgress: @escaping @Sendable (TransferProgress) async -> Void = { _ in }
    ) async throws -> SendOutcome {
        do {
            return try await exchange(channel, files: files, offer: offer, onProgress: onProgress)
        } catch where error is CancellationError || Task.isCancelled {
            throw SenderCancelled(isAnnounced: await Self.announce(.cancel(.user), on: channel))
        }
    }

    static func withdraw(_ channel: SecureChannel, offer: Data) async throws {
        try await channel.send(offer)
        try await cancelAndAwaitClose(channel)
    }

    static func cancelAndAwaitClose(_ channel: SecureChannel) async throws {
        try await channel.send(TransferMessage.cancel(.user).encoded())
        _ = try? await withDeadline(.seconds(15)) {
            while try await channel.receive() != nil {}
        }
    }

    private func exchange(
        _ channel: SecureChannel,
        files: [any OutgoingFile],
        offer: Data,
        onProgress: @escaping @Sendable (TransferProgress) async -> Void
    ) async throws -> SendOutcome {
        try await channel.send(offer)
        let answer: TransferMessage
        do {
            guard let received = try await withDeadline(timeouts.decision, { try await Self.receive(channel) }) else {
                return .cancelled(.failure)
            }
            answer = received
        }
        let decisions: [EntryDecision]
        switch answer {
        case .decline(let reason): return .declined(reason)
        case .cancel(let reason): return .cancelled(reason)
        case .accept(let received):
            try require(received.count == files.count, "decision count mismatch")
            for (decision, file) in zip(received, files) {
                try require(decision.offset <= file.size, "resume offset beyond the file")
            }
            decisions = received
        default: throw ProtocolFailure("unexpected reply to offer")
        }
        func indices(_ state: EntryState) -> Set<Int> { Set(decisions.indices.filter { decisions[$0].state == state }) }
        let pending = indices(.send)
        let ledger = SendLedger(pending: pending, delivered: indices(.delivered), failed: indices(.failed))
        if decisions.allSatisfy({ $0.state == .skip }) { return .declined(.user) }

        let reader = Task { await ledger.follow(channel) }
        defer { reader.cancel() }
        return try await withTaskCancellationHandler {
            do {
                try await stream(channel, files, decisions, pending.sorted(), ledger, onProgress)
            } catch let failure as OutgoingFileFailure {
                await Self.announce(.cancel(.failure), on: channel)
                throw failure
            } catch let cancelled as CancellationError {
                throw cancelled
            } catch {
                return await Self.farewell(reader, ledger)
            }
            if let early = await ledger.ending { return await ledger.outcome(for: early) }
            guard (try? await channel.send(TransferMessage.done.encoded())) != nil else {
                return await Self.farewell(reader, ledger)
            }
            let limit = timeouts.result
            let timer = Task {
                try await Task.sleep(for: limit)
                reader.cancel()
            }
            let ending = await reader.value
            timer.cancel()
            try Task.checkCancellation()
            return await ledger.outcome(for: ending)
        } onCancel: {
            reader.cancel()
        }
    }

    private func stream(
        _ channel: SecureChannel,
        _ files: [any OutgoingFile],
        _ decisions: [EntryDecision],
        _ pending: [Int],
        _ ledger: SendLedger,
        _ onProgress: @Sendable (TransferProgress) async -> Void
    ) async throws {
        let counted = decisions.indices.filter { decisions[$0].state == .send || decisions[$0].state == .delivered }
        let total = counted.reduce(Int64(0)) { $0 + files[$1].size }
        var done = counted.reduce(Int64(0)) { $0 + (decisions[$1].state == .delivered ? files[$1].size : decisions[$1].offset) }
        for index in pending {
            if await ledger.ending != nil { return }
            let file = files[index]
            let reader = try await file.open(at: decisions[index].offset)
            var offset = decisions[index].offset
            do {
                while offset < file.size {
                    try Task.checkCancellation()
                    if await ledger.ending != nil { break }
                    let data = try await reader.read(upTo: TransferLimits.chunk)
                    guard !data.isEmpty, offset + Int64(data.count) <= file.size else { throw OutgoingFileFailure.changed }
                    let chunk = try TransferMessage.chunk(index: index, offset: offset, data: data).encoded()
                    guard try await withDeadline(timeouts.idle, { try await channel.send(chunk); return true }) != nil else {
                        throw TransportFailure.connectionLost
                    }
                    offset += Int64(data.count)
                    done += Int64(data.count)
                    await onProgress(TransferProgress(bytesDone: done, totalBytes: total, fileIndex: index))
                }
            } catch {
                await reader.close()
                throw error
            }
            await reader.close()
            if await ledger.ending == nil { try await channel.send(TransferMessage.fileEnd(index: index).encoded()) }
        }
    }

    private static func farewell(_ reader: Task<SendLedger.Ending, Never>, _ ledger: SendLedger) async -> SendOutcome {
        let timer = Task {
            try await Task.sleep(for: .seconds(2))
            reader.cancel()
        }
        let ending = await reader.value
        timer.cancel()
        return await ledger.outcome(for: ending)
    }

    private static func receive(_ channel: SecureChannel) async throws -> TransferMessage {
        guard let bytes = try await channel.receive() else { throw TransportFailure.connectionLost }
        return try TransferMessage(decoding: bytes)
    }

    @discardableResult
    static func announce(_ message: TransferMessage, on channel: SecureChannel) async -> Bool {
        await Task.detached {
            do {
                return try await withDeadline(.seconds(2)) {
                    try await channel.send(message.encoded())
                    return true
                } ?? false
            } catch {
                return false
            }
        }.value
    }
}

private actor SendLedger {
    enum Ending: Sendable {
        case reported
        case cancelled(CancelReason)
        case lost
    }

    private let pending: Set<Int>
    private var reported = Set<Int>()
    private var delivered: Set<Int>
    private var failed: Set<Int>
    private var finished: Ending?

    init(pending: Set<Int>, delivered: Set<Int>, failed: Set<Int>) {
        self.pending = pending
        self.delivered = delivered
        self.failed = failed
    }

    var ending: Ending? {
        if case .reported = finished { return nil }
        return finished
    }

    var interrupted: SendOutcome { .interrupted(delivered: delivered, failed: failed) }

    func follow(_ channel: SecureChannel) async -> Ending {
        let ending = await readResults(channel)
        finished = ending
        return ending
    }

    func outcome(for ending: Ending) -> SendOutcome {
        switch ending {
        case .reported: .completed(delivered: delivered, failed: failed)
        case .cancelled(let reason): .cancelled(reason)
        case .lost: interrupted
        }
    }

    private func readResults(_ channel: SecureChannel) async -> Ending {
        while reported.count < pending.count {
            do {
                guard let bytes = try await channel.receive() else { return .lost }
                switch try TransferMessage(decoding: bytes) {
                case .fileResult(let index, let succeeded):
                    try require(pending.contains(index) && !reported.contains(index), "unexpected file result")
                    reported.insert(index)
                    if succeeded { delivered.insert(index) } else { failed.insert(index) }
                case .cancel(let reason): return .cancelled(reason)
                default: throw ProtocolFailure("unexpected message from receiver")
                }
            } catch is ProtocolFailure {
                return .cancelled(.failure)
            } catch {
                return .lost
            }
        }
        return .reported
    }
}
