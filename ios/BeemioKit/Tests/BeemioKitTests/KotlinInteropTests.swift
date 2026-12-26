#if os(macOS)
import BeemioTesting
import Foundation
import Network
import StadeCrypto
import XCTest
@testable import BeemioKit

private final class Pending: @unchecked Sendable {
    private let lock = NSLock()
    private var waiter: CheckedContinuation<Data?, Never>?
    private var result: Data??

    func finish(_ value: Data?) {
        lock.lock()
        guard result == nil else { return lock.unlock() }
        result = .some(value)
        let waiter = waiter
        lock.unlock()
        waiter?.resume(returning: value)
    }

    func wait() async -> Data? {
        await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                lock.lock()
                if let result {
                    lock.unlock()
                    continuation.resume(returning: result)
                } else {
                    waiter = continuation
                    lock.unlock()
                }
            }
        } onCancel: {
            finish(nil)
        }
    }
}

private final class SocketConnection: BeemioKit.Connection, @unchecked Sendable {
    private let raw: NWConnection

    init(_ raw: NWConnection) {
        self.raw = raw
        raw.start(queue: .global())
    }

    func send(_ frame: Data) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, any Error>) in
            raw.send(content: bigEndianBytes(UInt64(frame.count)).suffix(4) + frame, completion: .contentProcessed { error in
                if error == nil { continuation.resume() } else { continuation.resume(throwing: TransportFailure.connectionLost) }
            })
        }
    }

    func receive() async throws -> Data? {
        guard let header = await read(4) else { return nil }
        let length = header.reduce(0) { $0 << 8 | Int($1) }
        guard length <= 2 << 20 else { throw ProtocolFailure("frame too large") }
        return await read(length)
    }

    func close() async { raw.cancel() }

    private func read(_ count: Int) async -> Data? {
        let pending = Pending()
        raw.receive(minimumIncompleteLength: count, maximumLength: count) { data, _, _, _ in
            pending.finish(data?.count == count ? data : nil)
        }
        return await pending.wait()
    }
}

private actor LocalNetwork: BeemioTransport {
    nonisolated let availability = TransportAvailability.ready
    private let registry: URL
    private var listener: NWListener?
    private var live = [SocketConnection]()
    private var isReachable = true

    init(registry: URL) {
        self.registry = registry
    }

    func setReachable(_ reachable: Bool) async {
        isReachable = reachable
        guard !reachable else { return }
        for connection in live { await connection.close() }
        live.removeAll()
    }

    private func admit(_ raw: NWConnection) -> SocketConnection? {
        guard isReachable else {
            raw.cancel()
            return nil
        }
        let connection = SocketConnection(raw)
        live.append(connection)
        return connection
    }

    func listen(as identity: OnionIdentity) async throws -> AsyncStream<any BeemioKit.Connection> {
        let listener = try NWListener(using: .tcp, on: .any)
        self.listener = listener
        let (stream, output) = AsyncStream.makeStream(of: (any BeemioKit.Connection).self)
        listener.newConnectionHandler = { raw in
            Task { if let connection = await self.admit(raw) { output.yield(connection) } }
        }
        let (states, state) = AsyncStream.makeStream(of: NWListener.State.self)
        listener.stateUpdateHandler = { state.yield($0) }
        listener.start(queue: .global())
        for await next in states {
            if case .ready = next { break }
            if case .failed = next { throw TransportFailure.unreachable }
        }
        try String(listener.port!.rawValue).write(to: registry.appendingPathComponent(identity.address), atomically: true, encoding: .utf8)
        return stream
    }

    func dial(onionKey: Data) async throws -> any BeemioKit.Connection {
        let file = registry.appendingPathComponent(try OnionAddress.address(publicKey: onionKey))
        guard let text = try? String(contentsOf: file, encoding: .utf8), let port = NWEndpoint.Port(text),
              let connection = admit(NWConnection(host: "127.0.0.1", port: port, using: .tcp))
        else { throw TransportFailure.unreachable }
        return connection
    }

    func openPrivateService(authorizedClient: Data) async throws -> PrivateService { throw TransportFailure.notIncluded }
    func dialPrivateService(onionKey: Data, authorization: SecretBytes) async throws -> any BeemioKit.Connection {
        throw TransportFailure.notIncluded
    }

    func stop() async {
        listener?.cancel()
        listener = nil
    }
}

