import Foundation
import StadeCrypto
import StadeStorage

public enum UnlockResult: Equatable, Sendable {
    case success
    case wrong(lockoutUntil: Int64)
    case lockedOut(until: Int64)
    case wiped
    case deviceKeyMissing
    case notSetUp
    case damaged
    case pinRequired
    case biometricRejected
    case storageUnavailable
}

public enum VaultPresence: Equatable, Sendable {
    case absent
    case present
    case unreadable
}

enum VaultFailure: Error, Equatable, Sendable {
    case locked
    case damaged
    case pinRejected
}

final class DeviceVault {
    static let pinRequiredAfter: Int64 = 72 * 3600 * 1000
    static let interactive = Argon2Parameters(memoryKib: 19 * 1024, iterations: 2, parallelism: 1)

    private struct Kdf: Codable {
        let memoryKib: Int
        let iterations: Int
        let parallelism: Int
        let salt: String

        var parameters: Argon2Parameters {
            Argon2Parameters(memoryKib: memoryKib, iterations: iterations, parallelism: parallelism)
        }
    }

    private struct Sealed: Codable {
        let nonce: String
        let ciphertext: String
    }

    private struct Duress: Codable {
        let kdf: Kdf
        let tag: String
    }

    private struct Biometric: Codable {
        let salt: String
        let wrappedDek: Sealed
    }

    private struct Metadata: Codable {
        var version = 1
        var deviceKey = "ios-keychain"
        var kdf: Kdf
        var wrappedDek: Sealed
        var duress: Duress?
        var failedAttempts = 0
        var lockoutUntilMillis: Int64 = 0
        var biometric: Biometric?
        var lastPinUnlockMillis: Int64 = 0
    }

    private static let keyAssociated = Data("beemio-dek-v1".utf8)
    private static let stateAssociated = Data("beemio-state-v1".utf8)
    private static let biometricAssociated = Data("beemio-dek-bio-v1".utf8)

    private let directory: ProtectedDirectory
    private let deviceKeys: any DeviceKeyStore
    private let parameters: Argon2Parameters
    private let clock: @Sendable () -> Int64
    private var dataKey: SecretBytes?

    private var metadataFile: URL { directory.file("vault.meta") }
    private var stateFile: URL { directory.file("vault.bin") }

    init(
        directory: ProtectedDirectory,
        deviceKeys: any DeviceKeyStore,
        parameters: Argon2Parameters = DeviceVault.interactive,
        clock: @escaping @Sendable () -> Int64
    ) {
        self.directory = directory
        self.deviceKeys = deviceKeys
        self.parameters = parameters
        self.clock = clock
    }

    var presence: VaultPresence {
        guard FileManager.default.fileExists(atPath: metadataFile.path) else { return .absent }
        return readMetadata() == nil ? .unreadable : .present
    }

    var isUnlocked: Bool { dataKey != nil }
    var lockoutUntil: Int64 { readSettledMetadata()?.lockoutUntilMillis ?? 0 }
    var hasDuressPin: Bool { readMetadata()?.duress != nil }
    var hasBiometric: Bool { readMetadata()?.biometric != nil }

    func setUp(pin: String) throws {
        guard PinRules.problem(with: pin) == nil else { throw VaultFailure.pinRejected }
        guard presence == .absent else { throw VaultFailure.damaged }
        try deviceKeys.delete()
        let device = try deviceKeys.create()
        let key = try BeemioCrypto.randomKey()
        let kdf = try freshKdf()
        try? FileManager.default.removeItem(at: stateFile)
        try write(Metadata(
            kdf: kdf,
            wrappedDek: try seal(try stretched(device, pin, kdf, info: "beemio vault wrap v1"), key, Self.keyAssociated),
            lastPinUnlockMillis: clock()
        ))
        dataKey = key
    }

    func unlock(pin: String) throws -> UnlockResult {
        guard var metadata = readSettledMetadata() else { return presence == .absent ? .notSetUp : .damaged }
        guard metadata.lockoutUntilMillis <= clock() else { return .lockedOut(until: metadata.lockoutUntilMillis) }
        guard let device = try deviceKeys.load() else { return .deviceKeyMissing }
        if let duress = metadata.duress, try matches(duress, device, pin) {
            wipe()
            return .wiped
        }
        guard let key = try verify(&metadata, device, pin) else { return .wrong(lockoutUntil: metadata.lockoutUntilMillis) }
        metadata.lastPinUnlockMillis = clock()
        try write(metadata)
        dataKey = key
        return .success
    }

