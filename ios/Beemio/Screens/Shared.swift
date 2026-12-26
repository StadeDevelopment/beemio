import BeemioKit
import StadeUI
import SwiftUI

struct WarningRow: View {
    let text: String

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            Icon(.warningAmberOutlined, size: 18).foregroundStyle(BeemColor.warning)
            Text(text).typography(.bodySmall).frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
    }
}

struct ErrorText: View {
    @Environment(\.stadePalette) private var palette
    let text: String
    var style = TypeStyle.bodyMedium

    var body: some View {
        Text(text)
            .typography(style)
            .foregroundStyle(palette.error.color)
            .fixedSize(horizontal: false, vertical: true)
            .accessibilityIdentifier("error")
    }
}

struct PasteAction: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let onPaste: @MainActor (String) -> Void

    var body: some View {
        PasteButton(payloadType: String.self) { values in
            let pasted = values.first ?? ""
            Task { @MainActor in onPaste(pasted) }
        }
        .buttonBorderShape(.capsule)
        .tint(palette.surfaceContainerHighest.color)
        .foregroundStyle(palette.onBackground.color)
        .accessibilityIdentifier("paste")
    }
}

struct CodeRow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let expiresAt: Date
    let now: Date
    let onCopy: () -> Void

    var body: some View {
        HStack {
            Text(model.strings(.expiresIn, model.remaining(until: expiresAt, at: now)))
                .typography(.labelMedium)
                .monospacedDigit()
                .foregroundStyle(palette.onSurfaceVariant.color)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: onCopy) { IconLabel(icon: .contentCopyOutlined, title: model.strings(.copy)) }
                .buttonStyle(.plainAction)
                .accessibilityIdentifier("copyCode")
        }
    }
}

extension AppModel {
    var torStatus: String {
        switch snapshot.connection {
        case .off, .suspended: strings(.torStarting)
        case .starting(let percent): strings(.torBootstrapping, percent)
        case .publishing: strings(.torBootstrapping, 100)
        case .online: strings(.torReady)
        case .failed: strings(.torFailed)
        }
    }

    var torDetail: String {
        if case .failed(.clock) = snapshot.connection { return torStatus + "\n" + strings(.torFailedClock) }
        return torStatus
    }

    func size(_ bytes: Int64) -> String {
        guard bytes >= 1024 else { return "\(bytes) B" }
        let units = ["KB", "MB", "GB", "TB"]
        var value = Double(bytes) / 1024
        var index = 0
        while value >= 1024, index < units.count - 1 {
            value /= 1024
            index += 1
        }
        let number = value >= 100 ? String(Int64(value)) : String(Double(Int64(value * 10)) / 10)
        return number + " " + units[index]
    }

    func remaining(until date: Date, at now: Date) -> String {
        let seconds = max(0, Int(date.timeIntervalSince(now).rounded(.up)))
        let tail = String(format: "%02d", seconds % 60)
        guard seconds >= 3600 else { return "\(seconds / 60):" + tail }
        return "\(seconds / 3600):" + String(format: "%02d", seconds % 3600 / 60) + ":" + tail
    }

    func filesSummary(_ count: Int, _ bytes: Int64) -> String {
        strings.plural(.fileCount, count) + " · " + size(bytes)
    }
}

extension DeviceSummary {
    var icon: BeemIcon {
        if kind == .contact { return .person }
        switch platform.lowercased() {
        case "ios", "android": return .phoneAndroid
        case "macos": return .laptop
        case "windows": return .desktopWindows
        default: return .computer
        }
    }
}
