import Foundation
import StadeSecurity
import StadeUI
import UIKit

enum AppTheme: String, CaseIterable {
    case system
    case light
    case dark

    var style: UIUserInterfaceStyle {
        switch self {
        case .system: .unspecified
        case .light: .light
        case .dark: .dark
        }
    }
}

struct Preferences {
    static let autoLockOptions = [0, 60, 300, 900, 3600, -1]
    static let defaultAutoLock = 300
    private static let languageKey = "ui.locale"
    private static let themeKey = "ui.themeMode"
    private static let scrambleKey = "security.scramblePad"
    private static let autoLockKey = "security.autoLock"
    private static let localNetworkKey = "network.lanBoost"
    private static let savingFolderKey = "storage.folder"

    let defaults: UserDefaults

    var language: StadeLanguage {
        get { defaults.string(forKey: Self.languageKey).flatMap(StadeLanguage.init) ?? .preferred() }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Self.languageKey) }
    }

    var theme: AppTheme {
        get { defaults.string(forKey: Self.themeKey).flatMap(AppTheme.init) ?? .system }
        nonmutating set { defaults.set(newValue.rawValue, forKey: Self.themeKey) }
    }

    var scramblesPad: Bool {
        get { defaults.bool(forKey: Self.scrambleKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.scrambleKey) }
    }

    var autoLockSeconds: Int {
        get {
            guard defaults.object(forKey: Self.autoLockKey) != nil else { return Self.defaultAutoLock }
            let stored = defaults.integer(forKey: Self.autoLockKey)
            return Self.autoLockOptions.contains(stored) ? stored : 0
        }
        nonmutating set { defaults.set(newValue, forKey: Self.autoLockKey) }
    }

    var usesLocalNetwork: Bool {
        get { defaults.bool(forKey: Self.localNetworkKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.localNetworkKey) }
    }

    var savingFolder: Data? {
        get { defaults.data(forKey: Self.savingFolderKey) }
        nonmutating set { defaults.set(newValue, forKey: Self.savingFolderKey) }
    }
}

extension AutoLockTimeout {
    init(storedSeconds seconds: Int) {
        switch seconds {
        case 0: self = .immediately
        case ..<0: self = .never
        default: self = .after(seconds: seconds)
        }
    }
}
