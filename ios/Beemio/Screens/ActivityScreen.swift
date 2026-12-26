import BeemioKit
import QuickLook
import StadeUI
import SwiftUI

struct ActivityScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var preview: URL?
    @State private var deleting: ReceivedFile?

    var body: some View {
        Page {
            ScreenTitle(model.strings(.tabActivity))
            LazyVStack(spacing: 10) {
                if model.snapshot.transfers.isEmpty { quiet(.activityEmpty, "activityEmpty") }
                ForEach(model.snapshot.transfers) { TransferCard(transfer: $0) }
            }
            SectionLabel(model.strings(.receivedFiles))
            if model.received.isEmpty { quiet(.receivedEmpty, "receivedEmpty") } else { files }
        }
        .quickLookPreview($preview)
        .task { await model.refreshReceived() }
        .dialog("delete", isPresented: deleting != nil, dismiss: { deleting = nil }) {
            if let file = deleting { DeleteFileDialog(file: file) { deleting = nil } }
        }
    }

    private func quiet(_ text: TextKey, _ identifier: String) -> some View {
        CardSurface {
            Text(model.strings(text))
                .typography(.bodyMedium)
                .foregroundStyle(palette.onSurfaceVariant.color)
                .accessibilityIdentifier(identifier)
        }
    }

    private var files: some View {
        let received = model.received
        return RowGroup {
            ForEach(Array(received.enumerated()), id: \.element.id) { index, file in
                Button { preview = file.url } label: {
                    DeviceRow(title: file.path, subtitle: subtitle(file), icon: file.isRisky ? .warningAmberOutlined : .descriptionOutlined) {
                        Color.clear.frame(width: 88, height: 1)
                    }
                }
                .buttonStyle(RowPressStyle(position: .at(index, of: received.count), tone: palette.surfaceContainer))
                .disabled(file.isRisky)
                .accessibilityIdentifier("received-\(index)")
                .overlay(alignment: .trailing) {
                    HStack(spacing: 0) {
                        ShareLink(item: file.url) { IconTarget(icon: .shareOutlined, size: 20) }
                            .buttonStyle(StadePressStyle())
                            .accessibilityLabel(model.strings(.share) + " " + file.path)
                            .accessibilityIdentifier("share-\(index)")
                        IconButton(icon: .deleteOutlineOutlined, label: model.strings(.delete) + " " + file.path, size: 20) { deleting = file }
                            .accessibilityIdentifier("delete-\(index)")
                    }
                    .padding(.trailing, 8)
                }
            }
        }
    }

    private func subtitle(_ file: ReceivedFile) -> String {
        model.size(file.size) + (file.isRisky ? " · " + model.strings(.riskyFile) : "")
    }
}

private struct DeleteFileDialog: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let file: ReceivedFile
    let onClose: () -> Void

    var body: some View {
        DialogCard(title: model.strings(.deleteFileTitle, file.path)) { Text(model.strings(.deleteFileBody)) } actions: {
            Button(model.strings(.cancel), action: onClose)
                .buttonStyle(.plainAction(palette.onSurfaceVariant))
                .accessibilityIdentifier("dialogCancel")
            Button(model.strings(.delete)) {
                onClose()
                Task { await model.delete(file) }
            }
            .buttonStyle(.plainAction(palette.error))
            .accessibilityIdentifier("dialogConfirm")
        }
    }
}

struct TransferCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let transfer: TransferSummary

    var body: some View {
        CardSurface {
            HStack(spacing: 14) {
                Icon(transfer.direction == .outgoing ? .arrowUpwardOutlined : .arrowDownwardOutlined, size: 20)
                    .frame(width: 40, height: 40)
                    .background(palette.surfaceContainerHigh.color, in: Circle())
                VStack(alignment: .leading, spacing: 0) {
                    Text(transfer.firstName + (transfer.fileCount > 1 ? "  +\(transfer.fileCount - 1)" : ""))
                        .typography(.titleSmall)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Text(model.strings(transfer.direction == .outgoing ? .toPeer : .fromPeer, transfer.peerLabel) + " · " + model.size(transfer.totalBytes))
                        .typography(.bodySmall)
                        .foregroundStyle(palette.onSurfaceVariant.color)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                if transfer.status.isActive {
                    IconButton(icon: .closeOutlined, label: model.strings(.cancel)) {
                        Task { await model.perform { await $0.cancel(transfer: transfer.id) } }
                    }
                    .accessibilityIdentifier("cancelTransfer")
                }
            }
            if isMoving { progress.padding(.top, 6).padding(.bottom, 4) }
            HStack {
                Text(model.strings(transfer.status.text))
                    .foregroundStyle(tint)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityIdentifier("transferStatus")
                if isMoving {
                    Text(model.size(transfer.bytesDone) + " / " + model.size(transfer.totalBytes)).foregroundStyle(palette.onSurfaceVariant.color)
                }
            }
            .typography(.labelMedium)
            .padding(.top, isMoving ? 0 : 6)
            if let detail {
                Text(model.strings(detail)).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
            }
        }
    }

    private var isMoving: Bool { transfer.status == .transferring || transfer.status == .resuming }

    private var progress: some View {
        let fraction = transfer.totalBytes > 0 ? min(1, max(0, Double(transfer.bytesDone) / Double(transfer.totalBytes))) : 1
        return Capsule()
            .fill(palette.surfaceContainerHighest.color)
            .overlay {
                GeometryReader { area in Capsule().fill(palette.onBackground.color).frame(width: area.size.width * fraction) }
            }
            .frame(height: 4)
            .accessibilityElement()
            .accessibilityLabel(model.strings(transfer.status.text))
            .accessibilityValue(fraction.formatted(.percent.precision(.fractionLength(0)).locale(model.language.locale)))
    }

    private var detail: TextKey? {
        if transfer.isUnreachable { return .pairUnreachable }
        return transfer.route == .local ? .viaLan : nil
    }

    private var tint: Color {
        switch transfer.status {
        case .done: BeemColor.online
        case .failed: BeemColor.danger
        case .declined, .resuming: BeemColor.warning
        case .preparing, .waiting, .cancelled: palette.onSurfaceVariant.color
        case .transferring: palette.onBackground.color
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
