import BeemioKit
import StadeUI
import SwiftUI

struct SettingsScreen: View {
    enum Page {
        case main
        case theme
        case language
        case network
        case security
        case autoLock
        case about
        case licenses
        case changePin
        case setDuress

        var parent: Page {
            switch self {
            case .autoLock, .changePin, .setDuress: .security
            case .licenses: .about
            default: .main
            }
        }
    }

    @Environment(AppModel.self) private var model
    @State private var page: Page

    init(page: Page = .main) { _page = State(initialValue: page) }

    var body: some View {
        ZStack {
            if page == .main {
                MainPage(open: open).transition(.opacity)
            } else {
                subpage.id(page).transition(.opacity).modifier(EdgeBack(action: back))
            }
        }
    }

    @ViewBuilder private var subpage: some View {
        switch page {
        case .main: EmptyView()
        case .theme:
            ChoicePage(title: .theme, values: AppTheme.allCases, selected: model.theme, identifier: "theme", onBack: back) {
                model.strings($0.title)
            } choose: { model.theme = $0 }
        case .language:
            ChoicePage(title: .language, values: StadeLanguage.allCases, selected: model.language, identifier: "language", onBack: back) {
                $0.displayName
            } choose: { model.language = $0 }
        case .autoLock:
            ChoicePage(
                title: .autoLock, values: Preferences.autoLockOptions, selected: model.autoLockSeconds, identifier: "autoLock", onBack: back,
                label: model.autoLockLabel
            ) { model.autoLockSeconds = $0 }
        case .network: NetworkPage(onBack: back)
        case .security: SecurityPage(open: open, onBack: back)
        case .about: AboutPage(openLicenses: { open(.licenses) }, onBack: back)
        case .licenses: LicensesPage(onBack: back)
        case .changePin: PinSetupScreen(mode: .change, onClose: back)
        case .setDuress: PinSetupScreen(mode: .duress, onClose: back)
        }
    }

    private func open(_ next: Page) {
        withAnimation(.easeInOut(duration: 0.2)) { page = next }
    }

    private func back() { open(page.parent) }
}

private extension AppTheme {
    var title: TextKey {
        switch self {
        case .system: .themeSystem
        case .light: .themeLight
        case .dark: .themeDark
        }
    }
}

extension AppModel {
    func autoLockLabel(_ seconds: Int) -> String {
        switch seconds {
        case ..<0: strings(.autoLockNever)
        case 0: strings(.autoLockImmediate)
        case ..<3600: strings.plural(.autoLockMinutes, seconds / 60)
        default: strings.plural(.autoLockHours, seconds / 3600)
        }
    }
}

struct Subpage<Content: View>: View {
    @Environment(\.stadePalette) private var palette
    let title: String
    let onBack: () -> Void
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 0) {
            SubpageTopBar(title: title, onBack: onBack)
            Page { content }
        }
        .background(palette.background.color)
    }
}

