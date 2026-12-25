import CoreTransferable
import Foundation
import UniformTypeIdentifiers

struct PickedFile: Transferable, Sendable {
    let url: URL
    let isTemporary: Bool

    var name: String { url.lastPathComponent }

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .item) { received in
            let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
            try FileManager.default.createDirectory(
                at: folder, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.complete]
            )
            let copy = folder.appendingPathComponent(received.file.lastPathComponent)
            try FileManager.default.copyItem(at: received.file, to: copy)
            return PickedFile(url: copy, isTemporary: true)
        }
    }

    func read<Value: Sendable>(_ body: @Sendable (URL) async throws -> Value) async throws -> Value {
        let isScoped = !isTemporary && url.startAccessingSecurityScopedResource()
        defer { if isScoped { url.stopAccessingSecurityScopedResource() } }
        return try await body(url)
    }

    func discard() {
        if isTemporary { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
    }
}
