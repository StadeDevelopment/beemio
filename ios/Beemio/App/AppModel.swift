import BeemioKit
import Foundation
import Observation
import StadeCrypto
import StadeSecurity
import StadeStorage
import StadeUI
import UIKit

@MainActor
@Observable
final class AppModel {
    enum Stage: Equatable {
        case loading
        case onboarding
        case locked
        case unlocked
        case damaged
        case unavailable
    }

    struct Toast: Equatable {
        let id = UUID()
        let text: String
    }

    private static let backgroundReserve: TimeInterval = 5

    private(set) var stage = Stage.loading
    private(set) var snapshot = NodeSnapshot()
    private(set) var received = [ReceivedFile]()
    private(set) var selection = [OutboxItem]()
    private(set) var busy = false
    private(set) var unlockProblem: TextKey?
    private(set) var lockoutUntil: Date?
    private(set) var suggestsBiometrics = false
    private(set) var hasBiometric = false
    private(set) var copies = 0
    private(set) var toast: Toast?
    private(set) var savingFolder: URL?
    var draft: String?
    var failure: TextKey?

    var language: StadeLanguage {
        didSet {
            preferences.language = language
            strings = BeemioResources.localizer(language)
        }
    }
    var theme: AppTheme { didSet { preferences.theme = theme } }
    var scramblesPad: Bool { didSet { preferences.scramblesPad = scramblesPad } }
    var autoLockSeconds: Int {
        didSet {
            preferences.autoLockSeconds = autoLockSeconds
            appLock.timeout = AutoLockTimeout(storedSeconds: autoLockSeconds)
        }
    }
    var usesLocalNetwork: Bool {
        didSet {
            preferences.usesLocalNetwork = usesLocalNetwork
            Task { [usesLocalNetwork] in await node?.setLocalNetwork(enabled: usesLocalNetwork) }
        }
    }
    private(set) var strings: Localizer

    @ObservationIgnored let shield: PrivacyShield
    @ObservationIgnored private let preferences: Preferences
    @ObservationIgnored private let biometrics: any BiometricVault
    @ObservationIgnored private let announcer: any Announcer
    @ObservationIgnored private let makeNode: @Sendable () throws -> BeemioNode
    @ObservationIgnored private var node: BeemioNode?
    @ObservationIgnored private var appLock: AppLock
    @ObservationIgnored private var started = false
    @ObservationIgnored private var lockWatcher: Task<Void, Never>?
    @ObservationIgnored private var follower: Task<Void, Never>?
    @ObservationIgnored private var locking: Task<Void, Never>?
    @ObservationIgnored private var sceneChange: Task<Void, Never>?
    @ObservationIgnored private var lingering: Task<Void, Never>?
    @ObservationIgnored private var isAway = false

    init(
        makeNode: (@Sendable () throws -> BeemioNode)? = nil,
        biometrics: (any BiometricVault)? = nil,
        announcer: (any Announcer)? = nil,
        defaults: UserDefaults = .standard,
        clock: LockClock = .system
    ) {
        let namespace = Self.keychain
        self.makeNode = makeNode ?? {
            let root = try ProtectedDirectory.applicationSupport(named: "Beemio").url
            return try BeemioNode(
                root: root, deviceKeys: KeychainDeviceKeyStore(namespace: namespace), transport: TorTransport(root: root)
            )
        }
        self.biometrics = biometrics ?? KeychainBiometricVault(namespace: namespace, account: "biometric-secret")
        self.announcer = announcer ?? NotificationAnnouncer()
        preferences = Preferences(defaults: defaults)
        language = preferences.language
        theme = preferences.theme
        scramblesPad = preferences.scramblesPad
        autoLockSeconds = preferences.autoLockSeconds
        usesLocalNetwork = preferences.usesLocalNetwork
        strings = BeemioResources.localizer(preferences.language)
        appLock = AppLock(timeout: AutoLockTimeout(storedSeconds: preferences.autoLockSeconds), clock: clock)
        shield = PrivacyShield { StadePrivacyCover(mark: BeemioMark.shape) }
        self.announcer.onAnswer = { [weak self] accept in
            Task { await self?.perform { await $0.answerOffer(accept: accept) } }
        }
    }

    static var keychain: KeychainNamespace {
        guard let identifier = Bundle.main.bundleIdentifier,
              let group = Bundle.main.object(forInfoDictionaryKey: "BeemioKeychainGroup") as? String,
              let namespace = try? KeychainNamespace(product: identifier, accessGroup: group)
        else { fatalError("BeemioKeychainGroup does not belong to this app") }
        return namespace
    }

