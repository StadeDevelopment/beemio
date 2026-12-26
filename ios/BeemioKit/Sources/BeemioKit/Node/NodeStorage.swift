import Foundation
import StadeStorage

public enum NodeStorageFailure: Error, Equatable, Sendable {
    case notRegularFile
}

struct NodeStorage: Sendable {
    let vault: ProtectedDirectory
    let staging: ProtectedDirectory
    let outbox: ProtectedDirectory
    let received: ProtectedDirectory
    private let tor: URL

    static func torDirectory(in root: URL) -> URL { root.appendingPathComponent("tor", isDirectory: true) }

    init(root: URL) throws {
        tor = Self.torDirectory(in: root)
        vault = try ProtectedDirectory(url: root.appendingPathComponent("vault", isDirectory: true))
        staging = try ProtectedDirectory(url: root.appendingPathComponent("staging", isDirectory: true))
        outbox = try ProtectedDirectory(url: root.appendingPathComponent("outbox", isDirectory: true))
        received = try ProtectedDirectory(url: root.appendingPathComponent("received", isDirectory: true))
    }

    func importFile(_ source: URL, named name: String) throws -> OutboxItem {
        let resolved = source.resolvingSymlinksInPath()
        guard try resolved.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile == true else { throw NodeStorageFailure.notRegularFile }
        let identifier = UUID()
        let stored = identifier.uuidString + ".out"
        let target = outbox.file(stored)
        try FileManager.default.copyItem(at: resolved, to: target)
        #if os(iOS)
        try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: target.path)
        #endif
        let size = Int64(try target.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0)
        let clean = FileNames.segment(name)
        return OutboxItem(id: identifier, path: clean, size: size, isRisky: FileNames.isRisky(clean), storedName: stored)
    }

    func discard(outbox names: [String]) {
        for name in names { try? FileManager.default.removeItem(at: outbox.file(name)) }
    }

    func keepOnly(outbox names: Set<String>) {
        let present = (try? FileManager.default.contentsOfDirectory(atPath: outbox.url.path)) ?? []
        discard(outbox: present.filter { !names.contains($0) })
    }

    func eraseEverything() {
        try? FileManager.default.removeItem(at: tor)
        for directory in [staging, outbox, received] {
            for name in (try? FileManager.default.contentsOfDirectory(atPath: directory.url.path)) ?? [] {
                try? FileManager.default.removeItem(at: directory.file(name))
            }
        }
    }

    func move(received paths: [String], to folder: URL) {
        let isScoped = folder.startAccessingSecurityScopedResource()
        defer { if isScoped { folder.stopAccessingSecurityScopedResource() } }
        var isDirectory: ObjCBool = false
        guard FileManager.default.fileExists(atPath: folder.path, isDirectory: &isDirectory), isDirectory.boolValue else { return }
        let root = received.url.resolvingSymlinksInPath().path + "/"
        for path in paths {
            let source = received.url.appendingPathComponent(path).resolvingSymlinksInPath()
            guard source.path.hasPrefix(root) else { continue }
            let folders = path.split(separator: "/").dropLast().map(String.init)
            let parent = folders.reduce(folder) { $0.appendingPathComponent($1, isDirectory: true) }
            guard parent.resolvingSymlinksInPath().path.hasPrefix(folder.resolvingSymlinksInPath().path),
                  (try? FileManager.default.createDirectory(at: parent, withIntermediateDirectories: true)) != nil
            else { continue }
            let copy = parent.appendingPathComponent(".beemio-" + UUID().uuidString)
            do {
                try FileManager.default.copyItem(at: source, to: copy)
                try FileManager.default.moveItem(at: copy, to: Self.free(source.lastPathComponent, in: parent))
                try FileManager.default.removeItem(at: source)
            } catch {
                try? FileManager.default.removeItem(at: copy)
            }
        }
    }

    private static func free(_ name: String, in folder: URL) -> URL {
        let plain = folder.appendingPathComponent(name)
        guard FileManager.default.fileExists(atPath: plain.path) else { return plain }
        let suffix = plain.pathExtension.isEmpty ? "" : "." + plain.pathExtension
        let stem = plain.deletingPathExtension().lastPathComponent
        return (1...).lazy.map { folder.appendingPathComponent("\(stem) (\($0))\(suffix)") }
            .first { !FileManager.default.fileExists(atPath: $0.path) }!
    }

    func receivedFiles() -> [ReceivedFile] {
        let keys: Set<URLResourceKey> = [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]
        let root = received.url.resolvingSymlinksInPath()
        guard let walker = FileManager.default.enumerator(at: root, includingPropertiesForKeys: Array(keys)) else { return [] }
        let depth = root.pathComponents.count
        var files = [ReceivedFile]()
        for case let url as URL in walker {
            guard let values = try? url.resourceValues(forKeys: keys), values.isRegularFile == true,
                  !url.lastPathComponent.hasSuffix(".partial")
            else { continue }
            let path = url.resolvingSymlinksInPath().pathComponents.dropFirst(depth).joined(separator: "/")
            files.append(ReceivedFile(
                url: url, path: path, size: Int64(values.fileSize ?? 0),
                modifiedAt: values.contentModificationDate ?? .distantPast, isRisky: FileNames.isRisky(url.lastPathComponent)
            ))
        }
        return files.sorted { ($0.modifiedAt, $0.path) > ($1.modifiedAt, $1.path) }
    }
}
