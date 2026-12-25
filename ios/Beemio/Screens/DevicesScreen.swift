import BeemioKit
import StadeUI
import SwiftUI

struct DevicesScreen: View {
    @Environment(AppModel.self) private var model
    @State private var renames = false
    @State private var label = ""

    var body: some View {
        NavigationStack {
            Screen {
                OfflineNotice()
                if model.snapshot.wasRemovedFromRing {
                    Notice(title: model.strings(.yourDevice), message: model.strings(.removedFromRing)).padding(.vertical, 8)
                }
                StadeSectionLabel(model.strings(.yourDevice))
                RowButton(
                    title: model.snapshot.label, subtitle: model.strings(.rename), systemImage: "iphone", position: .top, identifier: "rename"
                ) {
                    label = model.snapshot.label
                    renames = true
                } trailing: { Image(systemName: "pencil").accessibilityHidden(true) }
                RowButton(
                    title: model.snapshot.beemId, subtitle: model.strings(.beemId), systemImage: "person.text.rectangle.fill",
                    position: .bottom, identifier: "beemId"
                ) { model.copy(model.snapshot.beemId) } trailing: {
                    Image(systemName: "doc.on.doc").accessibilityLabel(model.strings(.copy))
                }
                Text(model.strings(.idExplainer)).font(StadeFont.bodySmall).foregroundStyle(.secondary).padding(12)
                group(.myDevices, .ownDevice, .pairDevice)
                group(.contacts, .contact, .addContact)
            }
            .navigationTitle(model.strings(.tabDevices))
            .navigationDestination(for: DeviceSummary.self) { DeviceScreen(device: $0) }
            .navigationDestination(for: PairKind.self) { PairingScreen(kind: $0) }
            .alert(model.strings(.deviceName), isPresented: $renames) {
                TextField(model.strings(.deviceName), text: $label)
                Button(model.strings(.save)) {
                    let label = label
                    Task { await model.perform { try await $0.rename(label) } }
                }
                Button(model.strings(.cancel), role: .cancel) {}
            }
        }
    }

    @ViewBuilder private func group(_ title: TextKey, _ kind: PairKind, _ action: TextKey) -> some View {
        let devices = model.snapshot.devices.filter { $0.kind == kind }
        StadeSectionLabel(model.strings(title))
        ForEach(Array(devices.enumerated()), id: \.element.id) { index, device in
            NavigationLink(value: device) {
                StadeRow(
                    title: device.label, subtitle: device.beemId + (device.isDirect ? "" : " · " + model.strings(.syncedTag)),
                    systemImage: device.symbol, position: .at(index, of: devices.count + 1)
                ) { Chevron() }
            }
            .buttonStyle(StadePressStyle())
        }
        NavigationLink(value: kind) {
            StadeRow(title: model.strings(action), systemImage: "plus", position: .at(devices.count, of: devices.count + 1)) { Chevron() }
        }
        .buttonStyle(StadePressStyle())
        .accessibilityIdentifier(action.rawValue)
    }
}

struct DeviceScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var confirms = false
    let device: DeviceSummary

    var body: some View {
        Screen {
            StadeRow(title: device.beemId, subtitle: model.strings(.beemId), systemImage: "person.text.rectangle.fill", position: .top)
            StadeRow(
                title: model.strings(.pairedOn, device.pairedAt.formatted(.dateTime.day().month().year().locale(model.language.locale))),
                subtitle: device.platform, systemImage: device.symbol, position: .middle
            )
            RowButton(title: model.strings(.remove), systemImage: "trash.fill", position: .bottom, destructive: true, identifier: "remove") {
                confirms = true
            } trailing: { EmptyView() }
        }
        .navigationTitle(device.label)
        .alert(model.strings(.removeTitle, device.label), isPresented: $confirms) {
            Button(model.strings(.remove), role: .destructive) {
                Task {
                    if await model.perform({ try await $0.remove(device: device.id) }) != nil { dismiss() }
                }
            }
            Button(model.strings(.cancel), role: .cancel) {}
        } message: {
            Text(model.strings(device.kind == .ownDevice ? .removeOwnBody : .removeContactBody))
        }
    }
}