private final class KotlinNode: @unchecked Sendable {
    private let process = Process()
    private let input = Pipe()
    private let output = Pipe()
    private var buffered = Data()

    init(java: String, classpath: String, root: URL, registry: URL) throws {
        process.executableURL = URL(fileURLWithPath: java)
        process.arguments = ["-cp", classpath, "dev.stade.beemio.interop.LoopbackNodeKt", root.path, registry.path]
        process.standardInput = input
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        try process.run()
    }

    private func line() -> String? {
        while true {
            if let end = buffered.firstIndex(of: 0x0A) {
                let text = String(decoding: buffered[buffered.startIndex..<end], as: UTF8.self)
                buffered = Data(buffered[buffered.index(after: end)...])
                return text
            }
            let more = output.fileHandleForReading.availableData
            if more.isEmpty { return nil }
            buffered += more
        }
    }

    private func answer() -> String {
        while let text = line() {
            let isStatus = ["Preparing", "Waiting", "Transferring", "Resuming", "Done", "Declined", "Cancelled", "Failed", "None"].contains(text)
            if isStatus || ["ready", "ok", "true", "false"].contains(text) || text.hasPrefix("timeout") || Int(text) != nil { return text }
        }
        return "stopped"
    }

    func waitUntilReady() async -> String {
        await Task.detached { self.answer() }.value
    }

    func ask(_ command: String) async -> String {
        await Task.detached {
            self.input.fileHandleForWriting.write(Data((command + "\n").utf8))
            return self.answer()
        }.value
    }

    func stop() async {
        process.terminate()
        while process.isRunning { try? await Task.sleep(for: .milliseconds(10)) }
    }
}

final class KotlinInteropTests: XCTestCase {
    private struct Pair {
        let node: BeemioNode
        let network: LocalNetwork
        let kotlin: KotlinNode
        let root: URL

        func close() async {
            await node.lock()
            await kotlin.stop()
            try? FileManager.default.removeItem(at: root)
        }
    }

    private func pair() async throws -> Pair {
        let environment = ProcessInfo.processInfo.environment
        guard let java = environment["BEEMIO_JAVA"], let list = environment["BEEMIO_KOTLIN_CLASSPATH"] else {
            throw XCTSkip("BEEMIO_JAVA and BEEMIO_KOTLIN_CLASSPATH are not set")
        }
        let root = temporaryFolder()
        let registry = root.appendingPathComponent("registry")
        try FileManager.default.createDirectory(at: registry, withIntermediateDirectories: true)
        let kotlin = try KotlinNode(java: java, classpath: try String(contentsOfFile: list, encoding: .utf8), root: root, registry: registry)
        let ready = await kotlin.waitUntilReady()
        XCTAssertEqual(ready, "ready")
        let network = LocalNetwork(registry: registry)
        var policy = NodePolicy()
        policy.retryDelay = { _ in .milliseconds(200) }
        let node = try BeemioNode(root: root.appendingPathComponent("swift"), deviceKeys: MemoryDeviceKeys(), transport: network, policy: policy)
        try await node.create(label: "Swift", pin: Pins().main)
        let pair = Pair(node: node, network: network, kotlin: kotlin, root: root)
        let invite = try await node.createInvite(.contact)
        async let answer = kotlin.ask("pair " + invite.code)
        _ = try await wait(node, "code") { $0.pairingQuestion != nil }
        await node.answerPairing(matches: true)
        let paired = await answer
        XCTAssertEqual(paired, "ok")
        _ = try await wait(node, "device") { $0.devices.map(\.label) == ["Released"] }
        return pair
    }