    var isOnline: Bool { snapshot.transport == .ready }
    var canSend: Bool { snapshot.connection == .online && (!selection.isEmpty || hasDraft) }
    var hasDraft: Bool { draft.map { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } ?? false }

    func start() async {
        guard !started else { return }
        started = true
        while !UIApplication.shared.isProtectedDataAvailable {
            for await _ in NotificationCenter.default
                .notifications(named: UIApplication.protectedDataDidBecomeAvailableNotification).map({ _ in () }) { break }
        }
        await open()
    }

    func open() async {
        await locking?.value
        if node == nil {
            let makeNode = makeNode
            node = await Task.detached { try? makeNode() }.value
        }
        guard let node else {
            stage = .unavailable
            return
        }
        snapshot = await node.current
        switch await node.presence {
        case .absent:
            _ = biometrics.clear()
            hasBiometric = false
            stage = .onboarding
        case .unreadable: stage = .damaged
        case .present: await showLockScreen(suggestingBiometrics: true)
        }
    }

    func create(label: String, pin: String) async {
        guard let node, stage == .onboarding, let ticket = appLock.beginUnlock() else { return }
        busy = true
        defer { busy = false }
        do {
            try await node.create(label: label, pin: pin)
        } catch {
            _ = appLock.finishUnlock(ticket, succeeded: false)
            failure = .operationFailed
            return
        }
        guard appLock.finishUnlock(ticket, succeeded: true) else {
            await node.lock()
            await showLockScreen(suggestingBiometrics: false)
            return
        }
        await enter(node)
    }

    func unlock(pin: String) async {
        await attempt { try await $0.unlock(pin: pin) }
    }

    func unlockWithBiometrics() async {
        guard stage == .locked, !busy, canUseBiometrics else { return }
        suggestsBiometrics = false
        busy = true
        let outcome = await shield.suspended { await biometrics.retrieve(reason: strings(.biometricConfirm)) }
        busy = false
        switch outcome {
        case .success(let secret): await attempt { try await $0.unlock(biometricSecret: secret) }
        case .invalidated:
            await forgetBiometrics()
            unlockProblem = .biometricInvalidated
        case .failed: unlockProblem = .biometricFailed
        case .cancelled, .unavailable: break
        }
    }

    var biometricAvailability: BiometricAvailability { biometrics.availability() }

    var canUseBiometrics: Bool {
        guard hasBiometric, case .ready = biometrics.availability() else { return false }
        return true
    }

    func setBiometrics(_ enabled: Bool) async {
        guard enabled else { return await forgetBiometrics() }
        guard let node, stage == .unlocked, let bytes = try? CoreCrypto.randomBytes(32) else { return }
        let secret = SecretBytes(copying: bytes)
        defer { secret.erase() }
        switch await shield.suspended({ await biometrics.enroll(secret, reason: strings(.biometricConfirm)) }) {
        case .enrolled:
            do {
                try await node.enableBiometric(secret: secret)
                hasBiometric = true
            } catch {
                await forgetBiometrics()
                failure = .operationFailed
            }
        case .cancelled: break
        case .unavailable, .failed: failure = .biometricFailed
        }
    }

    func lockNow() {
        lock(suggestingBiometrics: false)
    }

    func enterBackground() {
        isAway = true
        guard stage == .unlocked, snapshot.isBusy(at: .now) else { return leave() }
        if appLock.timeout != .immediately { _ = appLock.enterBackground() }
        linger()
    }

    func enterForeground() {
        isAway = false
        lingering?.cancel()
        announcer.withdrawAll()
        if appLock.enterForeground() == .lock { lock(suggestingBiometrics: true) } else { followScene { await $0.resume() } }
    }

    func stopLingering() {
        guard let lingering, !lingering.isCancelled else { return }
        lingering.cancel()
        leave()
    }

    private func leave() {
        let transition = appLock.isForeground ? appLock.enterBackground() : .none
        if transition == .lock { lock(suggestingBiometrics: true) } else { followScene { await $0.suspend() } }
    }

    private func linger() {
        lingering?.cancel()
        let background = UIApplication.shared.beginBackgroundTask { [weak self] in self?.stopLingering() }
        lingering = Task { [weak self] in
            while !Task.isCancelled, let self, self.snapshot.isBusy(at: .now), self.hasBackgroundTime {
                try? await Task.sleep(for: .milliseconds(500))
            }
            if !Task.isCancelled { self?.finishLingering() }
            UIApplication.shared.endBackgroundTask(background)
        }
    }

    private func finishLingering() {
        lingering = nil
        if isAway { leave() }
    }

    private var hasBackgroundTime: Bool {
        let application = UIApplication.shared
        return application.isProtectedDataAvailable
            && (application.applicationState == .active || application.backgroundTimeRemaining > Self.backgroundReserve)
    }