    func unlock(biometricSecret: SecretBytes) throws -> UnlockResult {
        guard let metadata = readSettledMetadata() else { return presence == .absent ? .notSetUp : .damaged }
        guard metadata.lockoutUntilMillis <= clock() else { return .lockedOut(until: metadata.lockoutUntilMillis) }
        guard let biometric = metadata.biometric, let salt = Data(hexadecimal: biometric.salt) else { return .biometricRejected }
        let elapsed = clock() - metadata.lastPinUnlockMillis
        guard (0...Self.pinRequiredAfter).contains(elapsed) else { return .pinRequired }
        guard let device = try deviceKeys.load() else { return .deviceKeyMissing }
        let wrap = try BeemioCrypto.deriveKey(try BeemioCrypto.joined(device, biometricSecret), salt: salt, info: "beemio vault bio v1")
        guard var opened = open(wrap, biometric.wrappedDek, Self.biometricAssociated) else { return .biometricRejected }
        dataKey = SecretBytes(consuming: &opened)
        return .success
    }

    func lock() {
        dataKey?.erase()
        dataKey = nil
    }

    func changePin(current: String, new: String) throws -> PinProblem? {
        try afterVerifying(current, new) { metadata, device, key in
            if let duress = metadata.duress, try matches(duress, device, new) { return .sameAsPin }
            let kdf = try freshKdf()
            metadata.wrappedDek = try seal(try stretched(device, new, kdf, info: "beemio vault wrap v1"), key, Self.keyAssociated)
            metadata.kdf = kdf
            return nil
        }
    }

    func setDuressPin(current: String, duress: String) throws -> PinProblem? {
        if current == duress { return .sameAsPin }
        return try afterVerifying(current, duress) { metadata, device, _ in
            let kdf = try freshKdf()
            metadata.duress = Duress(kdf: kdf, tag: try stretched(device, duress, kdf, info: "beemio duress v1").withData(\.hexadecimal))
            return nil
        }
    }

    func clearDuressPin() throws {
        guard dataKey != nil else { throw VaultFailure.locked }
        guard var metadata = readMetadata() else { throw VaultFailure.damaged }
        metadata.duress = nil
        try write(metadata)
    }

    func enableBiometric(secret: SecretBytes) throws {
        guard let dataKey else { throw VaultFailure.locked }
        guard var metadata = readMetadata(), let device = try deviceKeys.load() else { throw VaultFailure.damaged }
        let salt = try CoreCrypto.randomBytes(16)
        let wrap = try BeemioCrypto.deriveKey(try BeemioCrypto.joined(device, secret), salt: salt, info: "beemio vault bio v1")
        metadata.biometric = Biometric(salt: salt.hexadecimal, wrappedDek: try seal(wrap, dataKey, Self.biometricAssociated))
        try write(metadata)
    }

    func disableBiometric() throws {
        guard var metadata = readMetadata(), metadata.biometric != nil else { return }
        metadata.biometric = nil
        try write(metadata)
    }

    func derivedKey(_ info: String) throws -> SecretBytes {
        guard let dataKey else { throw VaultFailure.locked }
        return try BeemioCrypto.deriveKey(dataKey, info: info)
    }

    func writeState(_ plain: Data) throws {
        guard let dataKey else { throw VaultFailure.locked }
        let sealed = try seal(dataKey, plain, Self.stateAssociated)
        try replace(stateFile, try JSONEncoder().encode(sealed))
    }

    func readState() throws -> Data? {
        guard let dataKey else { throw VaultFailure.locked }
        guard FileManager.default.fileExists(atPath: stateFile.path) else { return nil }
        let contents = try Data(contentsOf: stateFile)
        guard let sealed = try? JSONDecoder().decode(Sealed.self, from: contents),
              let plain = open(dataKey, sealed, Self.stateAssociated)
        else { throw VaultFailure.damaged }
        return plain
    }

    func wipe() {
        lock()
        try? deviceKeys.delete()
        for file in [stateFile, metadataFile] {
            _ = DurableFile.overwriteWithZeros(file)
            try? FileManager.default.removeItem(at: file)
        }
    }

