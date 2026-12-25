import BeemioKit
import QuickLook
import StadeUI
import SwiftUI

struct ActivityScreen: View {
    @Environment(AppModel.self) private var model
    @State private var preview: URL?
    @State private var deleting: ReceivedFile?

    var body: some View {
        NavigationStack {
            Screen {
                let transfers = model.snapshot.transfers
                if transfers.isEmpty {
                    StadeEmptyState(
                        systemImage: "arrow.up.arrow.down", title: model.strings(.activityEmptyTitle), message: model.strings(.activityEmptyBody)
                    )
                }
                ForEach(transfers) { TransferCard(transfer: $0).padding(.vertical, 4) }
                StadeSectionLabel(model.strings(.receivedFiles))
                files
            }
            .navigationTitle(model.strings(.tabActivity))
            .toolbar {
                if model.snapshot.transfers.contains(where: { !$0.status.isActive }) {
                    Button(model.strings(.clear)) { Task { await model.perform { await $0.clearFinishedTransfers() } } }
                }
            }
        }
        .quickLookPreview($preview)
        .task { await model.refreshReceived() }
        .alert(
            model.strings(.deleteFileTitle, deleting?.path ?? ""),
            isPresented: Binding { deleting != nil } set: { if !$0 { deleting = nil } }, presenting: deleting
        ) { file in
            Button(model.strings(.delete), role: .destructive) { Task { await model.delete(file) } }
            Button(model.strings(.cancel), role: .cancel) {}
        } message: { _ in
            Text(model.strings(.deleteFileBody))
        }
    }

    @ViewBuilder private var files: some View {
        let received = model.received
        if received.isEmpty {
            Text(model.strings(.receivedEmpty)).modifier(QuietText()).padding(12)
        }
        ForEach(Array(received.enumerated()), id: \.element.id) { index, file in
            Button { preview = file.url } label: {
                StadeRow(
                    title: file.path, subtitle: model.size(file.size) + (file.isRisky ? " · " + model.strings(.riskyFile) : ""),
                    systemImage: file.isRisky ? "exclamationmark.triangle.fill" : "doc.fill", position: .at(index, of: received.count)
                ) { Color.clear.frame(width: 88) }
            }
            .buttonStyle(StadePressStyle())
            .disabled(file.isRisky)
            .accessibilityIdentifier("received-\(index)")
            .overlay(alignment: .trailing) {
                HStack(spacing: 0) {
                    ShareLink(item: file.url) { Image(systemName: "square.and.arrow.up").modifier(IconTarget()) }
                        .buttonStyle(.plain)
                        .accessibilityLabel(model.strings(.share) + " " + file.path)
                        .accessibilityIdentifier("share-\(index)")
                    RemoveButton(label: model.strings(.delete) + " " + file.path, systemImage: "trash") { deleting = file }
                        .accessibilityIdentifier("delete-\(index)")
                }
                .padding(.trailing, 16)
            }
        }
    }
}

struct TransferCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let transfer: TransferSummary

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                Image(systemName: transfer.direction == .incoming ? "arrow.down" : "arrow.up").accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(transfer.fileCount == 1 ? transfer.firstName : model.strings.plural(.fileCount, transfer.fileCount))
                        .font(StadeFont.titleMedium)
                    Text(model.strings(transfer.direction == .incoming ? .fromPeer : .toPeer, transfer.peerLabel))
                        .font(StadeFont.bodySmall)
                        .foregroundStyle(palette.onSurfaceVariant.color)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if transfer.status.isActive {
                    RemoveButton(label: model.strings(.cancel)) {
                        Task { await model.perform { await $0.cancel(transfer: transfer.id) } }
                    }
                }
            }
            StadeMeter(
                fraction: transfer.totalBytes > 0 ? Double(transfer.bytesDone) / Double(transfer.totalBytes) : (transfer.status == .done ? 1 : 0),
                tint: tint, label: model.strings(transfer.status.text),
                detail: model.size(transfer.bytesDone) + " / " + model.size(transfer.totalBytes)
            )
        }
        .padding(16)
        .background(palette.surfaceContainer.color, in: RoundedRectangle(cornerRadius: StadeRadius.large, style: .continuous))
    }

    private var tint: Color {
        switch transfer.status {
        case .done: StadeSignal.excellent
        case .failed: StadeSignal.critical
        case .declined, .cancelled, .resuming: StadeSignal.weak
        case .preparing, .waiting, .transferring: palette.primary.color
        }
    }
}

extension TransferStatus {
    var text: TextKey {
        switch self {
        case .preparing: .statusPreparing
        case .waiting: .statusWaiting
        case .transferring: .statusTransferring
        case .resuming: .statusResuming
        case .done: .statusDone
        case .declined: .statusDeclined
        case .cancelled: .statusCancelled
        case .failed: .statusFailed
        }
    }
}