private struct MainPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var confirmsReset = false
    @State private var asksFolder = false
    @State private var picksFolder = false
    let open: (SettingsScreen.Page) -> Void

    var body: some View {
        Page {
            ProfileHeader()
            section(.sectionAppearance) {
                NavigationRow(
                    icon: .palette, title: model.strings(.theme), subtitle: model.strings(model.theme.title), tint: palette.tertiary,
                    identifier: "theme"
                ) { open(.theme) }
            }
            section(.language) {
                NavigationRow(icon: .translate, title: model.strings(.language), subtitle: model.language.displayName, identifier: "language") {
                    open(.language)
                }
            }
            section(.sectionReceiving) {
                ActionRow(
                    icon: .folder, title: model.strings(.saveTo),
                    subtitle: model.savingFolder?.lastPathComponent ?? model.strings(.insideBeemio), identifier: "saveTo"
                ) { asksFolder = true }
            }
            section(.sectionNetwork) {
                NavigationRow(icon: .globe, title: "Tor", subtitle: model.torStatus, identifier: "network") { open(.network) }
            }
            section(.sectionSecurity) {
                NavigationRow(
                    icon: .lock, title: model.strings(.securitySettings), subtitle: model.strings(.securitySettingsBody), identifier: "security"
                ) { open(.security) }
            }
            section(.sectionAbout) {
                NavigationRow(icon: .info, title: model.strings(.sectionAbout), subtitle: model.strings(.aboutSubtitle), identifier: "about") {
                    open(.about)
                }
            }
            section(.sectionAccount) {
                ActionRow(
                    icon: .logout, title: model.strings(.reset), subtitle: model.strings(.resetSubtitle), isDestructive: true, identifier: "reset"
                ) { confirmsReset = true }
            }
        }
        .modifier(ResetDialog(isPresented: $confirmsReset))
        .dialog("folder", isPresented: asksFolder, dismiss: { asksFolder = false }) { folderDialog }
        .fileImporter(isPresented: $picksFolder, allowedContentTypes: [.folder]) { result in
            guard case .success(let folder) = result else { return }
            Task { await model.saveFiles(to: folder) }
        }
    }

    private func section(_ title: TextKey, @ViewBuilder rows: () -> some View) -> some View {
        VStack(spacing: 0) {
            SectionLabel(model.strings(title))
            RowGroup(content: rows)
        }
    }

    private var folderDialog: some View {
        DialogCard(title: model.strings(.saveTo)) { Text(model.strings(.saveToBody)) } actions: {
            Button(model.strings(.cancel)) { asksFolder = false }
                .buttonStyle(.plainAction(palette.onSurfaceVariant))
                .accessibilityIdentifier("dialogCancel")
            if model.savingFolder != nil {
                Button(model.strings(.insideBeemio)) {
                    asksFolder = false
                    Task { await model.saveFiles(to: nil) }
                }
                .buttonStyle(.plainAction)
                .accessibilityIdentifier("keepInside")
            }
            Button(model.strings(.chooseFolder)) {
                asksFolder = false
                picksFolder = true
            }
            .buttonStyle(.plainAction)
            .accessibilityIdentifier("chooseFolder")
        }
    }
}

private struct ProfileHeader: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var copies = 0
    @State private var hasCopied = false

    var body: some View {
        VStack(spacing: 0) {
            Text(model.strings(.tabSettings))
                .typography(.titleLarge)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("screenTitle")
            Text(model.snapshot.label.prefix(1).uppercased(with: model.language.locale))
                .typography(.headlineMedium)
                .foregroundStyle(palette.onPrimary.color)
                .dynamicTypeSize(...DynamicTypeSize.accessibility1)
                .frame(width: 84, height: 84)
                .background(palette.primary.color, in: Circle())
                .padding(.top, 16)
                .accessibilityHidden(true)
            Text(model.snapshot.label).typography(.headlineSmall).multilineTextAlignment(.center).padding(.top, 14)
            Text(model.strings(.yourDevice)).typography(.bodySmall).opacity(0.65).padding(.top, 6)
            Button(action: copy) { identity }
                .buttonStyle(StadePressStyle())
                .padding(.top, 16)
                .accessibilityElement(children: .combine)
                .accessibilityHint(model.strings(.copy))
                .accessibilityIdentifier("copyIdentity")
        }
        .foregroundStyle(palette.onPrimaryContainer.color)
        .padding(.top, 20)
        .padding(.bottom, 28)
        .padding(.horizontal, 24)
        .frame(maxWidth: .infinity)
        .background {
            UnevenRoundedRectangle(bottomLeadingRadius: 28, bottomTrailingRadius: 28)
                .fill(palette.primaryContainer.color)
                .padding(.top, -1000)
        }
        .task(id: copies) {
            guard copies > 0 else { return }
            hasCopied = true
            guard (try? await Task.sleep(for: .seconds(2))) != nil else { return }
            hasCopied = false
        }
    }

    private var identity: some View {
        HStack(spacing: 10) {
            Icon(hasCopied ? .check : .fingerprint, size: 18).opacity(hasCopied ? 1 : 0.7)
            VStack(alignment: .leading, spacing: 2) {
                Text(model.strings(hasCopied ? .copied : .beemId)).typography(.labelSmall).opacity(0.65)
                Text(model.snapshot.beemId).typography(.bodySmall, design: .monospaced).multilineTextAlignment(.leading)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Icon(.contentCopy, size: 16).opacity(0.5)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .background(palette.primary.color.opacity(0.12), in: RoundedRectangle(cornerRadius: 16))
        .contentShape(Rectangle())
    }

    private func copy() {
        model.copy(model.snapshot.beemId)
        copies += 1
    }
}

private struct ChoicePage<Value: Hashable>: View {
    @Environment(AppModel.self) private var model
    let title: TextKey
    let values: [Value]
    let selected: Value
    let identifier: String
    let onBack: () -> Void
    let label: (Value) -> String
    let choose: (Value) -> Void

    var body: some View {
        Subpage(title: model.strings(title), onBack: onBack) {
            RowGroup {
                ForEach(Array(values.enumerated()), id: \.element) { index, value in
                    ChoiceRow(
                        title: label(value), isSelected: value == selected, position: .at(index, of: values.count),
                        identifier: "\(identifier)-\(index)"
                    ) { choose(value) }
                }
            }
            .padding(.top, 8)
        }
    }
}

private struct NetworkPage: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void

    var body: some View {
        @Bindable var model = model
        Subpage(title: model.strings(.sectionNetwork), onBack: onBack) {
            RowGroup { InfoRow(icon: .globe, title: "Tor", subtitle: model.torDetail, identifier: "tor") }.padding(.top, 8)
            RowGroup {
                SwitchRow(
                    icon: .wifi, title: model.strings(.lanBoost), subtitle: model.strings(.lanBoostBody), isOn: $model.usesLocalNetwork,
                    identifier: "lanBoost"
                )
            }
            .padding(.top, 16)
        }
    }
}

