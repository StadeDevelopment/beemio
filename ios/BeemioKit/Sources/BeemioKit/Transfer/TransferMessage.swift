import Foundation

enum TransferLimits {
    static let identifierLength = 16
    static let hashLength = 32
    static let chunk = 64 * 1024
    static let files = 4096
    static let wirePath = 4096
    static let note = 2000
    static let noteUnits = 500
    static let fileSize: Int64 = 1 << 46
    static let text = 64 * 1024
    static let textUnits = 16_000
}

struct ManifestEntry: Equatable, Sendable {
    let path: String
    let size: Int64
    let hash: Data
}

struct TransferOffer: Equatable, Sendable {
    let identifier: Data
    let entries: [ManifestEntry]
    let note: String

    var totalBytes: Int64 { entries.reduce(0) { $0 &+ $1.size } }
}

public enum DeclineReason: UInt8, Sendable {
    case user = 1
    case tooLarge = 2
    case busy = 3
    case timedOut = 4
    case invalid = 5
}

public enum CancelReason: UInt8, Sendable {
    case user = 1
    case failure = 2
}

enum EntryState: UInt8, Sendable {
    case skip = 0
    case send = 1
    case delivered = 2
    case failed = 3
}

struct EntryDecision: Equatable, Sendable {
    let state: EntryState
    var offset: Int64 = 0

    static let skip = EntryDecision(state: .skip)
    static let send = EntryDecision(state: .send)
}

enum TransferMessage: Equatable, Sendable {
    case offer(TransferOffer)
    case accept([EntryDecision])
    case decline(DeclineReason)
    case chunk(index: Int, offset: Int64, data: Data)
    case fileEnd(index: Int)
    case fileResult(index: Int, succeeded: Bool)
    case cancel(CancelReason)
    case done

    func encoded() throws -> Data {
        var writer = ByteWriter()
        switch self {
        case .offer(let offer):
            writer.u8(1)
            writer.bytes(offer.identifier)
            writer.u32(UInt32(offer.entries.count))
            for entry in offer.entries {
                try writer.text(entry.path)
                writer.i64(entry.size)
                writer.bytes(entry.hash)
            }
            try writer.text(offer.note)
        case .accept(let decisions):
            writer.u8(2)
            writer.u32(UInt32(decisions.count))
            for decision in decisions {
                writer.u8(decision.state.rawValue)
                writer.i64(decision.offset)
            }
        case .decline(let reason):
            writer.u8(3)
            writer.u8(reason.rawValue)
        case .chunk(let index, let offset, let data):
            writer.u8(4)
            writer.u32(UInt32(index))
            writer.i64(offset)
            writer.bytes(data)
        case .fileEnd(let index):
            writer.u8(5)
            writer.u32(UInt32(index))
        case .fileResult(let index, let succeeded):
            writer.u8(6)
            writer.u32(UInt32(index))
            writer.u8(succeeded ? 1 : 0)
        case .cancel(let reason):
            writer.u8(7)
            writer.u8(reason.rawValue)
        case .done:
            writer.u8(8)
        }
        return writer.data
    }

    init(decoding bytes: Data) throws {
        var reader = ByteReader(bytes)
        switch try reader.u8() {
        case 1: self = .offer(try Self.readOffer(&reader))
        case 2: self = .accept(try Self.readDecisions(&reader))
        case 3: self = .decline(DeclineReason(rawValue: try reader.u8()) ?? .invalid)
        case 4:
            let index = try reader.u32()
            let offset = try reader.i64()
            let data = try reader.remainder()
            try require(!data.isEmpty && data.count <= TransferLimits.chunk, "chunk size")
            self = .chunk(index: try Self.checked(index), offset: offset, data: data)
        case 5: self = .fileEnd(index: try Self.checked(reader.u32()))
        case 6: self = .fileResult(index: try Self.checked(reader.u32()), succeeded: try reader.u8() == 1)
        case 7: self = .cancel(CancelReason(rawValue: try reader.u8()) ?? .failure)
        case 8: self = .done
        default: throw ProtocolFailure("unknown message")
        }
        try reader.end()
    }

    private static func readOffer(_ reader: inout ByteReader) throws -> TransferOffer {
        let identifier = try reader.bytes(TransferLimits.identifierLength)
        let count = Int(try reader.u32())
        try require((1...TransferLimits.files).contains(count), "file count out of range")
        var entries = [ManifestEntry]()
        for _ in 0..<count {
            let path = try reader.shortBytes()
            try require((1...TransferLimits.wirePath).contains(path.count), "path length")
            let text = try strictText(path, "path is not UTF-8")
            let size = try reader.i64()
            try require((0...TransferLimits.fileSize).contains(size), "file size out of range")
            entries.append(ManifestEntry(path: text, size: size, hash: try reader.bytes(TransferLimits.hashLength)))
        }
        let note = try reader.shortBytes()
        try require(note.count <= TransferLimits.note, "note too long")
        return TransferOffer(identifier: identifier, entries: entries, note: String(decoding: note, as: UTF8.self))
    }

    private static func readDecisions(_ reader: inout ByteReader) throws -> [EntryDecision] {
        let count = Int(try reader.u32())
        try require((1...TransferLimits.files).contains(count), "decision count")
        var decisions = [EntryDecision]()
        for _ in 0..<count {
            guard let state = EntryState(rawValue: try reader.u8()) else { throw ProtocolFailure("decision value") }
            let offset = try reader.i64()
            try require((0...TransferLimits.fileSize).contains(offset), "resume offset out of range")
            try require(offset == 0 || state == .send, "offset on a file that is not sent")
            decisions.append(EntryDecision(state: state, offset: offset))
        }
        return decisions
    }

    private static func checked(_ index: UInt32) throws -> Int {
        try require(index < TransferLimits.files, "file index out of range")
        return Int(index)
    }
}

enum TextMessage {
    static let tag: UInt8 = 0x30
    static let receipt = Data([0x31])

    static func encoded(_ text: String) throws -> Data {
        let bytes = Data(text.utf8)
        try require((1...TransferLimits.text).contains(bytes.count), "text length")
        var writer = ByteWriter(capacity: 5 + bytes.count)
        writer.u8(tag)
        writer.u32(UInt32(bytes.count))
        writer.bytes(bytes)
        return writer.data
    }

    static func decode(_ message: Data) throws -> String {
        var reader = ByteReader(message)
        try require(try reader.u8() == tag, "not a text message")
        let length = Int(try reader.u32())
        try require((1...TransferLimits.text).contains(length), "text length")
        let raw = try reader.bytes(length)
        try reader.end()
        let text = try strictText(raw, "text is not UTF-8")
        return String(String.UnicodeScalarView(text.unicodeScalars.filter { $0 == "\n" || $0 == "\t" || $0.value >= 0x20 }))
    }
}