    private func followScene(_ change: @escaping @Sendable (BeemioNode) async -> Void) {
        guard let node, stage == .unlocked else { return }
        let background = UIApplication.shared.beginBackgroundTask()
        let previous = sceneChange
        sceneChange = Task {
            await previous?.value
            await change(node)
            UIApplication.shared.endBackgroundTask(background)
        }
    }

    func recordActivity() {
        appLock.recordActivity()
    }

    func copy(_ value: String, expiresAfter seconds: TimeInterval? = nil) {
        SensitivePasteboard.copy(value, expiresAfter: seconds)
        copies += 1
    }

    func show(toast text: String) {
        toast = Toast(text: text)
    }

    func hide(_ shown: Toast) {
        if toast == shown { toast = nil }
    }

    func setDraft(_ text: String?) {
        draft = text.map(BeemioNode.fitted(text:))
    }

    func beam(to device: Data) async {
        guard canSend else { return }
        var isSent = false
        if hasDraft, let text = draft, await send(text: text, to: device) {
            draft = nil
            isSent = true
        }
        if !selection.isEmpty { isSent = await send(to: device) || isSent }
        if isSent { show(toast: strings(.beemd)) }
    }

    func saveFiles(to folder: URL?) async {
        guard let folder else { return await keepFilesInside() }
        let isScoped = folder.startAccessingSecurityScopedResource()
        defer { if isScoped { folder.stopAccessingSecurityScopedResource() } }
        guard let bookmark = try? folder.bookmarkData() else {
            failure = .folderProblem
            return
        }
        preferences.savingFolder = bookmark
        await restoreSavingFolder()
    }

    private func keepFilesInside() async {
        preferences.savingFolder = nil
        savingFolder = nil
        await node?.setSavingFolder(nil)
    }

    private func restoreSavingFolder() async {
        guard let bookmark = preferences.savingFolder else { return await keepFilesInside() }
        var isStale = false
        let folder = try? URL(resolvingBookmarkData: bookmark, bookmarkDataIsStale: &isStale)
        savingFolder = folder
        if isStale, let folder, folder.startAccessingSecurityScopedResource() {
            if let renewed = try? folder.bookmarkData() { preferences.savingFolder = renewed }
            folder.stopAccessingSecurityScopedResource()
        }
        await node?.setSavingFolder(folder)
    }

    @discardableResult
    func perform<Value: Sendable>(_ operation: @Sendable (BeemioNode) async throws -> Value) async -> Value? {
        guard let node, appLock.phase == .unlocked else { return nil }
        do {
            return try await operation(node)
        } catch {
            if appLock.phase == .unlocked { failure = .operationFailed }
            return nil
        }
    }

    func add(_ files: [PickedFile]) async {
        defer { files.forEach { $0.discard() } }
        guard let node, appLock.phase == .unlocked else { return }
        for file in files {
            do {
                let item = try await file.read { try await node.importFile($0, named: file.name) }
                guard appLock.phase == .unlocked else { return await node.discard([item]) }
                selection.append(item)
            } catch {
                if appLock.phase == .unlocked { failure = .fileProblem }
            }
        }
    }

    func discard(_ items: [OutboxItem]) async {
        selection.removeAll(where: items.contains)
        await node?.discard(items)
    }

    @discardableResult
    func send(to device: Data) async -> Bool {
        let items = selection
        guard isOnline, !items.isEmpty, await perform({ try await $0.send(items, to: device) }) != nil else { return false }
        selection.removeAll(where: items.contains)
        return true
    }

    func send(text: String, to device: Data) async -> Bool {
        guard isOnline else { return false }
        return await perform { try await $0.sendText(text, to: device) } != nil
    }

    func createBeam(_ lifetime: BeamLifetime) async {
        let items = selection
        guard isOnline, !items.isEmpty else { return }
        if await perform({ try await $0.createBeam(items, lifetime: lifetime) }) != nil { selection.removeAll(where: items.contains) }
    }

    func refreshReceived() async {
        guard let node, appLock.phase == .unlocked else { return }
        let files = await node.receivedFiles()
        guard appLock.phase == .unlocked else { return }
        received = files
    }

    func delete(_ file: ReceivedFile) async {
        await perform { try await $0.delete(file) }
        await refreshReceived()
    }

    func reset() async {
        guard let node else { return }
        _ = biometrics.clear()
        hasBiometric = false
        lock(suggestingBiometrics: false)
        await node.wipe()
        await locking?.value
        await keepFilesInside()
        await open()
    }

