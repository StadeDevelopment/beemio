import BeemioKit
import PhotosUI
import StadeUI
import SwiftUI

struct BeamScreen: View {
    private static let shownFiles = 50

    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var picksFiles = false
    @State private var picksPhotos = false
    @State private var photos = [PhotosPickerItem]()
    @State private var isLoading = false
    @State private var opensLink = false
    var onPair: () -> Void = {}

    var body: some View {
        Page {
            ScreenTitle(title: model.strings(.tabBeam)) { TorChip() }
            actions
            if let beam = model.snapshot.beam { BeamStatusCard(beam: beam).padding(.bottom, 14) }
            if model.draft != nil { draft.padding(.bottom, 14) }
            if model.selection.isEmpty { dropZone } else { files }
            SectionLabel(model.strings(.sendTo))
            if model.snapshot.devices.isEmpty { empty } else { recipients }
            if !model.selection.isEmpty, model.snapshot.beam == nil { BeamCreateCard().padding(.top, 14) }
        }
        .fileImporter(isPresented: $picksFiles, allowedContentTypes: [.item], allowsMultipleSelection: true, onCompletion: take)
        .photosPicker(isPresented: $picksPhotos, selection: $photos, maxSelectionCount: 100, preferredItemEncoding: .current)
        .onChange(of: photos) { _, chosen in take(chosen) }
        .dialog("openBeam", isPresented: opensLink, dismiss: dismissLink) {
            OpenBeamDialog(onClose: closeLink)
        }
        .onChange(of: model.snapshot.beamOpening) { _, opening in if opening == .connected { closeLink() } }
    }

    private var actions: some View {
        HStack(spacing: 0) {
            if model.draft == nil {
                Button { model.setDraft("") } label: { IconLabel(icon: .notesOutlined, title: model.strings(.textAction), size: 18) }
                    .accessibilityIdentifier("openText")
            }
            Button { opensLink = true } label: { IconLabel(icon: .linkOutlined, title: model.strings(.beamOpen), size: 18) }
                .disabled(model.snapshot.connection != .online)
                .accessibilityIdentifier("openBeam")
        }
        .buttonStyle(.plainAction)
        .frame(maxWidth: .infinity, alignment: .trailing)
        .padding(.horizontal, 16)
        .padding(.bottom, 14)
    }

    private var draft: some View {
        CardSurface {
            HStack(spacing: 0) {
                Text(model.strings(.textAction)).typography(.titleMedium).frame(maxWidth: .infinity, alignment: .leading)
                PasteAction { model.setDraft($0) }
                IconButton(icon: .closeOutlined, label: model.strings(.remove)) { model.setDraft(nil) }
                    .accessibilityIdentifier("closeText")
            }
            OutlinedField(
                title: model.strings(.textHint), text: Binding { model.draft ?? "" } set: { model.setDraft($0) },
                identifier: "text", lines: 3...8
            )
            .padding(.top, 6)
            if (model.draft ?? "").utf16.count >= BeemioNode.textLimit - 1 {
                Text(model.strings(.textTooLong)).typography(.bodySmall).foregroundStyle(BeemColor.warning).padding(.top, 6)
            }
        }
    }

    private var dropZone: some View {
        VStack(spacing: 6) {
            Icon(.fileUploadOutlined, size: 28)
                .frame(width: 64, height: 64)
                .background(palette.surfaceContainerHigh.color, in: Circle())
                .padding(.bottom, 10)
            Text(model.strings(.chooseFiles)).typography(.titleMedium).accessibilityHidden(true)
            Group {
                Button(model.strings(.chooseFiles)) { picksFiles = true }
                    .buttonStyle(.capsule())
                    .accessibilityIdentifier("chooseFiles")
                Button { picksPhotos = true } label: {
                    IconLabel(icon: .photoLibraryOutlined, title: model.strings(.choosePhotos), size: 18)
                }
                .buttonStyle(.plainAction)
                .accessibilityIdentifier("choosePhotos")
            }
            .disabled(isLoading)
            .padding(.top, 14)
            if isLoading { Spinner().accessibilityHidden(false).accessibilityLabel(model.strings(.loading)) }
        }
        .foregroundStyle(palette.onBackground.color)
        .padding(.vertical, 40)
        .padding(.horizontal, 24)
        .frame(maxWidth: .infinity)
        .background(palette.surfaceContainerLow.color, in: RoundedRectangle(cornerRadius: 28))
        .overlay { RoundedRectangle(cornerRadius: 28).strokeBorder(palette.outlineVariant.color, lineWidth: 1.5) }
        .padding(.horizontal, 16)
    }

