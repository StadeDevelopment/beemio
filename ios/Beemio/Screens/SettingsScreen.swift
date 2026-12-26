import BeemioKit
import StadeSecurity
import StadeUI
import SwiftUI

struct SettingsScreen: View {
    private enum Destination: Hashable {
        case changePin
        case duress
        case licenses
    }

    @Environment(AppModel.self) private var model
    @State private var confirmsReset = false

    var body: some View {
        @Bindable var model = model
        NavigationStack {
            Screen {
                StadeSectionLabel(model.strings(.sectionSecurity))
                RowButton(title: model.strings(.lockNow), systemImage: "lock.fill", position: .top, identifier: "lockNow") {
                    model.lockNow()
                } trailing: { EmptyView() }
                choice(.autoLock, "timer", .middle, selection: $model.autoLockSeconds, Preferences.autoLockOptions, label: autoLockLabel)
                link(.changePin, "key.fill", .changePin)
                link(.duressPin, "exclamationmark.shield.fill", .duress, subtitle: model.strings(model.snapshot.hasDuressPin ? .turnOn : .turnOff))
                if model.snapshot.hasDuressPin {
                    RowButton(title: model.strings(.duressRemove), systemImage: "shield.slash.fill", position: .middle, identifier: "duressRemove") {
                        Task { await model.perform { try await $0.clearDuressPin() } }
                    } trailing: { EmptyView() }
                }
                biometricRow
                ToggleRow(
                    title: model.strings(.scramblePad), subtitle: model.strings(.scramblePadBody), systemImage: "shuffle",
                    isOn: $model.scramblesPad, position: .bottom, identifier: "scramblePad"
                )
                Text(model.strings(.autoLockHint)).font(StadeFont.bodySmall).modifier(QuietText()).padding(12)

                StadeSectionLabel(model.strings(.sectionAppearance))
                choice(.theme, "circle.lefthalf.filled", .top, selection: $model.theme, AppTheme.allCases) {
                    switch $0 {
                    case .system: model.strings(.themeSystem)
                    case .light: model.strings(.themeLight)
                    case .dark: model.strings(.themeDark)
                    }
                }
                choice(.language, "globe", .bottom, selection: $model.language, StadeLanguage.allCases) { $0.displayName }

                StadeSectionLabel(model.strings(.sectionNetwork))
                StadeRow(
                    title: "Tor", subtitle: model.strings(model.isOnline ? .torReady : .torNotIncluded),
                    systemImage: model.isOnline ? "network" : "network.slash"
                )
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("tor")

                StadeSectionLabel(model.strings(.sectionAbout))
                link(.licenses, "doc.text.fill", .licenses, position: .top)
                RowButton(
                    title: model.strings(.reset), subtitle: model.strings(.resetBody), systemImage: "trash.fill",
                    position: .bottom, destructive: true, identifier: "reset"
                ) { confirmsReset = true } trailing: { EmptyView() }

                VStack(spacing: 6) {
                    VectorMark.stade.fill(.secondary).frame(width: 24, height: 24).accessibilityHidden(true)
                    Text("Beemio \(version)")
                    Text(model.strings(.aboutDescription))
                    Text(model.strings(.byStade))
                }
                .multilineTextAlignment(.center)
                .font(StadeFont.bodySmall)
                .modifier(QuietText())
                .frame(maxWidth: .infinity)
                .padding(.top, 28)
            }
            .navigationTitle(model.strings(.tabSettings))
            .navigationDestination(for: Destination.self) { destination in
                switch destination {
                case .changePin: ChangePinScreen(purpose: .main)
                case .duress: ChangePinScreen(purpose: .duress)
                case .licenses: LicensesScreen()
                }
            }
            .modifier(ResetAlert(confirms: $confirmsReset))
        }
    }

    @ViewBuilder private var biometricRow: some View {
        let availability = model.biometricAvailability
        switch availability {
        case .unavailable: EmptyView()
        case .notEnrolled:
            StadeRow(
                title: availability.name, subtitle: model.strings(.biometricNotEnrolled, availability.name),
                systemImage: availability.symbol, position: .middle
            )
        case .ready:
            ToggleRow(
                title: availability.name, subtitle: model.strings(.biometricBody), systemImage: availability.symbol,
                isOn: Binding { model.hasBiometric } set: { enabled in Task { await model.setBiometrics(enabled) } },
                position: .middle, identifier: "biometrics"
            )
        }
    }