private struct SecurityPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var asksDuress = false
    let open: (SettingsScreen.Page) -> Void
    let onBack: () -> Void

    var body: some View {
        @Bindable var model = model
        Subpage(title: model.strings(.securitySettings), onBack: onBack) {
            SectionLabel(model.strings(.sectionSecurity))
            RowGroup {
                NavigationRow(
                    icon: .key, title: model.strings(.changePin), subtitle: model.strings(.changePinBody), position: .top, identifier: "changePin"
                ) { open(.changePin) }
                biometrics
                SwitchRow(
                    icon: .grid3x3, title: model.strings(.scramblePad), subtitle: model.strings(model.scramblesPad ? .scrambleOn : .scrambleOff),
                    isOn: $model.scramblesPad, position: .middle, identifier: "scramblePad"
                )
                NavigationRow(
                    icon: .reportProblem, title: model.strings(.duressPin),
                    subtitle: model.strings(model.snapshot.hasDuressPin ? .duressSet : .duressNotSet), tint: palette.error, position: .bottom,
                    identifier: "duressPin"
                ) { if model.snapshot.hasDuressPin { asksDuress = true } else { open(.setDuress) } }
            }
            SectionLabel(model.strings(.autoLock))
            RowGroup {
                NavigationRow(
                    icon: .timer, title: model.strings(.autoLock),
                    subtitle: model.strings(.autoLockSubtitle, model.autoLockLabel(model.autoLockSeconds)), position: .top, identifier: "autoLock"
                ) { open(.autoLock) }
                ActionRow(icon: .lock, title: model.strings(.lockNow), position: .bottom, identifier: "lockNow") { model.lockNow() }
            }
        }
        .dialog("duress", isPresented: asksDuress, dismiss: { asksDuress = false }) { duressDialog }
    }

    @ViewBuilder private var biometrics: some View {
        let availability = model.biometricAvailability
        switch availability {
        case .unavailable: EmptyView()
        case .notEnrolled:
            InfoRow(
                icon: availability.icon, title: model.strings(.biometricUnlock),
                subtitle: model.strings(.biometricNotEnrolled, availability.name), position: .middle, identifier: "biometricMissing"
            )
        case .ready:
            SwitchRow(
                icon: availability.icon, title: model.strings(.biometricUnlock),
                subtitle: model.hasBiometric ? model.strings(.biometricOn, availability.name) : model.strings(.biometricOff),
                isOn: Binding { model.hasBiometric } set: { enabled in Task { await model.setBiometrics(enabled) } },
                position: .middle, identifier: "biometrics"
            )
        }
    }

    private var duressDialog: some View {
        DialogCard(icon: .reportProblem, title: model.strings(.duressPin)) { Text(model.strings(.duressBody)) } actions: {
            Button(model.strings(.duressRemove)) {
                asksDuress = false
                Task { await model.perform { try await $0.clearDuressPin() } }
            }
            .buttonStyle(.plainAction(palette.error))
            .accessibilityIdentifier("duressRemove")
            Button(model.strings(.duressReplace)) {
                asksDuress = false
                open(.setDuress)
            }
            .buttonStyle(.plainAction)
            .accessibilityIdentifier("duressReplace")
        }
    }
}
