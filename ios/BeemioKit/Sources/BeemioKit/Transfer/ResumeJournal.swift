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
    private static let associated = Data("beemio-ios-resume-v1".utf8)

    private struct Stored: Codable {
        var version = 1
        var records: [ResumeRecord]
    }

    private let directory: ProtectedDirectory
    private let file: URL
    private let key: SecretBytes
    private let clock: @Sendable () -> Int64
    private var records: [ResumeRecord]
    private var active = Set<String>()
    private(set) var isSuspending = false

    init(directory: ProtectedDirectory, key: SecretBytes, clock: @escaping @Sendable () -> Int64) {
        self.directory = directory
        self.key = key
        self.clock = clock
        file = directory.file("resume.bin")
        records = Self.load(file, key)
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

    func claim(_ key: String) -> (isExclusive: Bool, record: ResumeRecord?) {
        guard active.insert(key).inserted else { return (false, nil) }
        sweep()
        return (true, records.first { $0.key == key })
    }

    func release(_ key: String) {
        active.remove(key)
    }

    func save(_ record: ResumeRecord) throws {
        var record = record
        record.touchedAt = clock()
        records.removeAll { $0.key == record.key }
        records.append(record)
        while records.count > Self.capacity, let oldest = records.first(where: { !active.contains($0.key) }) {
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
        guard !active.contains(key), let record = records.first(where: { $0.key == key }) else { return }
        drop(record)
        try? persist()
    }

    func sweep() {
        let now = clock()
        let expired = records.filter { !active.contains($0.key) && Self.isExpired($0, in: directory, at: now) }
        guard !expired.isEmpty else { return }
        expired.forEach(drop)
        try? persist()
    }

    private func drop(_ record: ResumeRecord) {
        records.removeAll { $0.key == record.key }
        if let name = record.partName { try? FileManager.default.removeItem(at: directory.file(name)) }
    }

    private func persist() throws {
        let plain = try JSONEncoder().encode(Stored(records: records))
        let nonce = try CoreCrypto.randomBytes(BeemioCrypto.nonceLength)
        let sealed = nonce + (try BeemioCrypto.seal(key, nonce: nonce, plain, Self.associated))
        try DurableFile.replace(file, with: sealed, temporary: directory.file("." + UUID().uuidString + ".tmp"))
    }

    private static func load(_ file: URL, _ key: SecretBytes) -> [ResumeRecord] {
        guard let sealed = try? Data(contentsOf: file), sealed.count > BeemioCrypto.nonceLength,
              let plain = BeemioCrypto.open(
                  key, nonce: Data(sealed.prefix(BeemioCrypto.nonceLength)), Data(sealed.dropFirst(BeemioCrypto.nonceLength)), associated
              ),
              let stored = try? JSONDecoder().decode(Stored.self, from: plain), stored.version == 1
        else { return [] }
        return stored.records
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
