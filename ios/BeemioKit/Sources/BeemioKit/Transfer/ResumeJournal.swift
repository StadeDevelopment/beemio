import Foundation
import StadeCrypto
import StadeStorage

struct ResumeRecord: Codable, Equatable, Sendable {
    let key: String
    let accepted: [Int]
    var cursor: Int
    var saved: [Int: String]
    var failed: Set<Int>
    var partName: String?
    var partKey: Data?
    var touchedAt: Int64
}

actor ResumeJournal {
    static let lifetimeMilliseconds: Int64 = 30 * 60_000
    static let capacity = 8
    static let refusalLifetimeMilliseconds: Int64 = 35 * 60_000
    static let refusalCapacity = 64
    private static let associated = Data("beemio-ios-resume-v1".utf8)

    private struct Stored: Codable {
        var version = 1
        var records: [ResumeRecord]
        var refused: [String: Int64]?
    }

    private let directory: ProtectedDirectory
    private let file: URL
    private let key: SecretBytes
    private let clock: @Sendable () -> Int64
    private var records: [ResumeRecord]
    private var refused: [String: Int64]
    private var active = [String: SecureChannel]()
    private var waiting = [String: [CheckedContinuation<Void, Never>]]()
    private(set) var isSuspending = false

    init(directory: ProtectedDirectory, key: SecretBytes, clock: @escaping @Sendable () -> Int64) {
        self.directory = directory
        self.key = key
        self.clock = clock
        file = directory.file("resume.bin")
        let stored = Self.load(file, key)
        records = stored?.records ?? []
        refused = stored?.refused ?? [:]
        let now = clock()
        records.removeAll { Self.isExpired($0, in: directory, at: now) }
        let kept = Set(records.compactMap(\.partName) + [file.lastPathComponent])
        for name in (try? FileManager.default.contentsOfDirectory(atPath: directory.url.path)) ?? [] where !kept.contains(name) {
            try? FileManager.default.removeItem(at: directory.file(name))
        }
    }

    var count: Int { records.count }

    func beginSuspension() {
        isSuspending = true
    }

    func claim(_ key: String, for channel: SecureChannel) async -> ResumeRecord? {
        while let earlier = active[key] {
            await earlier.close()
            guard active[key] != nil else { continue }
            await withCheckedContinuation { waiting[key, default: []].append($0) }
        }
        active[key] = channel
        sweep()
        return records.first { $0.key == key }
    }

    func release(_ key: String) {
        active[key] = nil
        waiting.removeValue(forKey: key)?.forEach { $0.resume() }
    }

    func save(_ record: ResumeRecord) throws {
        var record = record
        record.touchedAt = clock()
        records.removeAll { $0.key == record.key }
        records.append(record)
        while records.count > Self.capacity, let oldest = records.first(where: { active[$0.key] == nil }) {
            drop(oldest)
        }
        try persist()
    }

    func forget(_ key: String) {
        guard records.contains(where: { $0.key == key }) else { return }
        records.removeAll { $0.key == key }
        try? persist()
    }

    func discard(_ key: String) {
        guard active[key] == nil, let record = records.first(where: { $0.key == key }) else { return }
        drop(record)
        try? persist()
    }

    func refuse(_ key: String) {
        refused[key] = clock()
        while refused.count > Self.refusalCapacity, let oldest = refused.min(by: { $0.value < $1.value }) {
            refused[oldest.key] = nil
        }
        try? persist()
    }

    func isRefused(_ key: String) -> Bool {
        guard let since = refused[key] else { return false }
        return (0...Self.refusalLifetimeMilliseconds).contains(clock() - since)
    }

    func sweep() {
        let now = clock()
        let expired = records.filter { active[$0.key] == nil && Self.isExpired($0, in: directory, at: now) }
        guard !expired.isEmpty else { return }
        expired.forEach(drop)
        try? persist()
    }

    private func drop(_ record: ResumeRecord) {
        records.removeAll { $0.key == record.key }
        if let name = record.partName { try? FileManager.default.removeItem(at: directory.file(name)) }
    }

    private func persist() throws {
        let plain = try JSONEncoder().encode(Stored(records: records, refused: refused))
        let nonce = try CoreCrypto.randomBytes(BeemioCrypto.nonceLength)
        let sealed = nonce + (try BeemioCrypto.seal(key, nonce: nonce, plain, Self.associated))
        try DurableFile.replace(file, with: sealed, temporary: directory.file("." + UUID().uuidString + ".tmp"))
    }

    private static func load(_ file: URL, _ key: SecretBytes) -> Stored? {
        guard let sealed = try? Data(contentsOf: file), sealed.count > BeemioCrypto.nonceLength,
              let plain = BeemioCrypto.open(
                  key, nonce: Data(sealed.prefix(BeemioCrypto.nonceLength)), Data(sealed.dropFirst(BeemioCrypto.nonceLength)), associated
              ),
              let stored = try? JSONDecoder().decode(Stored.self, from: plain), stored.version == 1
        else { return nil }
        return stored
    }

    private static func isExpired(_ record: ResumeRecord, in directory: ProtectedDirectory, at now: Int64) -> Bool {
        var touched = record.touchedAt
        if let name = record.partName {
            var information = stat()
            if lstat(directory.file(name).path, &information) == 0 {
                touched = max(touched, Int64(information.st_mtimespec.tv_sec) * 1000)
            }
        }
        return now - min(touched, now) > lifetimeMilliseconds || record.touchedAt > now + lifetimeMilliseconds
    }
}
