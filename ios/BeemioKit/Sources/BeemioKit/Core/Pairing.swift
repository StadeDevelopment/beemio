import Foundation
import StadeCrypto

struct DeviceInfo: Sendable {
    let label: String
    let platform: String
    let onionKey: Data
}

public struct Peer: Sendable {
    public let identity: PublicIdentity
    public let label: String
    public let platform: String
    public let kind: PairKind
    let onionKey: Data
    let psk: SecretBytes
    public let pairedAt: Int64
}

enum PairingOutcome: Sendable {
    case paired(Peer)
    case declined
    case peerDeclined
    case timedOut
}

struct PairingPrompt: Sendable {
    let code: String
    let peerLabel: String
    let peerId: String
}

struct PairingSession: Sendable {
    private static let informationTag: UInt8 = 0x10
    private static let confirmationTag: UInt8 = 0x11
    var informationTimeout = Duration.seconds(30)
    var confirmationTimeout = Duration.seconds(180)

    static func trustedPsk(channelBinding: SecretBytes) throws -> SecretBytes {
        try BeemioCrypto.deriveKey(channelBinding, info: "beemio trusted psk v1")
    }

    static func information(_ device: DeviceInfo) throws -> Data {
        var writer = ByteWriter()
        writer.u8(informationTag)
        try writer.text(DeviceLabel.outgoing(device.label))
        try writer.text(DeviceLabel.platform(device.platform))
        writer.bytes(device.onionKey)
        return writer.data
    }

    static func readInformation(_ bytes: Data) throws -> DeviceInfo {
        var reader = ByteReader(bytes)
        try require(try reader.u8() == informationTag, "expected pairing info")
        let label = try reader.shortBytes()
        try require(label.count <= DeviceLabel.pairingByteLimit, "label too long")
        let platform = DeviceLabel.platform(try reader.text())
        let onionKey = try reader.bytes(OnionAddress.keyLength)
        try reader.end()
        return DeviceInfo(label: DeviceLabel.incoming(label), platform: platform, onionKey: onionKey)
    }

    func run(
        _ channel: SecureChannel,
        kind: PairKind,
        device: DeviceInfo,
        now: Int64,
        confirm: @Sendable (PairingPrompt) async -> Bool
    ) async throws -> PairingOutcome {
        try require(channel.mode == .pairing, "channel is not a pairing channel")
        try await channel.send(Self.information(device))
        guard let received = try await withDeadline(informationTimeout, { try await channel.receive() }) ?? nil else { return .timedOut }
        let other = try Self.readInformation(received)

        let prompt = PairingPrompt(
            code: try ShortAuthentication.code(channelBinding: channel.channelBinding),
            peerLabel: other.label,
            peerId: channel.peer.beemId
        )
        let matches = await confirm(prompt)
        let sending = await Result.capturing { try await channel.send(Data([Self.confirmationTag, matches ? 1 : 0])) }
        guard matches else { return .declined }

        guard let answer = try await withDeadline(confirmationTimeout, { try await channel.receive() }) ?? nil else {
            try sending.get()
            return .timedOut
        }
        try require(answer.count == 2 && answer.first == Self.confirmationTag, "expected pairing confirmation")
        guard answer.last == 1 else { return .peerDeclined }
        try sending.get()

        return .paired(Peer(
            identity: channel.peer,
            label: other.label,
            platform: other.platform,
            kind: kind,
            onionKey: other.onionKey,
            psk: try Self.trustedPsk(channelBinding: channel.channelBinding),
            pairedAt: now
        ))
    }
}

private extension Result where Success == Void, Failure == any Error {
    static func capturing(_ operation: () async throws -> Void) async -> Self {
        do {
            return .success(try await operation())
        } catch {
            return .failure(error)
        }
    }
}