    private func afterVerifying(
        _ current: String,
        _ replacement: String,
        _ change: (inout Metadata, SecretBytes, SecretBytes) throws -> PinProblem?
    ) throws -> PinProblem? {
        if let problem = PinRules.problem(with: replacement) { return problem }
        guard var metadata = readSettledMetadata(), let device = try deviceKeys.load() else { return .unavailable }
        guard metadata.lockoutUntilMillis <= clock() else { return .lockedOut }
        guard let key = try verify(&metadata, device, current) else { return .wrongPin }
        if let problem = try change(&metadata, device, key) { return problem }
        try write(metadata)
        return nil
    }

    private func verify(_ metadata: inout Metadata, _ device: SecretBytes, _ pin: String) throws -> SecretBytes? {
        metadata.failedAttempts += 1
        let wait = PinRules.lockoutSeconds(afterFailures: metadata.failedAttempts)
        metadata.lockoutUntilMillis = wait > 0 ? clock() + wait * 1000 : 0
        try write(metadata)
        let wrap = try stretched(device, pin, metadata.kdf, info: "beemio vault wrap v1")
        guard var opened = open(wrap, metadata.wrappedDek, Self.keyAssociated) else { return nil }
        metadata.failedAttempts = 0
        metadata.lockoutUntilMillis = 0
        try write(metadata)
        return SecretBytes(consuming: &opened)
    }

    private func matches(_ duress: Duress, _ device: SecretBytes, _ pin: String) throws -> Bool {
        guard let expected = Data(hexadecimal: duress.tag) else { return false }
        return try stretched(device, pin, duress.kdf, info: "beemio duress v1").withData { ConstantTime.equals($0, expected) }
    }

    private func freshKdf() throws -> Kdf {
        Kdf(
            memoryKib: parameters.memoryKib,
            iterations: parameters.iterations,
            parallelism: parameters.parallelism,
            salt: try CoreCrypto.randomBytes(16).hexadecimal
        )
    }

    private func stretched(_ device: SecretBytes, _ pin: String, _ kdf: Kdf, info: String) throws -> SecretBytes {
        guard let salt = Data(hexadecimal: kdf.salt) else { throw VaultFailure.damaged }
        var password = Data(pin.utf8)
        defer { password.erase() }
        let output = try CoreCrypto.argon2id(password: password, salt: salt, parameters: kdf.parameters)
        return try BeemioCrypto.deriveKey(try BeemioCrypto.joined(device, output), salt: salt, info: info)
    }

    private func seal(_ key: SecretBytes, _ secret: SecretBytes, _ associated: Data) throws -> Sealed {
        try secret.withData { try seal(key, $0, associated) }
    }

    private func seal(_ key: SecretBytes, _ plain: Data, _ associated: Data) throws -> Sealed {
        let nonce = try CoreCrypto.randomBytes(BeemioCrypto.nonceLength)
        return Sealed(nonce: nonce.hexadecimal, ciphertext: try BeemioCrypto.seal(key, nonce: nonce, plain, associated).hexadecimal)
    }

    private func open(_ key: SecretBytes, _ sealed: Sealed, _ associated: Data) -> Data? {
        guard let nonce = Data(hexadecimal: sealed.nonce), let ciphertext = Data(hexadecimal: sealed.ciphertext) else { return nil }
        return BeemioCrypto.open(key, nonce: nonce, ciphertext, associated)
    }

    private func readSettledMetadata() -> Metadata? {
        guard var metadata = readMetadata() else { return nil }
        let longest = clock() + PinRules.lockoutSeconds(afterFailures: metadata.failedAttempts) * 1000
        if metadata.lockoutUntilMillis > longest {
            metadata.lockoutUntilMillis = longest
            try? write(metadata)
        }
        return metadata
    }

    private func readMetadata() -> Metadata? {
        guard let contents = try? Data(contentsOf: metadataFile),
              let metadata = try? JSONDecoder().decode(Metadata.self, from: contents), metadata.version == 1
        else { return nil }
        return metadata
    }

    private func write(_ metadata: Metadata) throws {
        try replace(metadataFile, try JSONEncoder().encode(metadata))
    }

    private func replace(_ file: URL, _ contents: Data) throws {
        try DurableFile.replace(file, with: contents, temporary: directory.file("." + UUID().uuidString + ".tmp"))
    }
}
