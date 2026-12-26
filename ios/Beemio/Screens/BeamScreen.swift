import BeemioKit
import PhotosUI
import StadeUI
import SwiftUI

struct BeamScreen: View {
    @Environment(AppModel.self) private var model
    @State private var picksFiles = false
    @State private var photos = [PhotosPickerItem]()
    @State private var target: Data?
    @State private var loading = false

    var body: some View {
        NavigationStack {
            Screen {
                OfflineNotice()
                HStack(spacing: 12) {
                    Button(model.strings(.chooseFiles)) { picksFiles = true }
                        .buttonStyle(StadeFilledButtonStyle(.tonal))
                        .accessibilityIdentifier("chooseFiles")
                    PhotosPicker(
                        model.strings(.choosePhotos), selection: $photos, maxSelectionCount: 100, preferredItemEncoding: .current
                    )
                    .buttonStyle(StadeFilledButtonStyle(.tonal))
                    .accessibilityIdentifier("choosePhotos")
                }
                .disabled(loading)
                .padding(.vertical, 8)
                if loading { ProgressView().frame(maxWidth: .infinity).accessibilityLabel(model.strings(.loading)) }
                selection
                if !model.selection.isEmpty || model.snapshot.beam == nil { recipients }
                if !model.selection.isEmpty || model.snapshot.beam != nil { BeamLinkCard() }
                others
            }
            .navigationTitle(model.strings(.tabBeam))
            .toolbar {
                if !model.selection.isEmpty {
                    Button(model.strings(.clear)) { Task { await model.discard(model.selection) } }.accessibilityIdentifier("clear")
                }
            }
        }
        .fileImporter(isPresented: $picksFiles, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls): add { urls.map { PickedFile(url: $0, isTemporary: false) } }
            case .failure: model.failure = .fileProblem
            }
        }
        .onChange(of: photos) { _, items in
            guard !items.isEmpty else { return }
            photos = []
            add {
                var files = [PickedFile]()
                for item in items {
                    if let file = try? await item.loadTransferable(type: PickedFile.self) {
                        files.append(file)
                    } else {
                        model.failure = .fileProblem
                    }
                }
                return files
            }
        }
    }

    @ViewBuilder private var selection: some View {
        let items = model.selection
        if !items.isEmpty {
            StadeSectionLabel(model.filesSummary(items.count, items.reduce(0) { $0 + $1.size }))
            ForEach(Array(items.enumerated()), id: \.element.id) { index, item in
                StadeRow(
                    title: item.path, subtitle: model.size(item.size) + (item.isRisky ? " · " + model.strings(.riskyFile) : ""),
                    systemImage: item.isRisky ? "exclamationmark.triangle.fill" : "doc.fill", position: .at(index, of: items.count)
                ) {
                    RemoveButton(label: model.strings(.remove) + " " + item.path) { Task { await model.discard([item]) } }
                }
            }
        }
    }

    @ViewBuilder private var recipients: some View {
        Recipients(target: $target)
        Button(model.strings(.send)) {
            guard let target else { return }
            Task { await model.send(to: target) }
        }
        .buttonStyle(StadeFilledButtonStyle())
        .disabled(!model.isOnline || model.selection.isEmpty || !model.snapshot.devices.contains { $0.id == target })
        .accessibilityIdentifier("send")
        .padding(.vertical, 16)
    }

    private var others: some View {
        VStack(spacing: 2) {
            NavigationLink {
                TextScreen()
            } label: {
                StadeRow(title: model.strings(.textTitle), subtitle: model.strings(.textBody), systemImage: "text.alignleft", position: .top) { Chevron() }
            }
            .accessibilityIdentifier("openText")
            NavigationLink {
                OpenBeamScreen()
            } label: {
                StadeRow(title: model.strings(.beamOpen), subtitle: model.strings(.beamOpenBody), systemImage: "link", position: .bottom) { Chevron() }
            }
            .accessibilityIdentifier("openBeam")
        }
        .buttonStyle(StadePressStyle())
        .padding(.vertical, 8)
    }

    private func add(_ load: @escaping @MainActor () async -> [PickedFile]) {
        loading = true
        Task {
            await model.add(await load())
            loading = false
        }
    }
}

struct Recipients: View {
    @Environment(AppModel.self) private var model
    @Binding var target: Data?

    var body: some View {
        let devices = model.snapshot.devices
        StadeSectionLabel(model.strings(.sendTo))
        if devices.isEmpty {
            StadeEmptyState(
                systemImage: "laptopcomputer.and.iphone", title: model.strings(.noDevicesTitle), message: model.strings(.noDevicesBody)
            )
        } else {
            ForEach(Array(devices.enumerated()), id: \.element.id) { index, device in
                RowButton(
                    title: device.label, subtitle: device.beemId, systemImage: device.symbol, position: .at(index, of: devices.count),
                    identifier: "recipient-\(index)"
                ) { target = device.id } trailing: {
                    Image(systemName: target == device.id ? "checkmark.circle.fill" : "circle").accessibilityHidden(true)
                }
                .accessibilityAddTraits(target == device.id ? .isSelected : [])
            }
        }
    }
}
