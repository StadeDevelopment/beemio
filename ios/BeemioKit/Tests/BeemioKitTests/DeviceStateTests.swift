import BeemioTesting
import Foundation
import XCTest
@testable import BeemioKit

final class DeviceStateTests: NodeTestCase {
    func testTheLastSyncIsShownOnlyAfterOneSucceeds() async throws {
        let all = try await devices(["A", "B"])
        let before = await all[0].node.current.syncedAt
        XCTAssertNil(before)
        try await pair(all[0], all[1], .ownDevice)
        await all[0].node.syncDevices()
        let synced = try await all[0].wait("sync") { $0.syncedAt != nil }
        XCTAssertEqual(synced.syncedAt, Date(timeIntervalSince1970: TimeInterval(all[0].clock.now / 1000)))
        await all[0].node.lock()
        let locked = await all[0].node.current.syncedAt
        XCTAssertNil(locked)
        await close(all)
    }

    func testPairingOwnDevicesCountsAsTheFirstSyncOnBoth() async throws {
        let all = try await devices(["A", "B"])
        try await pair(all[0], all[1], .ownDevice)
        for device in all {
            let paired = try await device.wait("paired") { $0.syncedAt != nil }
            XCTAssertEqual(paired.syncedAt, Date(timeIntervalSince1970: TimeInterval(device.clock.now / 1000)))
        }
        await close(all)
    }

    func testPairingAContactDoesNotCountAsASync() async throws {
        let all = try await devices(["A", "B"])
        try await pair(all[0], all[1], .contact)
        for device in all {
            let synced = await device.node.current.syncedAt
            XCTAssertNil(synced)
        }
        await close(all)
    }

    func testAnUnreachableDeviceDoesNotCountAsSynced() async throws {
        let network = LoopbackNetwork()
        let all = try await devices(["A", "B"], network)
        try await pair(all[0], all[1], .ownDevice)
        try await all[0].restart()
        _ = try await all[0].wait("first sync") { $0.syncedAt != nil }
        let first = await all[0].node.current.syncedAt
        await network.setReachable(false)
        all[0].clock.advance(120_000)
        await all[0].node.syncDevices()
        let after = await all[0].node.current.syncedAt
        XCTAssertEqual(after, first)
        await close(all)
    }

    func testADeviceThatHangsUpWithoutAnsweringDoesNotCountAsSynced() async throws {
        let network = LoopbackNetwork()
        let all = try await devices(["A", "B"], network)
        try await pair(all[0], all[1], .ownDevice)
        let first = try await all[0].wait("first sync") { $0.syncedAt != nil }.syncedAt
        all[0].clock.advance(120_000)
        await network.cutNextConnections(afterFrames: [2])
        await all[0].node.syncDevices()
        let after = await all[0].node.current.syncedAt
        XCTAssertEqual(after, first)
        await all[0].node.syncDevices()
        let later = await all[0].node.current.syncedAt
        XCTAssertNotEqual(later, first)
        await close(all)
    }

    func testAChangeThatCouldNotBeSavedIsReportedUntilItIs() async throws {
        let all = try await devices(["A", "B"])
        try await pair(all[0], all[1], .ownDevice)
        await all[0].node.syncDevices()
        let vault = all[0].root.appendingPathComponent("vault").path
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: vault)
        try await all[1].node.rename("Renamed")
        await all[0].node.syncDevices()
        let unsaved = try await all[0].wait("unsaved change") { $0.hasUnsavedChanges }
        XCTAssertEqual(unsaved.devices.map(\.label), ["Renamed"])
        try FileManager.default.setAttributes([.posixPermissions: 0o700], ofItemAtPath: vault)
        _ = try await all[0].wait("saved change") { !$0.hasUnsavedChanges }
        try await all[0].restart()
        let devices = await all[0].node.current.devices
        XCTAssertEqual(devices.map(\.label), ["Renamed"])
        await close(all)
    }

    func testReceivedFilesMoveToTheChosenFolderAndSurviveAReset() async throws {
        let folder = temporaryFolder()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let all = try await devices(["A", "B"])
        try await pair(all[0], all[1], .contact)
        await all[1].node.setSavingFolder(folder)
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        for text in ["one", "two"] {
            let id = try await all[0].node.send([try await all[0].file("note.txt", Data(text.utf8))], to: peer.id)
            _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
            await all[1].node.answerOffer(accept: true)
            _ = try await all[0].wait("sent") { $0.transfers.first { $0.id == id }?.status == .done }
            _ = try await all[1].wait("received") { $0.transfers.first?.status == .done && $0.offerQuestion == nil }
        }
        let inside = await all[1].node.receivedFiles()
        XCTAssertTrue(inside.isEmpty)
        await all[1].node.wipe()
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: folder.path).sorted(), ["note (1).txt", "note.txt"])
        XCTAssertEqual(try Data(contentsOf: folder.appendingPathComponent("note.txt")), Data("one".utf8))
        await close(all)
    }

    func testAMissingFolderKeepsFilesInsideTheApp() async throws {
        let all = try await devices(["A", "B"])
        try await pair(all[0], all[1], .contact)
        await all[1].node.setSavingFolder(temporaryFolder())
        let peer = try await XCTUnwrapAsync(all[0].node.current.devices.first)
        try await all[0].node.send([try await all[0].file("note.txt", Data("one".utf8))], to: peer.id)
        _ = try await all[1].wait("offer") { $0.offerQuestion != nil }
        await all[1].node.answerOffer(accept: true)
        _ = try await all[1].wait("received") { $0.transfers.first?.status == .done }
        let inside = await all[1].node.receivedFiles()
        XCTAssertEqual(inside.map(\.path), ["note.txt"])
        await close(all)
    }

    func testBusyCoversEverythingThatNeedsTheConnection() {
        let now = Date(timeIntervalSince1970: 1_000_000)
        var snapshot = NodeSnapshot()
        XCTAssertFalse(snapshot.isBusy(at: now))
        snapshot.invite = InviteSummary(code: "", kind: .contact, expiresAt: now.addingTimeInterval(1))
        XCTAssertTrue(snapshot.isBusy(at: now))
        XCTAssertFalse(snapshot.isBusy(at: now.addingTimeInterval(1)))
        snapshot = NodeSnapshot()
        snapshot.transfers = [TransferSummary(
            id: UUID(), direction: .outgoing, peerLabel: "", firstName: "", fileCount: 1, totalBytes: 1, status: .resuming
        )]
        XCTAssertTrue(snapshot.isBusy(at: now))
        snapshot.transfers[0].status = .done
        XCTAssertFalse(snapshot.isBusy(at: now))
        snapshot.pairing = .connecting
        XCTAssertTrue(snapshot.isBusy(at: now))
    }
}