    private func wait(_ node: BeemioNode, _ what: String, line: UInt = #line, _ condition: (NodeSnapshot) -> Bool) async throws -> NodeSnapshot {
        let limit = ContinuousClock.now + .seconds(60)
        while ContinuousClock.now < limit {
            let snapshot = await node.current
            if condition(snapshot) { return snapshot }
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTFail("timed out waiting for \(what)", line: line)
        throw TransportFailure.unreachable
    }

    private func send(_ size: Int, _ pair: Pair) async throws -> (UUID, Data) {
        let contents = try CoreCrypto.randomBytes(size)
        let source = pair.root.appendingPathComponent("photo.jpg")
        try contents.write(to: source)
        let item = try await pair.node.importFile(source, named: "photo.jpg")
        let device = try await XCTUnwrapAsync(pair.node.current.devices.first)
        return (try await pair.node.send([item], to: device.id), contents)
    }

    func testFilesTravelBothWaysBetweenSwiftAndKotlin() async throws {
        let pair = try await pair()
        let (_, contents) = try await send(3_000_000, pair)
        let accepted = await pair.kotlin.ask("accept")
        XCTAssertEqual(accepted, "ok")
        _ = try await wait(pair.node, "sent") { $0.transfers.first?.status == .done }
        let done = await pair.kotlin.ask("wait Done 20000")
        XCTAssertEqual(done, "ok")
        let saved = pair.root.appendingPathComponent("Released/downloads/photo.jpg")
        XCTAssertEqual(try Data(contentsOf: saved), contents)

        let started = await pair.kotlin.ask("send 20 1")
        XCTAssertEqual(started, "ok")
        _ = try await wait(pair.node, "offer") { $0.offerQuestion != nil }
        await pair.node.answerOffer(accept: true)
        let sent = await pair.kotlin.ask("wait Done 20000")
        XCTAssertEqual(sent, "ok")
        _ = try await wait(pair.node, "received") { $0.transfers.first?.status == .done }
        let files = await pair.node.receivedFiles()
        XCTAssertEqual(files.map(\.path), ["film.bin"])
        await pair.close()
    }

    func testAnInterruptedTransferResumesAgainstKotlin() async throws {
        let pair = try await pair()
        let started = await pair.kotlin.ask("send 150 10")
        XCTAssertEqual(started, "ok")
        _ = try await wait(pair.node, "offer") { $0.offerQuestion != nil }
        await pair.node.answerOffer(accept: true)
        _ = try await wait(pair.node, "some bytes") { ($0.transfers.first?.bytesDone ?? 0) > 200_000 }
        await pair.network.setReachable(false)
        _ = try await wait(pair.node, "resuming") { $0.transfers.first?.status == .resuming }
        await pair.network.setReachable(true)
        let sent = await pair.kotlin.ask("wait Done 60000")
        XCTAssertEqual(sent, "ok")
        let end = try await wait(pair.node, "received") { $0.transfers.first?.status == .done }
        XCTAssertEqual(end.transfers.count, 1)
        await pair.close()
    }

    func testCancelsReachKotlinEvenAfterAnInterruption() async throws {
        for isSender in [true, false] {
            let pair = try await pair()
            if isSender {
                _ = try await send(80_000_000, pair)
                let accepted = await pair.kotlin.ask("accept")
                XCTAssertEqual(accepted, "ok")
            } else {
                let started = await pair.kotlin.ask("send 150 10")
                XCTAssertEqual(started, "ok")
                _ = try await wait(pair.node, "offer") { $0.offerQuestion != nil }
                await pair.node.answerOffer(accept: true)
            }
            let running = try await wait(pair.node, "some bytes") { ($0.transfers.first?.bytesDone ?? 0) > 200_000 }
            await pair.network.setReachable(false)
            _ = try await wait(pair.node, "resuming") { $0.transfers.first?.status == .resuming }
            await pair.node.cancel(transfer: running.transfers[0].id)
            _ = try await wait(pair.node, "cancelled") { $0.transfers.first?.status == .cancelled }
            await pair.network.setReachable(true)
            let cancelled = await pair.kotlin.ask("wait Cancelled 60000")
            XCTAssertEqual(cancelled, "ok")
            let staged = await pair.kotlin.ask("staged")
            XCTAssertEqual(staged, "0")
            let count = await pair.kotlin.ask("count")
            XCTAssertEqual(count, "1")
            await pair.close()
        }
    }
}
#endif
