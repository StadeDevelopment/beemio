import BeemioKit
import StadeUI
import SwiftUI
import UIKit

struct OnboardingScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var label = UIDevice.current.name
    @State private var choosesPin = false

    var body: some View {
        ScrollView {
            Group {
                if choosesPin {
                    VStack(spacing: 16) {
                        NewPinFlow(title: .newPinTitle, message: .newPinBody, isDisabled: model.busy) { pin in
                            Task { await model.create(label: label, pin: pin) }
                        }
                        if model.busy { ProgressView().accessibilityLabel(model.strings(.loading)) }
                        Button(model.strings(.back)) { choosesPin = false }.frame(minHeight: 44).disabled(model.busy)
                    }
                } else {
                    welcome
                }
            }
            .padding(24)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private var welcome: some View {
        VStack(alignment: .leading, spacing: 20) {
            BeemioMark.shape.fill(palette.onBackground.color).frame(width: 64, height: 64).padding(.top, 24).accessibilityHidden(true)
            Text(model.strings(.welcomeTitle)).font(StadeFont.headline).accessibilityAddTraits(.isHeader)
            Text(model.strings(.welcomeBody)).foregroundStyle(palette.onSurfaceVariant.color)
            point("lock.fill", .welcomePointCrypto)
            point("checkmark.seal.fill", .welcomePointVerify)
            if !model.isOnline { point("exclamationmark.triangle.fill", .welcomePointOffline) }
            VStack(alignment: .leading, spacing: 6) {
                Text(model.strings(.deviceName)).font(StadeFont.label).foregroundStyle(palette.onSurfaceVariant.color)
                TextField(model.strings(.deviceName), text: $label)
                    .autocorrectionDisabled()
                    .submitLabel(.done)
                    .accessibilityIdentifier("deviceName")
                    .modifier(StadeFieldBackground())
            }
            Button(model.strings(.getStarted)) { choosesPin = true }
                .buttonStyle(StadeFilledButtonStyle())
                .disabled(label.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .accessibilityIdentifier("getStarted")
        }
    }

    private func point(_ symbol: String, _ text: TextKey) -> some View {
        Label { Text(model.strings(text)) } icon: { Image(systemName: symbol).frame(width: 24) }
    }
}

struct LockScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var confirmsReset = false

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                BeemioMark.shape.fill(palette.onBackground.color).frame(width: 44, height: 44).accessibilityHidden(true)
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    let until = model.lockoutUntil.flatMap { $0 > context.date ? $0 : nil }
                    PinPad(
                        title: model.strings(.lockTitle), message: model.strings(.lockBody),
                        problem: until.map { model.strings(.lockedOut, model.remaining(until: $0, at: context.date)) }
                            ?? model.unlockProblem.map { model.strings($0) },
                        isDisabled: model.busy || until != nil
                    ) { pin in Task { await model.unlock(pin: pin) } }
                }
                if model.canUseBiometrics {
                    Button { Task { await model.unlockWithBiometrics() } } label: {
                        Label(
                            model.strings(.useBiometric, model.biometricAvailability.name),
                            systemImage: model.biometricAvailability.symbol
                        )
                        .frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("biometrics")
                }
                ResetButton(confirms: $confirmsReset)
            }
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .task { if model.suggestsBiometrics { await model.unlockWithBiometrics() } }
    }
}

struct ResetButton: View {
    @Environment(AppModel.self) private var model
    @Binding var confirms: Bool

    var body: some View {
        Button(model.strings(.reset), role: .destructive) { confirms = true }
            .frame(minHeight: 44)
            .accessibilityIdentifier("reset")
            .modifier(ResetAlert(confirms: $confirms))
    }
}

struct ResetAlert: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var confirms: Bool

    func body(content: Content) -> some View {
        content.alert(model.strings(.resetTitle), isPresented: $confirms) {
            Button(model.strings(.resetConfirm), role: .destructive) { Task { await model.reset() } }
            Button(model.strings(.cancel), role: .cancel) {}
        } message: {
            Text(model.strings(.resetBody))
        }
    }
}
