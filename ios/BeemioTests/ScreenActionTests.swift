import BeemioKit
import BeemioTesting
import Foundation
import StadeCrypto
import SwiftUI
import XCTest
@testable import Beemio

private func setAccessibilityAutomation(_ isEnabled: Bool) {
    guard let library = dlopen("/usr/lib/libAccessibility.dylib", RTLD_NOW) else { return }
    for name in ["_AXSSetAutomationEnabled", "_AXSApplicationAccessibilitySetEnabled"] {
        guard let symbol = dlsym(library, name) else { continue }
        unsafeBitCast(symbol, to: (@convention(c) (Int32) -> Void).self)(isEnabled ? 1 : 0)
    }
}

@MainActor
private final class HostedScreen {
    private let window: UIWindow

    init(_ view: some View, _ phone: Phone) throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: view.environment(phone.model).environment(\.locale, phone.model.language.locale))
        window.makeKeyAndVisible()
    }

    func press(_ what: String, line: UInt = #line, where matches: (NSObject) -> Bool) async throws {
        var isShown = false
        for _ in 0..<300 {
            window.layoutIfNeeded()
            if let element = Self.find(window, matches) {
                isShown = true
                if element.accessibilityActivate() { return }
            }
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTFail("\(what) \(isShown ? "does not react" : "is not shown")", line: line)
        throw CancellationError()
    }

    func press(_ identifier: String, line: UInt = #line) async throws {
        try await press(identifier, line: line) {
            $0.responds(to: #selector(getter: UIAccessibilityIdentification.accessibilityIdentifier))
                && $0.value(forKey: "accessibilityIdentifier") as? String == identifier
        }
    }

    func press(label: String, line: UInt = #line) async throws {
        try await press(label, line: line) { $0.accessibilityLabel == label && $0.accessibilityTraits.contains(.button) }
    }

    func close() {
        window.isHidden = true
        window.rootViewController = nil
    }

    private static func find(_ root: NSObject, _ matches: (NSObject) -> Bool) -> NSObject? {
        if matches(root) { return root }
        var children = (root.accessibilityElements ?? []).compactMap { $0 as? NSObject }
        let count = root.accessibilityElementCount()
        if children.isEmpty, count != NSNotFound, count > 0 {
            children = (0..<count).compactMap { root.accessibilityElement(at: $0) as? NSObject }
        }
        if children.isEmpty, let view = root as? UIView { children = view.subviews.reversed() }
        for child in children {
            if let found = find(child, matches) { return found }
        }
        return nil
    }
}

@MainActor
final class ScreenActionTests: XCTestCase {
    override func setUp() {
        setAccessibilityAutomation(true)
        addTeardownBlock { setAccessibilityAutomation(false) }
    }

    private func paired(_ kind: PairKind = .contact) async throws -> (Phone, Phone, HostedScreen, HostedScreen) {
        let network = LoopbackNetwork()
        let phone = Phone(network)
        let other = Phone(network)
        await phone.create("Test phone")
        await other.create("Test tablet")
        let first = try HostedScreen(HomeView(), phone)
        let second = try HostedScreen(HomeView(), other)
        let made = await phone.model.perform { try await $0.createInvite(kind) }
        let invite = try XCTUnwrap(made)
        await other.model.perform { try await $0.pair(code: invite.code) }
        try await phone.wait("question") { phone.model.snapshot.pairingQuestion != nil && other.model.snapshot.pairingQuestion != nil }
        try await first.press("sasMatch")
        try await second.press("sasMatch")
        try await phone.wait("devices") { phone.model.snapshot.devices.count == 1 && other.model.snapshot.devices.count == 1 }
        return (phone, other, first, second)
    }

    private func finish(_ phones: [Phone], _ screens: [HostedScreen]) async {
        screens.forEach { $0.close() }
        for phone in phones { await phone.cleanUp() }
    }

    func testPeopleCompareAcceptAndDeclineWithTheButtons() async throws {
        let (phone, other, first, second) = try await paired()
        for accepts in [true, false] {
            try await phone.add("note.txt", Data("synthetic".utf8))
            await phone.model.send(to: phone.model.snapshot.devices[0].id)
            try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
            try await second.press(accepts ? "accept" : "decline")
            try await phone.wait("answer") { phone.model.snapshot.transfers.first?.status == (accepts ? .done : .declined) }
        }
        try await phone.wait("saved file") { other.model.received.count == 1 }
        await finish([phone, other], [first, second])
    }

    func testDifferentCodesAreRefusedWithTheButton() async throws {
        let network = LoopbackNetwork()
        let phone = Phone(network)
        let other = Phone(network)
        await phone.create("Test phone")
        await other.create("Test tablet")
        let screen = try HostedScreen(HomeView(), phone)
        let made = await phone.model.perform { try await $0.createInvite(.contact) }
        let invite = try XCTUnwrap(made)
        await other.model.perform { try await $0.pair(code: invite.code) }
        try await phone.wait("question") { phone.model.snapshot.pairingQuestion != nil && other.model.snapshot.pairingQuestion != nil }
        try await screen.press("sasMismatch")
        try await phone.wait("refusal") { phone.model.snapshot.pairing == .failed(.declined) }
        XCTAssertTrue(phone.model.snapshot.devices.isEmpty)
        await finish([phone, other], [screen])
    }

    func testARunningTransferIsCancelledFromTheActivityScreen() async throws {
        let (phone, other, first, second) = try await paired()
        try await phone.add("film.bin", Data(count: 80_000_000))
        await phone.model.send(to: phone.model.snapshot.devices[0].id)
        try await phone.wait("offer") { other.model.snapshot.offerQuestion != nil }
        try await second.press("accept")
        try await phone.wait("progress") { (phone.model.snapshot.transfers.first?.bytesDone ?? 0) > 0 }
        let activity = try HostedScreen(ActivityScreen(), phone)
        try await activity.press(label: "Cancel")
        try await phone.wait("cancelled") {
            phone.model.snapshot.transfers.first?.status == .cancelled && other.model.snapshot.transfers.first?.status == .cancelled
        }
        XCTAssertTrue(other.model.received.isEmpty)
        await finish([phone, other], [first, second, activity])
    }

    func testAnOwnDeviceIsRemovedAfterConfirming() async throws {
        let (phone, other, first, second) = try await paired(.ownDevice)
        let device = try HostedScreen(DevicesScreen().dialogHost(), phone)
        try await device.press("remove-own-0")
        try await device.press("dialogConfirm")
        try await phone.wait("removal") { phone.model.snapshot.devices.isEmpty }
        await finish([phone, other], [first, second, device])
    }

    func testOneTapSendsTextAndFilesTogether() async throws {
        let (phone, other, first, second) = try await paired()
        phone.model.setDraft("synthetic text")
        try await phone.add("note.txt", Data("synthetic".utf8))
        let beam = try HostedScreen(BeamScreen(), phone)
        try await beam.press("send-0")
        try await phone.wait("text and offer") {
            other.model.snapshot.texts.map(\.text) == ["synthetic text"] && other.model.snapshot.offerQuestion != nil
        }
        try await phone.wait("cleared page") { phone.model.draft == nil && phone.model.selection.isEmpty }
        XCTAssertEqual(phone.model.toast?.text, "Beem'd!")
        try await second.press("accept")
        try await phone.wait("saved file") { other.model.received.count == 1 }
        try await second.press("closeText")
        try await phone.wait("closed text") { other.model.snapshot.texts.isEmpty }
        await finish([phone, other], [first, second, beam])
    }

    func testAnOwnDeviceSyncsWithTheButton() async throws {
        let (phone, other, first, second) = try await paired(.ownDevice)
        let devices = try HostedScreen(DevicesScreen(), phone)
        try await devices.press("syncNow")
        try await phone.wait("sync time") { phone.model.snapshot.syncedAt != nil }
        await finish([phone, other], [first, second, devices])
    }

    func testAFullDiskWhileUnlockingIsExplained() async throws {
        let phone = Phone(nil)
        await phone.create("Test phone")
        phone.model.lockNow()
        try await phone.wait("lock screen") { phone.model.stage == .locked }
        let vault = phone.root.appendingPathComponent("vault").path
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: vault)
        await phone.model.unlock(pin: phone.pin)
        XCTAssertEqual(phone.model.stage, .locked)
        XCTAssertEqual(phone.model.unlockProblem, .storageFailed)
        try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: vault)
        await phone.model.unlock(pin: phone.pin)
        XCTAssertEqual(phone.model.stage, .unlocked)
        await phone.cleanUp()
    }
}
