import BeemioKit
import StadeUI
import SwiftUI

struct PinPad: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @ScaledMetric(relativeTo: .title) private var keySize: CGFloat = 72
    @State private var pin = ""
    @State private var digits = Array(1...9) + [0]
    let title: String
    let message: String
    var problem: String?
    var isDisabled = false
    let onSubmit: (String) -> Void

    var body: some View {
        VStack(spacing: 20) {
            VStack(spacing: 8) {
                Text(title).font(StadeFont.titleLarge).accessibilityAddTraits(.isHeader).accessibilityIdentifier("pinTitle")
                Text(message).foregroundStyle(palette.onSurfaceVariant.color).fixedSize(horizontal: false, vertical: true)
            }
            .multilineTextAlignment(.center)
            dots
            ErrorText(text: problem ?? " ").multilineTextAlignment(.center).opacity(problem == nil ? 0 : 1).accessibilityHidden(problem == nil)
            keys
            Button(model.strings(.continueLabel), action: submit)
                .buttonStyle(StadeFilledButtonStyle())
                .disabled(isDisabled || !PinRules.lengths.contains(pin.count))
                .accessibilityIdentifier("pinContinue")
        }
        .frame(maxWidth: 340)
        .onAppear { if model.scramblesPad { digits.shuffle() } }
        .onDisappear { pin = "" }
    }

    private var dots: some View {
        HStack(spacing: 10) {
            ForEach(0..<max(pin.count, PinRules.lengths.lowerBound), id: \.self) { index in
                Circle()
                    .fill(index < pin.count ? palette.onBackground.color : palette.surfaceContainerHighest.color)
                    .frame(width: 11, height: 11)
            }
        }
        .frame(height: 16)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(model.strings(.digitsEntered, pin.count))
    }

    private var keys: some View {
        Grid(horizontalSpacing: 20, verticalSpacing: 14) {
            ForEach(0..<3, id: \.self) { row in
                GridRow { ForEach(0..<3, id: \.self) { key(digits[row * 3 + $0]) } }
            }
            GridRow {
                Color.clear.frame(width: size, height: size).accessibilityHidden(true)
                key(digits[9])
                Button { if !pin.isEmpty { pin.removeLast() } } label: {
                    Image(systemName: "delete.left").font(.title2).frame(width: size, height: size).contentShape(Circle())
                }
                .buttonStyle(StadePressStyle())
                .accessibilityLabel(model.strings(.deleteDigit))
                .accessibilityIdentifier("pinDelete")
            }
        }
        .disabled(isDisabled)
        .opacity(isDisabled ? 0.38 : 1)
    }

    private var size: CGFloat { min(keySize, 88) }

    private func key(_ digit: Int) -> some View {
        Button {
            if pin.count < PinRules.lengths.upperBound { pin.append(String(digit)) }
        } label: {
            Text(String(digit))
                .font(.title.weight(.medium))
                .frame(width: size, height: size)
                .background(palette.surfaceContainer.color, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(StadePressStyle())
        .accessibilityIdentifier("digit-\(digit)")
    }

    private func submit() {
        let entered = pin
        pin = ""
        if model.scramblesPad { digits.shuffle() }
        onSubmit(entered)
    }
}

struct NewPinFlow: View {
    @Environment(AppModel.self) private var model
    @State private var first: String?
    @State private var problem: TextKey?
    let title: TextKey
    let message: TextKey
    var isDisabled = false
    let onDone: (String) -> Void

    var body: some View {
        PinPad(
            title: model.strings(first == nil ? title : .confirmPinTitle),
            message: model.strings(first == nil ? message : .confirmPinBody),
            problem: problem.map { model.strings($0) },
            isDisabled: isDisabled
        ) { pin in
            problem = nil
            guard let first else {
                self.first = pin
                return
            }
            self.first = nil
            if first == pin { onDone(pin) } else { problem = .pinMismatch }
        }
        .onDisappear { first = nil }
    }
}

struct ChangePinScreen: View {
    enum Purpose {
        case main
        case duress
    }

    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var current: String?
    @State private var problem: TextKey?
    @State private var working = false
    let purpose: Purpose

    var body: some View {
        ScrollView {
            Group {
                if current == nil {
                    PinPad(
                        title: model.strings(.currentPinTitle), message: model.strings(.currentPinBody),
                        problem: problem.map { model.strings($0) }
                    ) { pin in
                        problem = nil
                        current = pin
                    }
                } else {
                    NewPinFlow(
                        title: purpose == .main ? .newPinTitle : .setDuressTitle,
                        message: purpose == .main ? .newPinBody : .duressBody,
                        isDisabled: working, onDone: save
                    )
                }
            }
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .navigationTitle(model.strings(purpose == .main ? .changePin : .duressPin))
        .navigationBarTitleDisplayMode(.inline)
        .onDisappear { current = nil }
    }

    private func save(_ next: String) {
        guard let current, !working else { return }
        working = true
        Task {
            let purpose = purpose
            let result = await model.perform { node in
                purpose == .main
                    ? try await node.changePin(current: current, new: next)
                    : try await node.setDuressPin(current: current, duress: next)
            }
            working = false
            self.current = nil
            switch result {
            case .some(.none): dismiss()
            case .some(.sameAsPin): problem = .duressSameAsPin
            case .some(.wrongPin): problem = .pinWrong
            case .some(.lockedOut): model.lockNow()
            case .some(.length): problem = .pinTooShort
            case .some(.notDigits), .some(.unavailable), nil: problem = .operationFailed
            }
        }
    }
}
