import BeemioKit
import StadeUI
import SwiftUI

struct BeamCreateCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var lifetime = BeamLifetime.oneHour

    var body: some View {
        CardSurface {
            Text(model.strings(.beamTitle)).typography(.titleMedium)
            Text(model.strings(.beamBody)).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { chips }
                VStack(alignment: .leading, spacing: 0) { chips }
            }
            .padding(.top, 10)
            Button(model.strings(.beamCreate)) { Task { await model.createBeam(lifetime) } }
                .buttonStyle(.capsule(.secondary))
                .disabled(!model.canSend)
                .padding(.top, 10)
                .accessibilityIdentifier("createBeam")
        }
    }

    private var chips: some View {
        ForEach(BeamLifetime.allCases, id: \.self) { option in
            let isSelected = option == lifetime
            let shape = RoundedRectangle(cornerRadius: 8)
            Button { lifetime = option } label: {
                Text(model.strings(option.title))
                    .typography(.labelLarge)
                    .foregroundStyle((isSelected ? palette.onSecondaryContainer : palette.onSurfaceVariant).color)
                    .padding(.horizontal, 16)
                    .frame(minHeight: 32)
                    .background(isSelected ? palette.secondaryContainer.color : .clear, in: shape)
                    .overlay { if !isSelected { shape.strokeBorder(palette.outlineVariant.color, lineWidth: 1) } }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(isSelected ? .isSelected : [])
            .accessibilityIdentifier("lifetime-\(option.rawValue)")
        }
    }
}

private extension BeamLifetime {
    var title: TextKey {
        switch self {
        case .tenMinutes: .beamTenMinutes
        case .oneHour: .beamOneHour
        case .oneDay: .beamOneDay
        }
    }
}

struct BeamStatusCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let beam: BeamSummary

    var body: some View {
        CardSurface {
            Text(model.strings(.beamTitle)).typography(.titleMedium)
            Text(model.size(beam.totalBytes) + " · \(beam.fileCount)").typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
            status.padding(.top, 12)
            Button(model.strings(beam.phase.isActive ? .cancel : .close)) {
                Task { await model.perform { beam.phase.isActive ? await $0.cancelBeam() : await $0.dismissBeam() } }
            }
            .buttonStyle(.capsule(.secondary))
            .padding(.top, 12)
            .accessibilityIdentifier(beam.phase.isActive ? "cancelBeam" : "closeBeam")
        }
    }

    @ViewBuilder private var status: some View {
        switch beam.phase {
        case .preparing: BusyRow(text: model.strings(.beamPreparing))
        case .ready: if let code = beam.code { ready(code) }
        case .sending: BusyRow(text: model.strings(.beamSending))
        case .done: Text(model.strings(.beamDone)).typography(.bodyLarge).foregroundStyle(BeemColor.online)
        case .expired: Text(model.strings(.beamExpired)).typography(.bodyLarge)
        case .cancelled: Text(model.strings(.beamCancelled)).typography(.bodyLarge)
        case .failed: ErrorText(text: model.strings(.beamFailed), style: .bodyLarge)
        }
    }

    private func ready(_ code: String) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if beam.needsRetry {
                Text(model.strings(.beamRetry)).typography(.bodyMedium).foregroundStyle(BeemColor.warning)
            }
            Text(model.strings(.beamReadyHint)).typography(.bodyMedium)
            CodeImage(text: code)
                .accessibilityLabel(model.strings(.beamField))
                .accessibilityIdentifier("beamQr")
                .frame(maxWidth: .infinity)
                .padding(.top, 4)
            TimelineView(.periodic(from: .now, by: 1)) { context in
                CodeRow(expiresAt: beam.expiresAt, now: context.date) { model.copy(code, expiresAfter: 120) }
            }
            WarningRow(text: model.strings(.beamShareWarning))
        }
    }
}

struct OpenBeamDialog: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var code = ""
    let onClose: () -> Void

    var body: some View {
        let isConnecting = model.snapshot.beamOpening == .connecting
        DialogCard(title: model.strings(.beamOpenTitle)) {
            if isConnecting {
                BusyRow(text: model.strings(.beamConnecting))
            } else {
                VStack(alignment: .leading, spacing: 10) {
                    Text(model.strings(.beamOpenHint)).typography(.bodySmall)
                    CodeScanner(onCode: open)
                    OutlinedField(title: model.strings(.beamField), text: $code, identifier: "beamLink", lines: 2...4, isCode: true)
                    if case .failed(let problem) = model.snapshot.beamOpening { ErrorText(text: model.strings(problem.text), style: .bodySmall) }
                }
            }
        } actions: {
            if isConnecting {
                Button(model.strings(.cancel)) { Task { await model.perform { await $0.cancelBeamOpening() } } }
                    .buttonStyle(.plainAction)
                    .accessibilityIdentifier("cancelOpening")
            } else {
                Button(model.strings(.cancel), action: onClose).buttonStyle(.plainAction).accessibilityIdentifier("dialogCancel")
                Button(model.strings(.connect)) { open(code) }
                    .buttonStyle(.plainAction)
                    .disabled(trimmed(code).isEmpty)
                    .accessibilityIdentifier("connect")
            }
        }
    }

    private func trimmed(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    private func open(_ text: String) {
        let link = trimmed(text)
        Task { await model.perform { try await $0.openBeam(code: link) } }
    }
}

private extension BeamProblem {
    var text: TextKey {
        switch self {
        case .invalidLink: .beamInvalid
        case .pairingCode: .beamIsPairingCode
        case .expiredLink: .beamLinkExpired
        case .transportMissing, .unreachable: .beamUnreachable
        case .rejected: .beamRejected
        }
    }
}
