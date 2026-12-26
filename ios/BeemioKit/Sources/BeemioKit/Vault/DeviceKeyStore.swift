import Foundation
import StadeCrypto
import StadeSecurity

public protocol DeviceKeyStore: Sendable {
    func create() throws -> SecretBytes
    func load() throws -> SecretBytes?
    func delete() throws
}

public struct KeychainDeviceKeyStore: DeviceKeyStore {
    private static let account = "device-key"
    private let store: KeychainStore

    public init(namespace: KeychainNamespace, purpose: String = "vault") {
        store = KeychainStore(namespace: namespace, purpose: purpose)
    }

    public func create() throws -> SecretBytes {
        let key = try BeemioCrypto.randomKey()
        try key.withData { try store.write($0, account: Self.account, protection: .whileUnlocked) }
        return key
    }

    public func load() throws -> SecretBytes? {
        guard var bytes = try store.read(account: Self.account) else { return nil }
        return SecretBytes(consuming: &bytes)
    }

    public func delete() throws {
        try store.delete(account: Self.account)
    }
}
