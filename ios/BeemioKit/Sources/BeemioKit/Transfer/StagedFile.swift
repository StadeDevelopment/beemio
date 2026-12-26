import Foundation
import StadeCrypto
import StadeStorage

enum StagingFailure: Error, Equatable, Sendable {
    case corrupted
    case noFreeName
    case escapesFolder
    case system(Int32)
}

actor StagedFile {
    nonisolated let name: String
    nonisolated let key: SecretBytes
    private let location: URL
    private let handle: FileHandle
    private var counter: UInt64 = 0
    private var hash = RunningHash()
    private(set) var length: Int64 = 0

    init(creatingIn directory: ProtectedDirectory) throws {
        name = UUID().uuidString + ".part"
        key = try BeemioCrypto.randomKey()
        location = directory.file(name)
        let descriptor = open(location.path, O_CREAT | O_EXCL | O_RDWR, 0o600)
        guard descriptor >= 0 else { throw StagingFailure.system(errno) }
        handle = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
    }

    init(reopening name: String, key: SecretBytes, in directory: ProtectedDirectory) throws {
        self.name = name
        self.key = key
        location = directory.file(name)
        let descriptor = open(location.path, O_RDWR | O_NOFOLLOW)
        guard descriptor >= 0 else { throw StagingFailure.system(errno) }
        let handle = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
        self.handle = handle
        var end: UInt64 = 0
        var recovered: Int64 = 0
        var blocks: UInt64 = 0
        let hash = RunningHash()
        while let block = try Self.readBlock(handle, key: key, counter: blocks) {
            try hash.update(block.plain)
            end += block.storedLength
            recovered += Int64(block.plain.count)
            blocks += 1
        }
        try handle.truncate(atOffset: end)
        self.hash = hash
        counter = blocks
        length = recovered
    }

    func append(_ data: Data) throws {
        var rest = data
        while !rest.isEmpty {
            let piece = Data(rest.prefix(TransferLimits.chunk))
            rest = rest.dropFirst(piece.count)
            let header = bigEndianBytes(counter)
            let sealed = try BeemioCrypto.seal(key, nonce: Data(count: 4) + header, piece, header)
            var writer = ByteWriter(capacity: sealed.count + 4)
            writer.u32(UInt32(sealed.count))
            writer.bytes(sealed)
            try handle.write(contentsOf: writer.data)
            try hash.update(piece)
            counter += 1
            length += Int64(piece.count)
        }
    }

    func matches(_ expected: Data) throws -> Bool {
        ConstantTime.equals(try hash.digest(), expected)
    }

    func publish(to folder: URL, segments: [String]) throws -> String {
        guard let last = segments.last else { throw StagingFailure.escapesFolder }
        let directory = try Self.directory(for: segments.dropLast(), under: folder)
        let temporary = directory.appendingPathComponent(".beemio-" + UUID().uuidString + ".partial", isDirectory: false)
        let descriptor = open(temporary.path, O_CREAT | O_EXCL | O_WRONLY, 0o600)
        guard descriptor >= 0 else { throw StagingFailure.system(errno) }
        let output = FileHandle(fileDescriptor: descriptor, closeOnDealloc: true)
        defer { unlink(temporary.path) }
        try handle.seek(toOffset: 0)
        for block in 0..<counter {
            guard let read = try Self.readBlock(handle, key: key, counter: block) else { throw StagingFailure.corrupted }
            try output.write(contentsOf: read.plain)
        }
        guard try handle.read(upToCount: 1)?.isEmpty ?? true else { throw StagingFailure.corrupted }
        try output.synchronize()
        try output.close()
        let name = try Self.place(temporary, in: directory, named: last)
        DurableFile.synchronizeDirectory(directory)
        discard()
        return (segments.dropLast() + [name]).joined(separator: "/")
    }

    func discard() {
        try? handle.close()
        unlink(location.path)
        key.erase()
    }

    func suspend() {
        try? handle.synchronize()
        try? handle.close()
    }

    private static func place(_ source: URL, in directory: URL, named wanted: String) throws -> String {
        var refused = Set<String>()
        while let name = FileNames.unique(wanted, isTaken: { candidate in
            var information = stat()
            return refused.contains(candidate) || lstat(directory.appendingPathComponent(candidate).path, &information) == 0
        }) {
            if renamex_np(source.path, directory.appendingPathComponent(name).path, UInt32(RENAME_EXCL)) == 0 { return name }
            guard errno == EEXIST else { throw StagingFailure.system(errno) }
            refused.insert(name)
        }
        throw StagingFailure.noFreeName
    }

    private static func directory(for segments: ArraySlice<String>, under folder: URL) throws -> URL {
        let root = folder.resolvingSymlinksInPath()
        var directory = root
        for segment in segments {
            directory.appendPathComponent(segment, isDirectory: true)
            if mkdir(directory.path, 0o700) != 0, errno != EEXIST { throw StagingFailure.system(errno) }
            var information = stat()
            guard lstat(directory.path, &information) == 0, information.st_mode & S_IFMT == S_IFDIR else {
                throw StagingFailure.escapesFolder
            }
        }
        return directory
    }

    private static func readBlock(_ handle: FileHandle, key: SecretBytes, counter: UInt64) throws -> (plain: Data, storedLength: UInt64)? {
        guard let prefix = try handle.read(upToCount: 4), prefix.count == 4 else { return nil }
        let length = Int(prefix.reduce(UInt32(0)) { $0 << 8 | UInt32($1) })
        guard (BeemioCrypto.tagLength + 1...TransferLimits.chunk + BeemioCrypto.tagLength).contains(length),
              let sealed = try handle.read(upToCount: length), sealed.count == length
        else { return nil }
        let header = bigEndianBytes(counter)
        guard let plain = BeemioCrypto.open(key, nonce: Data(count: 4) + header, sealed, header) else { return nil }
        return (plain, UInt64(length + 4))
    }
}
