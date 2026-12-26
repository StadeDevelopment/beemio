import BeemioKit
import BeemioTesting
import Foundation
import StadeCrypto
import StadeSecurity
import StadeUI
import SwiftUI
import XCTest
@testable import Beemio

final class MemoryBiometricVault: BiometricVault, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: Data?

    func availability() -> BiometricAvailability { .ready(.faceID) }
    func holdsSecret() -> Bool { lock.withLock { stored != nil } }
    func enroll(_ secret: SecretBytes, reason: String) async -> BiometricEnrollment {
        lock.withLock { stored = try? secret.withData { Data($0) } }
        return .enrolled
    }
    func retrieve(reason: String) async -> BiometricOutcome {
        guard var copy = lock.withLock({ stored }) else { return .invalidated }
        return .success(SecretBytes(consuming: &copy))
    }
    func clear() -> Bool {
        lock.withLock { stored = nil }
        return true
    }
}

@MainActor
final class RecordingAnnouncer: Announcer {
    var onAnswer: ((Bool) -> Void)?
    private(set) var shown = [Announcement]()
    private(set) var isPrepared = false

    func prepare() async { isPrepared = true }
    func show(_ announcement: Announcement) { shown.append(announcement) }
    func withdraw(_ kind: Announcement.Kind) { shown.removeAll { $0.kind == kind } }
    func withdrawAll() { shown.removeAll() }
}

final class ManualClock: @unchecked Sendable {
    private let lock = NSLock()
    private var value = Int64(Date().timeIntervalSince1970 * 1000)

    var now: Int64 { lock.withLock { value } }
    func advance(seconds: Int64) { lock.withLock { value += seconds * 1000 } }
    var clock: LockClock { LockClock(wallMilliseconds: { self.now }, monotonicMilliseconds: { self.now }) }
}

@MainActor
final class Phone {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent("beemio-" + UUID().uuidString)
    let biometrics = MemoryBiometricVault()
    let announcer = RecordingAnnouncer()
    let clock = ManualClock()
    let pin = String(Int.random(in: 10_000_000...49_999_999))
    let model: AppModel

    init(_ network: LoopbackNetwork?, language: StadeLanguage = .english, stopGate: Gate? = nil, transport given: (any BeemioTransport)? = nil) {
        let root = root
        let keys = MemoryDeviceKeys()
        let clock = clock
        let defaults = UserDefaults(suiteName: "beemio-tests-" + UUID().uuidString)!
        model = AppModel(
            makeNode: {
                let transport: any BeemioTransport = given ?? network.map { network in
                    stopGate.map { SlowToStopTransport(network, gate: $0) } ?? LoopbackTransport(network) as any BeemioTransport
                } ?? UnavailableTransport()
                return try BeemioNode(root: root, deviceKeys: keys, transport: transport) { clock.now }
            },
            biometrics: biometrics, announcer: announcer, defaults: defaults, clock: clock.clock
        )
        model.language = language
    }

    func create(_ label: String) async {
        await model.open()
        await model.create(label: label, pin: pin)
        XCTAssertEqual(model.stage, .unlocked)
    }

    func wait(_ what: String, line: UInt = #line, _ condition: () -> Bool) async throws {
        for _ in 0..<3000 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("timed out waiting for \(what)", line: line)
        throw CancellationError()
    }

    func add(_ name: String, _ contents: Data) async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = folder.appendingPathComponent(name)
        try contents.write(to: url)
        await model.add([PickedFile(url: url, isTemporary: true)])
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))
    }

    func cleanUp() async {
        await model.reset()
        try? FileManager.default.removeItem(at: root)
    }
}

extension XCTestCase {
    @MainActor
    func capture(_ name: String, _ view: some View, _ model: AppModel, style: UIUserInterfaceStyle = .light, size: CGSize? = nil) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.overrideUserInterfaceStyle = style
        if let size {
            window.frame = CGRect(origin: .zero, size: size)
            window.traitOverrides.horizontalSizeClass = size.width > 600 ? .regular : .compact
            window.traitOverrides.verticalSizeClass = .regular
            window.traitOverrides.userInterfaceIdiom = .pad
        }
        window.rootViewController = UIHostingController(
            rootView: view.environment(model).environment(\.locale, model.language.locale)
        )
        window.makeKeyAndVisible()
        try await Task.sleep(for: .milliseconds(700))
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            _ = window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
        }
        window.isHidden = true
        window.rootViewController = nil
        let attachment = XCTAttachment(image: image)
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
