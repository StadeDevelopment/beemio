import Foundation

protocol OutgoingReader: Sendable {
    func read(upTo count: Int) async throws -> Data
    func close() async
}

protocol OutgoingFile: Sendable {
    var path: String { get }
    var size: Int64 { get }
    func open(at offset: Int64) async throws -> any OutgoingReader
}

enum OutgoingFileFailure: Error, Equatable, Sendable {
    case changed
    case missing
}

enum FileDigest {
    static func compute(_ file: any OutgoingFile) async throws -> Data {
        let hash = RunningHash()
        let reader = try await file.open(at: 0)
        var total: Int64 = 0
        do {
            while true {
                try Task.checkCancellation()
                let data = try await reader.read(upTo: TransferLimits.chunk)
                if data.isEmpty { break }
                try hash.update(data)
                total += Int64(data.count)
            }
        } catch {
            await reader.close()
            throw error
        }
        await reader.close()
        guard total == file.size else { throw OutgoingFileFailure.changed }
        return try hash.digest()
    }
}

struct DiskOutgoingFile: OutgoingFile {
    let path: String
    let size: Int64
    let location: URL

    func open(at offset: Int64) async throws -> any OutgoingReader {
        guard let handle = try? FileHandle(forReadingFrom: location) else { throw OutgoingFileFailure.missing }
        try handle.seek(toOffset: UInt64(offset))
        return DiskReader(handle: handle)
    }

    private actor DiskReader: OutgoingReader {
        private let handle: FileHandle

        init(handle: FileHandle) {
            self.handle = handle
        }

        func read(upTo count: Int) throws -> Data {
            var output = Data()
            while output.count < count, let data = try handle.read(upToCount: count - output.count), !data.isEmpty {
                output.append(data)
            }
            return output
        }

        func close() {
            try? handle.close()
        }
    }
}
