import Foundation
import XCTest

enum SimulatorFiles {
    static let app = "dev.stade.beemio.ios.dev"

    static func received() throws -> URL {
        try container("Data/Application", app).appendingPathComponent("Library/Application Support/Beemio/received")
    }

    static func onMyPhone() throws -> URL {
        try container("Shared/AppGroup", "group.com.apple.FileProvider.LocalStorage").appendingPathComponent("File Provider Storage")
    }

    static func write(_ name: String, _ text: String, in folder: URL) throws {
        try XCTSkipUnless(FileManager.default.fileExists(atPath: folder.path), "missing simulator folder")
        try Data(text.utf8).write(to: folder.appendingPathComponent(name))
    }

    private static func container(_ kind: String, _ identifier: String) throws -> URL {
        let data = try XCTUnwrap(ProcessInfo.processInfo.environment["SIMULATOR_SHARED_RESOURCES_DIRECTORY"])
        let folder = URL(fileURLWithPath: data).appendingPathComponent("Containers/" + kind)
        for candidate in try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil) {
            let metadata = candidate.appendingPathComponent(".com.apple.mobile_container_manager.metadata.plist")
            guard let values = NSDictionary(contentsOf: metadata), values["MCMMetadataIdentifier"] as? String == identifier else { continue }
            return candidate
        }
        throw XCTSkip("no container for \(identifier)")
    }
}
