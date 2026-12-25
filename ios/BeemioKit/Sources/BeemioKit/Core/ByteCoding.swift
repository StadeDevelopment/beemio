import Foundation

public struct ProtocolFailure: Error, Equatable, Sendable {
    public let reason: String

    public init(_ reason: String) {
        self.reason = reason
    }
}

func require(_ condition: Bool, _ reason: String) throws {
    guard condition else { throw ProtocolFailure(reason) }
}

struct ByteWriter {
    private(set) var data: Data

    init(capacity: Int = 64) {
        data = Data(capacity: capacity)
    }

    mutating func u8(_ value: UInt8) {
        data.append(value)
    }

    mutating func u16(_ value: UInt16) {
        append(value)
    }

    mutating func u32(_ value: UInt32) {
        append(value)
    }

    mutating func u64(_ value: UInt64) {
        append(value)
    }

    mutating func i64(_ value: Int64) {
        append(value)
    }

    mutating func bytes(_ value: Data) {
        data.append(value)
    }

    mutating func text(_ value: String) throws {
        let encoded = Data(value.utf8)
        guard let length = UInt16(exactly: encoded.count) else { throw ProtocolFailure("text too long") }
        u16(length)
        bytes(encoded)
    }

    private mutating func append(_ value: some FixedWidthInteger) {
        withUnsafeBytes(of: value.bigEndian) { data.append(contentsOf: $0) }
    }
}

struct ByteReader {
    private var rest: Data

    init(_ data: Data) {
        rest = data
    }

    var remaining: Int { rest.count }

    mutating func u8() throws -> UInt8 { try integer() }
    mutating func u16() throws -> UInt16 { try integer() }
    mutating func u32() throws -> UInt32 { try integer() }
    mutating func u64() throws -> UInt64 { try integer() }
    mutating func i64() throws -> Int64 { Int64(bitPattern: try u64()) }

    mutating func bytes(_ count: Int) throws -> Data {
        try require(count >= 0 && rest.count >= count, "truncated message")
        let taken = Data(rest.prefix(count))
        rest = rest.dropFirst(count)
        return taken
    }

    mutating func shortBytes() throws -> Data {
        try bytes(Int(u16()))
    }

    mutating func text() throws -> String {
        try strictText(shortBytes(), "text is not UTF-8")
    }

    mutating func remainder() throws -> Data {
        try bytes(rest.count)
    }

    func end() throws {
        try require(rest.isEmpty, "trailing bytes")
    }

    private mutating func integer<Value: FixedWidthInteger>() throws -> Value {
        try bytes(MemoryLayout<Value>.size).reduce(0) { $0 << 8 | Value($1) }
    }
}

func strictText(_ data: Data, _ reason: String) throws -> String {
    guard let text = String(validating: data, as: UTF8.self) else { throw ProtocolFailure(reason) }
    return text
}

func bigEndianBytes(_ value: UInt64) -> Data {
    withUnsafeBytes(of: value.bigEndian) { Data($0) }
}

private extension String {
    init?(validating data: Data, as encoding: UTF8.Type) {
        guard let text = String(data: data, encoding: .utf8), Data(text.utf8) == data else { return nil }
        self = text
    }
}
