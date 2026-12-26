import Foundation

public struct DeviceSummary: Equatable, Hashable, Identifiable, Sendable {
    public let id: Data
    public let beemId: String
    public let label: String
    public let platform: String
    public let kind: PairKind
    public let isDirect: Bool
    public let pairedAt: Date
}

public struct InviteSummary: Equatable, Sendable {
    public let code: String
    public let kind: PairKind
    public let expiresAt: Date
}

public enum PairingProblem: Equatable, Sendable {
    case invalidCode
    case beamLink
    case expiredCode
    case ownCode
    case transportMissing
    case unreachable
    case declined
    case timedOut
    case removedDevice
    case rejected
}

public enum PairingStatus: Equatable, Sendable {
    case connecting
    case paired(label: String)
    case failed(PairingProblem)
}

public struct PairingQuestion: Equatable, Sendable {
    public let code: String
    public let peerLabel: String
    public let peerId: String
}

public struct OfferedFile: Equatable, Hashable, Sendable {
    public let path: String
    public let size: Int64
    public let isRisky: Bool
}

public struct OfferQuestion: Equatable, Sendable {
    public let transfer: UUID
    public let peerLabel: String
    public let peerId: String
    public let files: [OfferedFile]
    public let totalBytes: Int64
    public let note: String
}

public enum TransferDirection: Equatable, Sendable {
    case incoming
    case outgoing
}

public enum TransferStatus: Equatable, Sendable {
    case preparing
    case waiting
    case transferring
    case resuming
    case done
    case declined
    case cancelled
    case failed

    public var isActive: Bool {
        switch self {
        case .preparing, .waiting, .transferring, .resuming: true
        case .done, .declined, .cancelled, .failed: false
        }
    }
}

public enum TransferRoute: Equatable, Sendable {
    case tor
    case local
}

public struct TransferSummary: Equatable, Identifiable, Sendable {
    public let id: UUID
    public let direction: TransferDirection
    public let peerLabel: String
    public let firstName: String
    public let fileCount: Int
    public var totalBytes: Int64
    public var bytesDone: Int64 = 0
    public var status: TransferStatus
    public var route = TransferRoute.tor
    public var isUnreachable = false
}

public enum BeamLifetime: Int64, CaseIterable, Sendable {
    case tenMinutes = 600
    case oneHour = 3600
    case oneDay = 86_400
}

public enum BeamPhase: Equatable, Sendable {
    case preparing
    case ready
    case sending
    case done
    case expired
    case cancelled
    case failed

    public var isActive: Bool {
        switch self {
        case .preparing, .ready, .sending: true
        case .done, .expired, .cancelled, .failed: false
        }
    }
}

public struct BeamSummary: Equatable, Sendable {
    public internal(set) var code: String?
    public let expiresAt: Date
    public internal(set) var phase: BeamPhase
    public let fileCount: Int
    public let totalBytes: Int64
    public internal(set) var needsRetry = false
}

public enum BeamProblem: Equatable, Sendable {
    case invalidLink
    case pairingCode
    case expiredLink
    case transportMissing
    case unreachable
    case rejected
}

public enum BeamOpening: Equatable, Sendable {
    case connecting
    case connected
    case failed(BeamProblem)
}

public struct ReceivedText: Equatable, Identifiable, Sendable {
    public let id: UUID
    public let peerLabel: String
    public let text: String
}

public struct NodeSnapshot: Equatable, Sendable {
    public var beemId = ""
    public var fingerprint = Data()
    public var label = ""
    public var devices = [DeviceSummary]()
    public var invite: InviteSummary?
    public var pairing: PairingStatus?
    public var pairingQuestion: PairingQuestion?
    public var offerQuestion: OfferQuestion?
    public var transfers = [TransferSummary]()
    public var beam: BeamSummary?
    public var beamOpening: BeamOpening?
    public var texts = [ReceivedText]()
    public var transport = TransportAvailability.notIncluded
    public var connection = TransportState.off
    public var wasRemovedFromRing = false
    public var hasDuressPin = false
    public var hasBiometric = false
    public var hasUnsavedChanges = false
    public var syncedAt: Date?

    public init() {}

    public func isBusy(at date: Date) -> Bool {
        transfers.contains { $0.status.isActive } || beam?.phase.isActive == true || beamOpening == .connecting
            || offerQuestion != nil || pairingQuestion != nil || pairing == .connecting || invite.map { $0.expiresAt > date } == true
    }
}

public struct OutboxItem: Equatable, Hashable, Identifiable, Sendable {
    public let id: UUID
    public let path: String
    public let size: Int64
    public let isRisky: Bool
    let storedName: String
}

public struct ReceivedFile: Equatable, Hashable, Identifiable, Sendable {
    public let url: URL
    public let path: String
    public let size: Int64
    public let modifiedAt: Date
    public let isRisky: Bool

    public var id: String { path }
}