    private var files: some View {
        CardSurface {
            HStack(spacing: 0) {
                Text(model.filesSummary(model.selection.count, model.selection.reduce(0) { $0 + $1.size }))
                    .typography(.titleMedium)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Menu {
                    Button(model.strings(.chooseFiles)) { picksFiles = true }
                    Button(model.strings(.choosePhotos)) { picksPhotos = true }
                } label: {
                    Text("+").typography(.titleLarge).frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .foregroundStyle(palette.onBackground.color)
                .disabled(isLoading)
                .accessibilityLabel(model.strings(.chooseFiles))
                .accessibilityIdentifier("addFiles")
                Button(model.strings(.clear)) { Task { await model.discard(model.selection) } }
                    .buttonStyle(.plainAction(palette.onSurfaceVariant))
                    .accessibilityIdentifier("clear")
            }
            ForEach(model.selection.prefix(Self.shownFiles), content: row)
            if isLoading { Spinner().accessibilityHidden(false).accessibilityLabel(model.strings(.loading)) }
        }
    }

    private func row(_ item: OutboxItem) -> some View {
        HStack(spacing: 12) {
            Icon(.descriptionOutlined, size: 20).foregroundStyle(palette.onSurfaceVariant.color)
            VStack(alignment: .leading, spacing: 0) {
                Text(item.path).typography(.bodyMedium).lineLimit(1).truncationMode(.middle)
                HStack(spacing: 8) {
                    Text(model.size(item.size)).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
                    if item.isRisky { Tag(text: model.strings(.riskyFile), color: BeemColor.warning) }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            IconButton(icon: .closeOutlined, label: model.strings(.remove) + " " + item.path) { Task { await model.discard([item]) } }
        }
        .frame(minHeight: 44)
    }

    private var empty: some View {
        CardSurface {
            Text(model.strings(.noDevicesTitle)).typography(.titleMedium)
            Text(model.strings(.noDevicesBody)).typography(.bodyMedium).foregroundStyle(palette.onSurfaceVariant.color)
            Button(model.strings(.pairNow), action: onPair)
                .buttonStyle(.capsule(.secondary))
                .padding(.top, 12)
                .accessibilityIdentifier("pairNow")
        }
    }

    private var recipients: some View {
        let devices = model.snapshot.devices
        return RowGroup {
            ForEach(Array(devices.enumerated()), id: \.element.id) { index, device in
                Button { Task { await model.beam(to: device.id) } } label: {
                    DeviceRow(title: device.label, subtitle: device.beemId, icon: device.icon) {
                        Icon(.send, size: 20).foregroundStyle(model.canSend ? palette.onBackground.color : palette.outline.color)
                    }
                }
                .buttonStyle(RowPressStyle(position: .at(index, of: devices.count), tone: palette.surfaceContainer))
                .disabled(!model.canSend)
                .accessibilityIdentifier("send-\(index)")
            }
        }
    }

    private var dismissLink: (() -> Void)? { model.snapshot.beamOpening == .connecting ? nil : { closeLink() } }

    private func take(_ result: Result<[URL], any Error>) {
        guard case .success(let urls) = result else {
            model.failure = .fileProblem
            return
        }
        add { urls.map { PickedFile(url: $0, isTemporary: false) } }
    }

    private func take(_ chosen: [PhotosPickerItem]) {
        guard !chosen.isEmpty else { return }
        photos = []
        add {
            var files = [PickedFile]()
            for photo in chosen {
                if let file = try? await photo.loadTransferable(type: PickedFile.self) { files.append(file) }
            }
            if files.count < chosen.count { model.failure = .fileProblem }
            return files
        }
    }

    private func add(_ files: @escaping @MainActor () async -> [PickedFile]) {
        isLoading = true
        Task {
            await model.add(await files())
            isLoading = false
        }
    }

    private func closeLink() {
        opensLink = false
        Task { await model.perform { await $0.clearBeamOpening() } }
    }
}