    private func link(
        _ title: TextKey, _ symbol: String, _ destination: Destination, subtitle: String? = nil, position: GroupPosition = .middle
    ) -> some View {
        NavigationLink(value: destination) {
            StadeRow(title: model.strings(title), subtitle: subtitle, systemImage: symbol, position: position) { Chevron() }
        }
        .buttonStyle(StadePressStyle())
        .accessibilityIdentifier(title.rawValue)
    }

    private func choice<Value: Hashable>(
        _ title: TextKey, _ symbol: String, _ position: GroupPosition, selection: Binding<Value>,
        _ values: [Value], label: @escaping (Value) -> String
    ) -> some View {
        Menu {
            Picker(model.strings(title), selection: selection) {
                ForEach(values, id: \.self) { Text(label($0)).tag($0) }
            }
        } label: {
            StadeRow(title: model.strings(title), subtitle: label(selection.wrappedValue), systemImage: symbol, position: position) {
                Image(systemName: "chevron.up.chevron.down").font(.footnote).modifier(QuietText()).accessibilityHidden(true)
            }
        }
        .buttonStyle(StadePressStyle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel(model.strings(title))
        .accessibilityValue(label(selection.wrappedValue))
        .accessibilityIdentifier(title.rawValue)
    }

    private func autoLockLabel(_ seconds: Int) -> String {
        switch seconds {
        case ..<0: model.strings(.autoLockNever)
        case 0: model.strings(.autoLockImmediate)
        case ..<3600: model.strings.plural(.autoLockMinutes, seconds / 60)
        default: model.strings.plural(.autoLockHours, seconds / 3600)
        }
    }

    private var version: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
    }
}

private struct ToggleRow: View {
    let title: String
    let subtitle: String
    let systemImage: String
    @Binding var isOn: Bool
    let position: GroupPosition
    let identifier: String

    var body: some View {
        StadeRow(title: title, subtitle: subtitle, systemImage: systemImage, position: position) {
            Toggle(title, isOn: $isOn).labelsHidden().tint(StadeSignal.excellent).accessibilityIdentifier(identifier)
        }
    }
}

struct LicensesScreen: View {
    @Environment(AppModel.self) private var model
    @State private var catalog = try? BeemioResources.licenses()

    var body: some View {
        Screen {
            if let catalog {
                Text(model.strings(.licensesIntro)).modifier(QuietText()).padding(12)
                ForEach(Array(catalog.components.enumerated()), id: \.element.id) { index, component in
                    NavigationLink { LicenseScreen(catalog: catalog, component: component) } label: {
                        StadeRow(
                            title: component.name, subtitle: "\(component.coordinate) • \(component.license)",
                            position: .at(index, of: catalog.components.count)
                        ) { Chevron() }
                    }
                    .buttonStyle(StadePressStyle())
                }
            } else {
                ErrorText(text: model.strings(.licensesUnavailable))
            }
        }
        .navigationTitle(model.strings(.licenses))
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct LicenseScreen: View {
    @Environment(AppModel.self) private var model
    let catalog: LicenseCatalog
    let component: LicensedComponent

    var body: some View {
        Screen {
            StadeRow(title: component.license, subtitle: component.coordinate)
            if let attribution = component.attribution { Text(attribution).padding(12) }
            if let source = component.source, let url = URL(string: source) {
                Link(destination: url) { Label(model.strings(.licensesSource), systemImage: "arrow.up.forward.square") }
                    .frame(minHeight: 44)
                    .padding(.horizontal, 12)
            }
            ForEach(component.texts, id: \.self) { digest in
                StadeSectionLabel(model.strings(.licensesText))
                Text((try? catalog.text(digest)) ?? model.strings(.licensesUnavailable))
                    .font(.caption.monospaced())
                    .textSelection(.enabled)
                    .padding(.horizontal, 12)
            }
        }
        .navigationTitle(component.name)
        .navigationBarTitleDisplayMode(.inline)
    }
}
