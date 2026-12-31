import BeemioKit
import StadeUI
import SwiftUI
import UIKit

struct OnboardingScreen: View {
    private static let points: [TextKey] = [.welcomePointCrypto, .welcomePointTor, .welcomePointVerify]

    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var label = BeemioNode.fitted(label: UIDevice.current.name)
    @State private var choosesPin = false
    @State private var hasFailed = false

    var body: some View {
        if model.busy {
            BusyRow(text: model.strings(.generatingKeys)).fixedSize().accessibilityIdentifier("generatingKeys")
        } else if choosesPin {
            PinSetupScreen(mode: .create, onCreated: create) { choosesPin = false }
        } else {
            welcome
        }
    }

    private var welcome: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                BrandMark(size: 56).padding(.top, 56)
                Text("BEEMIO").typography(.labelMedium).foregroundStyle(palette.onSurfaceVariant.color).padding(.top, 16)
                Text(model.strings(.welcomeTitle)).typography(.headlineLarge).padding(.top, 12).accessibilityAddTraits(.isHeader)
                Text(model.strings(.welcomeBody)).typography(.bodyLarge).foregroundStyle(palette.onSurfaceVariant.color).padding(.top, 16)
                VStack(alignment: .leading, spacing: 14) {
                    ForEach(Self.points, id: \.self) { point in
                        HStack(spacing: 12) {
                            Icon(.checkCircleOutlined, size: 20)
                            Text(model.strings(point)).typography(.bodyMedium)
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
                .padding(.top, 28)
                OutlinedField(
                    title: model.strings(.deviceName), text: Binding { label } set: { label = BeemioNode.fitted(label: $0) },
                    identifier: "deviceName"
                )
                .padding(.top, 40)
                if hasFailed { ErrorText(text: model.strings(.storageFailed)).padding(.top, 12) }
                Button(model.strings(.getStarted)) { choosesPin = true }
                    .buttonStyle(.capsule(fills: true))
                    .padding(.top, 20)
                    .padding(.bottom, 48)
                    .accessibilityIdentifier("getStarted")
            }
            .frame(maxWidth: 520, alignment: .leading)
            .padding(.horizontal, 28)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private func create(_ pin: String) {
        choosesPin = false
        Task {
            await model.create(label: label, pin: pin)
            hasFailed = model.failure != nil
            if hasFailed { model.failure = nil }
        }
    }
}

struct LockScreen: View {
    @Environment(AppModel.self) private var model
    @State private var pin = ""
    @State private var error: String?
    @State private var confirmsReset = false

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            if model.unlockProblem == .deviceKeyMissing {
                BlockedMessage(text: model.strings(.deviceKeyMissing)) { confirmsReset = true }
            } else {
                entry(until: model.lockoutUntil.flatMap { $0 > context.date ? $0 : nil }, now: context.date)
            }
        }
        .task { if model.suggestsBiometrics { await model.unlockWithBiometrics() } }
        .onDisappear { pin = "" }
        .modifier(ResetDialog(isPresented: $confirmsReset))
        .dialogHost()
    }

    private func entry(until: Date?, now: Date) -> some View {
        PinScreen(
            title: nil, subtitle: model.strings(until == nil ? .lockBody : .tooManyAttempts), pin: $pin, error: error,
            status: status(until: until, now: now), isBusy: model.busy, isEnabled: until == nil, onSubmit: submit
        ) {
            VStack(spacing: 0) {
                if model.canUseBiometrics, model.unlockProblem != .biometricPinRequired {
                    Button { Task { await model.unlockWithBiometrics() } } label: {
                        IconLabel(
                            icon: model.biometricAvailability.icon, title: model.strings(.useBiometric, model.biometricAvailability.name), size: 18
                        )
                    }
                    .disabled(until != nil || model.busy)
                    .accessibilityIdentifier("biometrics")
                }
                Button(model.strings(.forgotPin)) { confirmsReset = true }.accessibilityIdentifier("reset")
            }
            .buttonStyle(.plainAction)
        }
    }

    private func status(until: Date?, now: Date) -> String? {
        if let until { return model.strings(.retryIn, model.remaining(until: until, at: now)) }
        guard error == nil, let problem = model.unlockProblem, problem != .pinWrong else { return nil }
        return model.strings(problem)
    }

    private func submit() {
        let entered = pin
        Task {
            await model.unlock(pin: entered)
            guard model.stage == .locked else { return }
            guard model.unlockProblem == .pinWrong || model.lockoutUntil != nil else {
                pin = ""
                return
            }
            error = model.strings(.pinWrong)
            try? await Task.sleep(for: .milliseconds(700))
            pin = ""
            error = nil
        }
    }
}

struct BlockedScreen: View {
    @State private var confirmsReset = false
    let message: String
    let offersReset: Bool

    var body: some View {
        BlockedMessage(text: message, onReset: offersReset ? { confirmsReset = true } : nil)
            .modifier(ResetDialog(isPresented: $confirmsReset))
            .dialogHost()
    }
}

private struct BlockedMessage: View {
    @Environment(AppModel.self) private var model
    let text: String
    let onReset: (() -> Void)?

    var body: some View {
        GeometryReader { area in
            ScrollView {
                VStack(spacing: 0) {
                    Text(model.strings(.lockTitle)).typography(.titleLarge).accessibilityAddTraits(.isHeader)
                    Text(text).typography(.bodyMedium).frame(maxWidth: 420).padding(.top, 16).accessibilityIdentifier("blockedMessage")
                    if let onReset {
                        Button(model.strings(.reset), action: onReset)
                            .buttonStyle(.capsule(.secondary))
                            .padding(.top, 24)
                            .accessibilityIdentifier("reset")
                    }
                }
                .multilineTextAlignment(.center)
                .padding(24)
                .frame(maxWidth: .infinity, minHeight: area.size.height)
            }
        }
    }
}

struct ResetDialog: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var isPresented: Bool

    func body(content: Content) -> some View {
        content.dialog("reset", isPresented: isPresented, dismiss: { isPresented = false }) {
            DialogCard(icon: .warningAmber, title: model.strings(.resetTitle)) { Text(model.strings(.resetBody)) } actions: {
                Button(model.strings(.cancel)) { isPresented = false }.buttonStyle(.plainAction).accessibilityIdentifier("dialogCancel")
                Button(model.strings(.resetConfirm)) {
                    isPresented = false
                    Task { await model.reset() }
                }
                .buttonStyle(.capsule(.destructive))
                .accessibilityIdentifier("dialogConfirm")
            }
        }
    }
}