    private func enter(_ node: BeemioNode) async {
        selection = []
        failure = nil
        lockoutUntil = nil
        unlockProblem = nil
        hasBiometric = await node.hasBiometric
        let updates = await node.updates()
        let first = await node.current
        guard appLock.phase == .unlocked else { return }
        snapshot = first
        stage = .unlocked
        follower?.cancel()
        follower = Task { [weak self] in
            for await snapshot in updates {
                guard let self, !Task.isCancelled else { return }
                await self.apply(snapshot)
            }
        }
        await node.setLocalNetwork(enabled: usesLocalNetwork)
        await restoreSavingFolder()
        await refreshReceived()
        watchForLock()
        if !isAway { await announcer.prepare() }
    }

    private func apply(_ next: NodeSnapshot) async {
        guard appLock.phase == .unlocked else { return }
        func finished(_ snapshot: NodeSnapshot) -> Int {
            snapshot.transfers.filter { $0.direction == .incoming && !$0.status.isActive }.count
        }
        let changed = finished(next) != finished(snapshot)
        announce(next, after: snapshot)
        snapshot = next
        if changed { await refreshReceived() }
    }

    private func announce(_ next: NodeSnapshot, after previous: NodeSnapshot) {
        if next.offerQuestion == nil, previous.offerQuestion != nil { announcer.withdraw(.offer) }
        guard isAway else { return }
        if let offer = next.offerQuestion, offer.transfer != previous.offerQuestion?.transfer {
            announcer.show(announcement(.offer, strings(.incomingTitle), strings(.incomingFrom, offer.peerLabel)))
        }
        if let text = next.texts.last, !previous.texts.contains(text) {
            announcer.show(announcement(.text, strings(.incomingText, text.peerLabel), ""))
        }
    }

    private func announcement(_ kind: Announcement.Kind, _ title: String, _ body: String) -> Announcement {
        Announcement(
            kind: kind, title: title, body: body, hidden: strings(.notificationHidden),
            accept: strings(.accept), decline: strings(.decline)
        )
    }

    private func attempt(_ operation: @Sendable (BeemioNode) async throws -> UnlockResult) async {
        guard let node, stage == .locked, let ticket = appLock.beginUnlock() else { return }
        busy = true
        unlockProblem = nil
        defer { busy = false }
        let result = (try? await operation(node)) ?? .storageUnavailable
        let accepted = appLock.finishUnlock(ticket, succeeded: result == .success)
        switch result {
        case .success:
            guard accepted else { return await node.lock() }
            await enter(node)
        case .wrong(let until):
            unlockProblem = .pinWrong
            showLockout(until)
        case .lockedOut(let until): showLockout(until)
        case .wiped, .notSetUp: await open()
        case .damaged: stage = .damaged
        case .deviceKeyMissing: unlockProblem = .deviceKeyMissing
        case .storageUnavailable: unlockProblem = .storageFailed
        case .pinRequired: unlockProblem = .biometricPinRequired
        case .biometricRejected:
            await forgetBiometrics()
            unlockProblem = .biometricInvalidated
        }
    }

    private func showLockout(_ until: Int64) {
        lockoutUntil = until > 0 ? Date(timeIntervalSince1970: Double(until) / 1000) : nil
    }

    private func forgetBiometrics() async {
        _ = biometrics.clear()
        hasBiometric = false
        try? await node?.disableBiometric()
    }

    private func lock(suggestingBiometrics: Bool) {
        appLock.lock()
        lingering?.cancel()
        lingering = nil
        announcer.withdrawAll()
        draft = nil
        toast = nil
        lockWatcher?.cancel()
        follower?.cancel()
        snapshot = NodeSnapshot()
        received = []
        selection = []
        failure = nil
        guard let node else { return }
        let background = UIApplication.shared.beginBackgroundTask()
        let wasUnlocked = stage == .unlocked
        if wasUnlocked { stage = .loading }
        locking = Task {
            await node.lock()
            if wasUnlocked { await showLockScreen(suggestingBiometrics: suggestingBiometrics) }
            UIApplication.shared.endBackgroundTask(background)
        }
    }

    private func showLockScreen(suggestingBiometrics: Bool) async {
        guard let node else { return }
        showLockout(await node.lockoutUntil)
        hasBiometric = await node.hasBiometric
        unlockProblem = nil
        suggestsBiometrics = suggestingBiometrics && canUseBiometrics
        stage = .locked
    }

    private func watchForLock() {
        lockWatcher?.cancel()
        lockWatcher = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(2))
                guard let self, !Task.isCancelled else { return }
                if !self.appLock.isForeground, self.appLock.evaluate() == .lock { self.lock(suggestingBiometrics: true) }
            }
        }
    }
}
