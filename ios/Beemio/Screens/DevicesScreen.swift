import BeemioKit
import StadeUI
import SwiftUI

struct DevicesScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var renames = false
    @State private var label = ""
    @State private var removing: DeviceSummary?
    @State private var syncs = false
    var onPair: (PairKind) -> Void = { _ in }

    var body: some View {
        Page {
            ScreenTitle(model.strings(.tabDevices))
            identity
            if model.snapshot.hasUnsavedChanges { warning(.changesNotSaved, "unsaved") }
            if model.snapshot.wasRemovedFromRing { warning(.removedFromRing, "removedFromRing") }
            group(.myDevices, .ownDevice)
            group(.contacts, .contact)
        }
        .dialog("rename", isPresented: renames, dismiss: { renames = false }) {
            RenameDialog(label: $label) { renames = false }
        }
        .dialog("remove", isPresented: removing != nil, dismiss: { removing = nil }) {
            if let removing { RemoveDialog(device: removing) { self.removing = nil } }
        }
    }

    private var identity: some View {
        CardSurface {
            Text(model.strings(.yourDevice).uppercased(with: model.language.locale))
                .typography(.labelMedium)
                .foregroundStyle(palette.onSurfaceVariant.color)
            HStack(spacing: 0) {
                Text(model.snapshot.label)
                    .typography(.titleLarge)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("deviceLabel")
                IconButton(icon: .editOutlined, label: model.strings(.rename)) {
                    label = model.snapshot.label
                    renames = true
                }
                .accessibilityIdentifier("rename")
            }
            HStack(spacing: 0) {
                Text(model.snapshot.beemId)
                    .typography(.bodyLarge, design: .monospaced)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("beemId")
                IconButton(icon: .contentCopyOutlined, label: model.strings(.copy)) { model.copy(model.snapshot.beemId) }
                    .accessibilityIdentifier("copyBeemId")
            }
            Text(model.strings(.idExplainer)).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
            Button(model.strings(.pairDevice)) { onPair(.ownDevice) }
                .buttonStyle(.capsule(fills: true))
                .padding(.top, 12)
                .accessibilityIdentifier("pairDevice")
        }
    }

    private func warning(_ text: TextKey, _ identifier: String) -> some View {
        CardSurface {
            Text(model.strings(text)).typography(.bodyMedium).foregroundStyle(BeemColor.warning).accessibilityIdentifier(identifier)
        }
        .padding(.top, 12)
    }

    @ViewBuilder private func group(_ title: TextKey, _ kind: PairKind) -> some View {
        let devices = model.snapshot.devices.filter { $0.kind == kind }
        if !devices.isEmpty {
            SectionLabel(model.strings(title))
            if kind == .ownDevice { sync }
            RowGroup {
                ForEach(Array(devices.enumerated()), id: \.element.id) { index, device in
                    DeviceRow(title: device.label, subtitle: subtitle(device), icon: device.icon) {
                        IconButton(icon: .deleteOutlineOutlined, label: model.strings(.remove) + " " + device.label, size: 20) { removing = device }
                            .accessibilityIdentifier("remove-\(kind == .ownDevice ? "own" : "contact")-\(index)")
                    }
                    .rowSurface(.at(index, of: devices.count), palette.surfaceContainer)
                    .accessibilityElement(children: .contain)
                }
            }
        }
    }

    private var sync: some View {
        HStack(spacing: 8) {
            Text(model.snapshot.syncedAt.map { model.strings(.lastSync, Self.time($0)) } ?? model.strings(.neverSynced))
                .typography(.bodySmall)
                .foregroundStyle(palette.onSurfaceVariant.color)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityIdentifier("lastSync")
            Button {
                syncs = true
                Task {
                    await model.perform { await $0.syncDevices() }
                    syncs = false
                }
            } label: { IconLabel(icon: .syncOutlined, title: model.strings(.syncNow)) }
                .buttonStyle(.plainAction)
                .disabled(syncs || model.snapshot.connection != .online)
                .accessibilityIdentifier("syncNow")
        }
        .padding(.leading, 28)
        .padding(.trailing, 16)
        .padding(.bottom, 6)
    }

    private func subtitle(_ device: DeviceSummary) -> String {
        device.beemId + " · " + (device.isDirect ? model.strings(.pairedOn, Self.day(device.pairedAt)) : model.strings(.syncedTag))
    }

    private static func time(_ date: Date) -> String {
        let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0)
    }

    private static func day(_ date: Date) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        let parts = calendar.dateComponents([.day, .month, .year], from: date)
        return String(format: "%02d.%02d.%d", parts.day ?? 0, parts.month ?? 0, parts.year ?? 0)
    }
}

private struct RenameDialog: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @Binding var label: String
    let onClose: () -> Void

    var body: some View {
        DialogCard(title: model.strings(.rename)) {
            OutlinedField(
                title: model.strings(.deviceName), text: Binding { label } set: { label = BeemioNode.fitted(label: $0) }, identifier: "newName"
            )
        } actions: {
            Button(model.strings(.cancel), action: onClose)
                .buttonStyle(.plainAction(palette.onSurfaceVariant))
                .accessibilityIdentifier("dialogCancel")
            Button(model.strings(.save)) {
                let label = label
                onClose()
                Task { await model.perform { try await $0.rename(label) } }
            }
            .buttonStyle(.plainAction)
            .disabled(label.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .accessibilityIdentifier("dialogConfirm")
        }
    }
}

struct RemoveDialog: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let device: DeviceSummary
    let onClose: () -> Void

    var body: some View {
        DialogCard(title: model.strings(.removeTitle, device.label)) {
            Text(model.strings(device.kind == .ownDevice ? .removeOwnBody : .removeContactBody))
        } actions: {
            Button(model.strings(.cancel), action: onClose)
                .buttonStyle(.plainAction(palette.onSurfaceVariant))
                .accessibilityIdentifier("dialogCancel")
            Button(model.strings(.remove)) {
                let id = device.id
                onClose()
                Task { await model.perform { try await $0.remove(device: id) } }
            }
            .buttonStyle(.plainAction(palette.error))
            .accessibilityIdentifier("dialogConfirm")
        }
    }
}
