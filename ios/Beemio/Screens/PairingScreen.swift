import BeemioKit
import CoreImage.CIFilterBuiltins
import StadeUI
import SwiftUI

struct PairingScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var showsCode = true
    @State private var kind: PairKind
    let onDone: () -> Void

    init(initialKind: PairKind, onDone: @escaping () -> Void) {
        _kind = State(initialValue: initialKind)
        self.onDone = onDone
    }

    var body: some View {
        Page(bottom: 8) {
            CircleBackButton(action: onDone).padding(.leading, 16).padding(.top, 12)
            ScreenTitle(model.strings(kind == .ownDevice ? .pairDevice : .addContact))
            SegmentedRow(first: model.strings(.showCode), second: model.strings(.enterCode), isFirst: $showsCode)
                .padding(.horizontal, 16)
                .padding(.bottom, 16)
            switch model.snapshot.pairing {
            case nil:
                if showsCode {
                    ShowCodeCard(kind: kind)
                    Button(model.strings(kind == .ownDevice ? .pairPersonToggle : .pairOwnToggle)) {
                        kind = kind == .ownDevice ? .contact : .ownDevice
                    }
                    .buttonStyle(.plainAction(palette.onSurfaceVariant))
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .accessibilityIdentifier("pairToggle")
                } else {
                    EnterCodeCard()
                }
            case .connecting: connecting
            case .paired(let label):
                CardSurface {
                    Text(model.strings(.pairSuccess, label))
                        .typography(.titleMedium)
                        .foregroundStyle(BeemColor.online)
                        .padding(.vertical, 8)
                        .accessibilityIdentifier("paired")
                }
            case .failed(let problem): failed(problem)
            }
        }
        .modifier(EdgeBack(action: onDone))
        .task(id: model.snapshot.pairing) {
            guard case .paired = model.snapshot.pairing, (try? await Task.sleep(for: .milliseconds(1400))) != nil else { return }
            onDone()
        }
        .onDisappear {
            clear()
            Task { await model.perform { await $0.dropInvite() } }
        }
    }

    private var connecting: some View {
        CardSurface {
            HStack(spacing: 0) {
                BusyRow(text: model.strings(.pairConnecting))
                Button(model.strings(.cancel)) { Task { await model.perform { await $0.cancelPairing() } } }
                    .buttonStyle(.plainAction(palette.onSurfaceVariant))
                    .accessibilityIdentifier("cancelPairing")
            }
        }
    }

    private func failed(_ problem: PairingProblem) -> some View {
        CardSurface {
            ErrorText(text: model.strings(problem.text), style: .bodyLarge)
            Button(model.strings(.back), action: clear).buttonStyle(.plainAction).accessibilityIdentifier("pairAgain")
        }
    }

    private func clear() {
        Task { await model.perform { await $0.clearPairingStatus() } }
    }
}

private struct SegmentedRow: View {
    @Environment(\.stadePalette) private var palette
    let first: String
    let second: String
    @Binding var isFirst: Bool

    var body: some View {
        HStack(spacing: 0) {
            segment(first, isSelected: isFirst, identifier: "showCode") { isFirst = true }
            Rectangle().fill(palette.outline.color).frame(width: 1)
            segment(second, isSelected: !isFirst, identifier: "enterCode") { isFirst = false }
        }
        .fixedSize(horizontal: false, vertical: true)
        .clipShape(Capsule())
        .overlay { Capsule().strokeBorder(palette.outline.color, lineWidth: 1) }
    }

    private func segment(_ title: String, isSelected: Bool, identifier: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 8) {
                if isSelected { Icon(.check, size: 18) }
                Text(title).typography(.labelLarge).multilineTextAlignment(.center)
            }
            .foregroundStyle((isSelected ? palette.onSecondaryContainer : palette.onBackground).color)
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, minHeight: 44, maxHeight: .infinity)
            .background(isSelected ? palette.secondaryContainer.color : .clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier(identifier)
    }
}

extension PairingProblem {
    var text: TextKey {
        switch self {
        case .invalidCode: .invalidCode
        case .beamLink: .beamLinkElsewhere
        case .expiredCode: .expiredCode
        case .ownCode: .ownCode
        case .transportMissing, .unreachable: .pairUnreachable
        case .declined: .pairDeclined
        case .timedOut: .pairTimedOut
        case .removedDevice: .pairRemovedDevice
        case .rejected: .pairRejected
        }
    }
}

private struct ShowCodeCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let kind: PairKind

    var body: some View {
        CardSurface {
            if model.snapshot.connection == .online, let invite = model.snapshot.invite, invite.kind == kind {
                Text(model.strings(.showCodeHint)).typography(.bodyMedium).foregroundStyle(palette.onSurfaceVariant.color)
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    if invite.expiresAt > context.date {
                        VStack(spacing: 8) {
                            CodeImage(text: invite.code)
                                .accessibilityLabel(model.strings(.codeField))
                                .accessibilityIdentifier("qr")
                                .frame(maxWidth: .infinity)
                            CodeRow(expiresAt: invite.expiresAt, now: context.date) { model.copy(invite.code, expiresAfter: 120) }
                        }
                        .padding(.top, 12)
                    } else {
                        VStack(alignment: .leading, spacing: 8) {
                            ErrorText(text: model.strings(.expiredCode))
                            Button(model.strings(.showCode)) { Task { await create() } }
                                .buttonStyle(.plainAction)
                                .accessibilityIdentifier("renewCode")
                        }
                        .padding(.top, 12)
                    }
                }
            } else {
                BusyRow(text: model.strings(.waitingForTor)).accessibilityIdentifier("waitingForTor")
            }
        }
        .task(id: Need(kind: kind, isOnline: model.snapshot.connection == .online)) {
            guard model.snapshot.connection == .online, model.snapshot.pairing == nil else { return }
            if let invite = model.snapshot.invite, invite.kind == kind, invite.expiresAt > .now { return }
            await create()
        }
    }

    private struct Need: Equatable {
        let kind: PairKind
        let isOnline: Bool
    }

    private func create() async {
        await model.perform { try await $0.createInvite(kind) }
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
                .padding(24)
                .background(.white, in: RoundedRectangle(cornerRadius: 20))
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

private struct EnterCodeCard: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var code = ""

    var body: some View {
        CardSurface {
            HStack(spacing: 8) {
                Text(model.strings(.enterCodeHint))
                    .typography(.bodyMedium)
                    .foregroundStyle(palette.onSurfaceVariant.color)
                    .frame(maxWidth: .infinity, alignment: .leading)
                PasteAction { code = $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            }
            CodeScanner(onCode: connect).padding(.top, 8)
            OutlinedField(
                title: model.strings(.codeField),
                text: Binding { code } set: { code = $0.trimmingCharacters(in: .whitespacesAndNewlines) },
                identifier: "code", lines: 2...6, isCode: true
            )
            .padding(.top, 8)
            Button(model.strings(.connect)) { connect(code) }
                .buttonStyle(.capsule(fills: true))
                .disabled(code.isEmpty)
                .padding(.top, 8)
                .accessibilityIdentifier("connect")
        }
    }

    private func connect(_ text: String) {
        Task { await model.perform { try await $0.pair(code: text) } }
    }
}
