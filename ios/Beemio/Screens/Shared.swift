import BeemioKit
import StadeUI
import SwiftUI

struct Screen<Content: View>: View {
    @Environment(\.stadePalette) private var palette
    private let content: Content

    init(@ViewBuilder content: () -> Content) { self.content = content() }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 2) { content }
                .frame(maxWidth: 640)
                .padding(.horizontal, 16)
                .padding(.bottom, 32)
                .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(palette.background.color)
    }
}

struct Chevron: View {
    @Environment(\.stadePalette) private var palette

    var body: some View {
        Image(systemName: "chevron.forward")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(palette.onSurfaceVariant.color)
            .accessibilityHidden(true)
    }
}

struct RowButton<Trailing: View>: View {
    let title: String
    var subtitle: String?
    var systemImage: String?
    var position = GroupPosition.single
    var destructive = false
    let identifier: String
    let action: () -> Void
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        Button(action: action) {
            StadeRow(
                title: title, subtitle: subtitle, systemImage: systemImage,
                position: position, destructive: destructive, trailing: trailing
            )
        }
        .buttonStyle(StadePressStyle())
        .accessibilityIdentifier(identifier)
    }
}

struct RemoveButton: View {
    let label: String
    var systemImage = "xmark"
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: systemImage).font(.footnote.weight(.semibold)).modifier(IconTarget())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

struct IconTarget: ViewModifier {
    func body(content: Content) -> some View {
        content
            .frame(minWidth: 44, minHeight: 44)
            .contentShape([.interaction, .accessibility], Rectangle())
    }
}

struct TextButton: View {
    let title: String
    var role: ButtonRole?
    let action: () -> Void

    var body: some View {
        Button(role: role, action: action) {
            Text(title).modifier(IconTarget())
        }
    }
}

struct QuietText: ViewModifier {
    @Environment(\.stadePalette) private var palette

    func body(content: Content) -> some View {
        content.foregroundStyle(palette.onSurfaceVariant.color)
    }
}

struct TappableField: ViewModifier {
    @FocusState private var isFocused: Bool
    var isInvalid = false

    func body(content: Content) -> some View {
        content
            .focused($isFocused)
            .modifier(StadeFieldBackground(isInvalid: isInvalid))
            .contentShape(Rectangle())
            .onTapGesture { isFocused = true }
    }
}

struct Notice: View {
    @Environment(\.stadePalette) private var palette
    let title: String
    let message: String
    var systemImage = "exclamationmark.triangle.fill"

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: systemImage).foregroundStyle(StadeSignal.weak).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(StadeFont.titleSmall)
                Text(message).font(StadeFont.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(16)
        .background(palette.surfaceContainerHigh.color, in: RoundedRectangle(cornerRadius: StadeRadius.large, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

struct Card<Content: View>: View {
    @Environment(\.stadePalette) private var palette
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 12, content: content)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .background(palette.surfaceContainer.color, in: RoundedRectangle(cornerRadius: StadeRadius.large, style: .continuous))
    }
}

struct CodeEntry: View {
    @Binding var code: String
    let label: String
    let action: String
    let identifier: String
    let isEnabled: Bool
    let submit: (String) -> Void

    var body: some View {
        TextField(label, text: $code, axis: .vertical)
            .lineLimit(1...4)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .keyboardType(.asciiCapable)
            .font(.footnote.monospaced())
            .accessibilityIdentifier(identifier)
            .padding(.vertical, 8)
            .modifier(TappableField())
        HStack(spacing: 12) {
            PasteButton(payloadType: String.self) { values in
                let pasted = values.first ?? ""
                Task { @MainActor in code = pasted }
            }
            .buttonBorderShape(.capsule)
            Button(action) { submit(trimmed) }
                .buttonStyle(StadeFilledButtonStyle())
                .disabled(!isEnabled || trimmed.isEmpty)
                .accessibilityIdentifier("connect")
        }
    }

    private var trimmed: String { code.trimmingCharacters(in: .whitespacesAndNewlines) }
}

struct OfflineNotice: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if !model.isOnline {
            Notice(title: model.strings(.offlineTitle), message: model.strings(.offlineBody))
                .accessibilityIdentifier("offline")
                .padding(.vertical, 8)
        } else if model.snapshot.connection != .online {
            Notice(title: model.torStatus, message: model.strings(model.torHint))
                .accessibilityIdentifier("torNotice")
                .padding(.vertical, 8)
        }
    }
}

struct ErrorText: View {
    @Environment(\.stadePalette) private var palette
    let text: String

    var body: some View {
        Text(text)
            .font(StadeFont.bodySmall)
            .foregroundStyle(palette.error.color)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier("error")
    }
}

extension AppModel {
    var torStatus: String {
        guard isOnline else { return strings(.torNotIncluded) }
        return switch snapshot.connection {
        case .off, .suspended: strings(.torOff)
        case .starting(let percent): strings(.torStarting, percent.formatted(.percent.locale(language.locale)))
        case .publishing: strings(.torPublishing)
        case .online: strings(.torReady)
        case .failed: strings(.torFailed)
        }
    }

    var torHint: TextKey {
        switch snapshot.connection {
        case .failed(.clock): .torFailedClock
        case .failed: .torFailedBody
        default: .torStartingBody
        }
    }

    func size(_ bytes: Int64) -> String {
        bytes.formatted(.byteCount(style: .file).locale(language.locale))
    }

    func remaining(until date: Date, at now: Date) -> String {
        let seconds = max(0, Int(date.timeIntervalSince(now).rounded(.up)))
        let duration = Duration.seconds(seconds)
        return seconds < 3600
            ? duration.formatted(.time(pattern: .minuteSecond).locale(language.locale))
            : duration.formatted(.time(pattern: .hourMinuteSecond).locale(language.locale))
    }

    func filesSummary(_ count: Int, _ bytes: Int64) -> String {
        strings.plural(.fileCount, count) + " · " + size(bytes)
    }
}

extension DeviceSummary {
    var symbol: String {
        switch platform.lowercased() {
        case "ios", "android": "iphone"
        case "ipados": "ipad"
        case let name where name.contains("mac"): "laptopcomputer"
        case let name where name.contains("win"): "pc"
        case let name where name.contains("linux"): "desktopcomputer"
        default: "externaldrive.connected.to.line.below"
        }
    }
}
