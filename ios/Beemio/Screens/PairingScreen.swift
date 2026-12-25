import BeemioKit
import CoreImage.CIFilterBuiltins
import StadeUI
import SwiftUI

struct PairingScreen: View {
    private enum Mode {
        case show
        case enter
    }

    @Environment(AppModel.self) private var model
    @State private var mode = Mode.show
    let kind: PairKind

    var body: some View {
        Screen {
            Picker(model.strings(.pairNow), selection: $mode) {
                Text(model.strings(.showCode)).tag(Mode.show)
                Text(model.strings(.enterCode)).tag(Mode.enter)
            }
            .pickerStyle(.segmented)
            .padding(.vertical, 12)
            status
            switch mode {
            case .show: ShowCodeView(kind: kind)
            case .enter: EnterCodeView()
            }
        }
        .navigationTitle(model.strings(kind == .ownDevice ? .pairDevice : .addContact))
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: mode) { clear() }
        .onDisappear {
            clear()
            Task { await model.perform { await $0.dropInvite() } }
        }
    }

    @ViewBuilder private var status: some View {
        switch model.snapshot.pairing {
        case nil: EmptyView()
        case .connecting:
            HStack(spacing: 12) {
                ProgressView()
                Text(model.strings(.pairConnecting))
                Spacer()
                Button(model.strings(.cancel)) { Task { await model.perform { await $0.cancelPairing() } } }
            }
            .padding(12)
        case .paired(let label):
            Label(model.strings(.pairSuccess, label), systemImage: "checkmark.circle.fill")
                .padding(12)
                .accessibilityIdentifier("paired")
        case .failed(let problem):
            ErrorText(text: model.strings(problem.text)).padding(12)
        }
    }

    private func clear() {
        Task { await model.perform { await $0.clearPairingStatus() } }
    }
}

extension PairingProblem {
    var text: TextKey {
        switch self {
        case .invalidCode: .invalidCode
        case .beamLink: .beamLinkUnsupported
        case .expiredCode: .expiredCode
        case .ownCode: .ownCode
        case .transportMissing: .offlinePairing
        case .unreachable: .pairUnreachable
        case .declined: .pairDeclined
        case .timedOut: .pairTimedOut
        case .removedDevice: .pairRemovedDevice
        case .rejected: .pairRejected
        }
    }
}

private struct ShowCodeView: View {
    @Environment(AppModel.self) private var model
    let kind: PairKind

    var body: some View {
        VStack(spacing: 16) {
            if !model.isOnline {
                Notice(title: model.strings(.offlineTitle), message: model.strings(.offlineCodeBody)).accessibilityIdentifier("offlineCode")
            }
            if let invite = model.snapshot.invite, invite.kind == kind {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    if invite.expiresAt > context.date {
                        VStack(spacing: 16) {
                            CodeImage(text: invite.code)
                                .accessibilityLabel(model.strings(.codeField))
                                .accessibilityIdentifier("qr")
                            Text(model.strings(.expiresIn, model.remaining(until: invite.expiresAt, at: context.date)))
                                .monospacedDigit()
                        }
                    } else {
                        ErrorText(text: model.strings(.expiredCode))
                        Button(model.strings(.showCode), action: create).buttonStyle(StadeFilledButtonStyle())
                    }
                }
                Text(model.strings(.showCodeHint)).multilineTextAlignment(.center).foregroundStyle(.secondary)
                Button(model.strings(.copy)) { model.copy(invite.code, expiresAfter: 120) }
                    .buttonStyle(StadeFilledButtonStyle(.tonal))
                    .accessibilityIdentifier("copyCode")
            } else if model.snapshot.pairing == nil {
                ProgressView().accessibilityLabel(model.strings(.loading)).onAppear(perform: create)
            }
        }
        .frame(maxWidth: .infinity)
    }

    private func create() {
        Task { await model.perform { try await $0.createInvite(kind) } }
    }
}

struct CodeImage: View {
    let text: String

    var body: some View {
        if let image = Self.render(text) {
            Image(decorative: image, scale: 1)
                .interpolation(.none)
                .resizable()
                .scaledToFit()
                .padding(16)
                .background(.white, in: RoundedRectangle(cornerRadius: StadeRadius.large, style: .continuous))
                .frame(maxWidth: 300)
                .accessibilityElement()
        }
    }

    static func render(_ text: String) -> CGImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        return CIContext().createCGImage(output, from: output.extent)
    }
}

private struct EnterCodeView: View {
    @Environment(AppModel.self) private var model
    @State private var code = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(model.strings(.enterCodeHint)).foregroundStyle(.secondary)
            CodeScanner { scanned in connect(scanned) }
            TextField(model.strings(.codeField), text: $code, axis: .vertical)
                .lineLimit(1...4)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.asciiCapable)
                .font(.footnote.monospaced())
                .accessibilityIdentifier("code")
                .padding(.vertical, 8)
                .modifier(StadeFieldBackground())
            HStack(spacing: 12) {
                PasteButton(payloadType: String.self) { values in
                    let pasted = values.first ?? ""
                    Task { @MainActor in code = pasted }
                }
                .buttonBorderShape(.capsule)
                Button(model.strings(.connect)) { connect(code) }
                    .buttonStyle(StadeFilledButtonStyle())
                    .disabled(code.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || model.snapshot.pairing == .connecting)
                    .accessibilityIdentifier("connect")
            }
        }
    }

    private func connect(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        Task { await model.perform { try await $0.pair(code: trimmed) } }
    }
}
