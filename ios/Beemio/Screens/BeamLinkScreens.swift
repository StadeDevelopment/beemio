import BeemioKit
import StadeUI
import SwiftUI

struct BeamLinkCard: View {
    @Environment(AppModel.self) private var model
    @State private var lifetime = BeamLifetime.oneHour

    var body: some View {
        Card {
            Text(model.strings(.beamTitle)).font(StadeFont.titleMedium).accessibilityAddTraits(.isHeader)
            if let beam = model.snapshot.beam {
                BeamStatusView(beam: beam)
            } else {
                Text(model.strings(.beamBody)).font(StadeFont.bodySmall)
                Picker(model.strings(.beamLifetime), selection: $lifetime) {
                    ForEach(BeamLifetime.allCases, id: \.self) { Text(model.name(of: $0)).tag($0) }
                }
                .pickerStyle(.segmented)
                .accessibilityIdentifier("beamLifetime")
                Button(model.strings(.beamCreate)) { Task { await model.createBeam(lifetime) } }
                    .buttonStyle(StadeFilledButtonStyle(.tonal))
                    .disabled(!model.isOnline || model.selection.isEmpty)
                    .accessibilityIdentifier("createBeam")
            }
        }
    }
}

private struct BeamStatusView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let beam: BeamSummary

    var body: some View {
        Text(model.filesSummary(beam.fileCount, beam.totalBytes)).font(StadeFont.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
        if let code = beam.code {
            if beam.needsRetry { ErrorText(text: model.strings(.beamRetry)) }
            Text(model.strings(.beamReadyHint))
            CodeImage(text: code)
                .accessibilityLabel(model.strings(.beamField))
                .accessibilityIdentifier("beamCode")
                .frame(maxWidth: .infinity)
            TimelineView(.periodic(from: .now, by: 1)) { context in
                Text(model.strings(.expiresIn, model.remaining(until: beam.expiresAt, at: context.date))).monospacedDigit()
            }
            Notice(title: model.strings(.beamCareTitle), message: model.strings(.beamShareWarning))
            Button(model.strings(.copy)) { model.copy(code, expiresAfter: 120) }
                .buttonStyle(StadeFilledButtonStyle(.tonal))
                .accessibilityIdentifier("copyBeam")
        } else {
            HStack(spacing: 12) {
                if beam.phase.isActive { ProgressView() }
                Text(model.strings(beam.phase.text))
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("beamStatus")
        }
        if beam.phase.isActive {
            Button(model.strings(.cancel)) { Task { await model.perform { await $0.cancelBeam() } } }
                .buttonStyle(StadeFilledButtonStyle(.tonal))
                .accessibilityIdentifier("cancelBeam")
        } else {
            Button(model.strings(.close)) { Task { await model.perform { await $0.dismissBeam() } } }
                .buttonStyle(StadeFilledButtonStyle(.tonal))
                .accessibilityIdentifier("dismissBeam")
        }
    }
}

struct OpenBeamScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var code = ""

    var body: some View {
        Screen {
            OfflineNotice()
            VStack(alignment: .leading, spacing: 16) {
                Text(model.strings(.beamOpenHint)).modifier(QuietText())
                switch model.snapshot.beamOpening {
                case .connecting, .connected:
                    HStack(spacing: 12) {
                        ProgressView()
                        Text(model.strings(.beamConnecting))
                        Spacer()
                        TextButton(title: model.strings(.cancel)) { Task { await model.perform { await $0.cancelBeamOpening() } } }
                    }
                case .failed(let problem):
                    ErrorText(text: model.strings(problem.text))
                    entry
                case nil: entry
                }
            }
            .padding(.top, 8)
        }
        .navigationTitle(model.strings(.beamOpen))
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: model.snapshot.beamOpening) { old, new in
            if new == .connected || (old == .connected && new == nil) { dismiss() }
        }
        .onDisappear { Task { await model.perform { await $0.clearBeamOpening() } } }
    }

    @ViewBuilder private var entry: some View {
        if model.isOnline { CodeScanner { open($0) } }
        CodeEntry(
            code: $code, label: model.strings(.beamField), action: model.strings(.connect), identifier: "beamLink", isEnabled: model.isOnline
        ) { open($0) }
    }

    private func open(_ text: String) {
        Task { await model.perform { try await $0.openBeam(code: text) } }
    }
}

extension BeamPhase {
    var text: TextKey {
        switch self {
        case .preparing: .beamPreparing
        case .ready: .beamReadyHint
        case .sending: .beamSending
        case .done: .beamDone
        case .expired: .beamExpired
        case .cancelled: .beamCancelled
        case .failed: .beamFailed
        }
    }
}

extension BeamProblem {
    var text: TextKey {
        switch self {
        case .invalidLink: .beamInvalid
        case .pairingCode: .beamIsPairingCode
        case .expiredLink: .beamLinkExpired
        case .transportMissing: .offlineBody
        case .unreachable: .beamUnreachable
        case .rejected: .beamRejected
        }
    }
}

extension AppModel {
    func name(of lifetime: BeamLifetime) -> String {
        Duration.seconds(lifetime.rawValue)
            .formatted(.units(allowed: [lifetime == .tenMinutes ? .minutes : .hours], width: .abbreviated).locale(language.locale))
    }
}
