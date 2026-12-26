import BeemioKit
import StadeUI
import SwiftUI

struct PinScreen<Footer: View>: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @FocusState private var takesKeys: Bool
    let title: String?
    let subtitle: String
    @Binding var pin: String
    var error: String?
    var status: String?
    var isBusy = false
    var isEnabled = true
    var limit = PinRules.lengths.upperBound
    var onCancel: (() -> Void)?
    let onSubmit: () -> Void
    @ViewBuilder var footer: Footer

    var body: some View {
        GeometryReader { area in
            ScrollView {
                VStack(spacing: 0) {
                    if let title {
                        Text(title)
                            .typography(.titleLarge)
                            .accessibilityAddTraits(.isHeader)
                            .accessibilityIdentifier("pinTitle")
                    } else {
                        BrandMark(size: 72)
                    }
                    Text(subtitle)
                        .typography(.bodyMedium)
                        .foregroundStyle(palette.onSurfaceVariant.color)
                        .frame(maxWidth: 360)
                        .padding(.top, 6)
                        .accessibilityIdentifier("pinSubtitle")
                    indicator.frame(height: 24).padding(.top, 28)
                    line.frame(minHeight: 20).padding(.top, 10)
                    PinKeypad(
                        canSubmit: canType && PinRules.lengths.contains(pin.count), onDigit: type, onErase: erase,
                        onSubmit: submit, onCancel: onCancel
                    )
                    .padding(.top, 20)
                    footer.padding(.top, 16)
                }
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(24)
                .frame(maxWidth: .infinity, minHeight: area.size.height)
            }
            .scrollBounceBehavior(.basedOnSize)
        }
        .focusable()
        .focused($takesKeys)
        .focusEffectDisabled()
        .onKeyPress(phases: .down, action: press)
        .onAppear { takesKeys = true }
        .onChange(of: error) { _, text in if let text { UIAccessibility.post(notification: .announcement, argument: text) } }
    }

    @ViewBuilder private var indicator: some View {
        if isBusy {
            Spinner().accessibilityHidden(false).accessibilityLabel(model.strings(.loading))
        } else {
            PinDots(count: pin.count, isWrong: error != nil)
        }
    }

    @ViewBuilder private var line: some View {
        if let text = status ?? error { ErrorText(text: text, style: .labelMedium) } else { Color.clear.frame(width: 1, height: 20) }
    }

    private var canType: Bool { isEnabled && !isBusy && error == nil }

    private func type(_ digit: Int) {
        if canType, pin.count < limit { pin.append(String(digit)) }
    }

    private func erase() {
        if !isBusy, !pin.isEmpty { pin.removeLast() }
    }

    private func submit() {
        if canType, PinRules.lengths.contains(pin.count) { onSubmit() }
    }

    private func press(_ key: KeyPress) -> KeyPress.Result {
        if key.key == .return {
            submit()
        } else if key.key == .delete || key.characters == "\u{7f}" {
            erase()
        } else if let digit = key.characters.first.flatMap({ $0.isASCII ? $0.wholeNumberValue : nil }) {
            type(digit)
        } else {
            return .ignored
        }
        return .handled
    }
}

private struct PinDots: View {
    private static let shown = 8

    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.stadePalette) private var palette
    let count: Int
    let isWrong: Bool

    var body: some View {
        let shakes = isWrong && !reduceMotion
        return HStack(spacing: 10) {
            ForEach(0..<min(max(count, PinRules.lengths.lowerBound), Self.shown), id: \.self) { index in
                Circle().fill(color(isFilled: index < count)).frame(width: index < count ? 16 : 14, height: index < count ? 16 : 14)
            }
            if count > Self.shown { Text("+\(count - Self.shown)").typography(.labelMedium).foregroundStyle(color(isFilled: true)) }
        }
        .keyframeAnimator(initialValue: CGFloat.zero, trigger: isWrong) { view, offset in
            view.offset(x: shakes ? offset : 0)
        } keyframes: { _ in
            LinearKeyframe(-12, duration: 0.055)
            LinearKeyframe(12, duration: 0.055)
            LinearKeyframe(-10, duration: 0.055)
            LinearKeyframe(10, duration: 0.055)
            LinearKeyframe(-6, duration: 0.055)
            LinearKeyframe(6, duration: 0.055)
            LinearKeyframe(0, duration: 0.09)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(model.strings(.digitsEntered, count))
        .accessibilityIdentifier("pinDots")
    }

    private func color(isFilled: Bool) -> Color {
        if isWrong { return palette.error.color }
        return isFilled ? palette.primary.color : palette.outlineVariant.color
    }
}

private struct PinKeypad: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @ScaledMetric(relativeTo: .title) private var scaled: CGFloat = 72
    @State private var digits = Array(1...9) + [0]
    @State private var presses = 0
    let canSubmit: Bool
    let onDigit: (Int) -> Void
    let onErase: () -> Void
    let onSubmit: () -> Void
    let onCancel: (() -> Void)?

    var body: some View {
        VStack(spacing: 14) {
            ForEach(0..<3, id: \.self) { row in
                HStack(spacing: 14) { ForEach(0..<3, id: \.self) { digit(digits[row * 3 + $0]) } }
            }
            HStack(spacing: 14) {
                if canSubmit {
                    key(tone: palette.primary, action: onSubmit) { Icon(.check).foregroundStyle(palette.onPrimary.color) }
                        .accessibilityLabel(model.strings(.confirm))
                        .accessibilityIdentifier("pinContinue")
                } else if let onCancel {
                    key(tone: palette.surfaceContainerHigh, action: onCancel) {
                        Text(model.strings(.cancel)).typography(.labelLarge).lineLimit(1).minimumScaleFactor(0.6).padding(4)
                    }
                    .accessibilityIdentifier("pinCancel")
                } else {
                    Color.clear.frame(width: size, height: size).accessibilityHidden(true)
                }
                digit(digits[9])
                key(tone: palette.surfaceContainerHigh, action: onErase) { Icon(.backspace) }
                    .accessibilityLabel(model.strings(.deleteDigit))
                    .accessibilityIdentifier("pinDelete")
            }
        }
        .foregroundStyle(palette.onBackground.color)
        .sensoryFeedback(.impact(weight: .light), trigger: presses)
        .onAppear { if model.scramblesPad { digits.shuffle() } }
    }

    private var size: CGFloat { min(max(scaled, 64), 84) }

    private func digit(_ value: Int) -> some View {
        key(tone: palette.surfaceContainerHigh) { onDigit(value) } label: { Text(String(value)).typography(.headlineSmall) }
            .accessibilityIdentifier("digit-\(value)")
    }

    private func key(tone: TonePair, action: @escaping () -> Void, @ViewBuilder label: () -> some View) -> some View {
        Button {
            presses += 1
            action()
        } label: {
            label().frame(width: size, height: size).background(tone.color, in: Circle()).contentShape(Circle())
        }
        .buttonStyle(StadePressStyle())
        .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    }
}

struct PinSetupScreen: View {
    enum Mode {
        case create
        case change
        case duress
    }

    private enum Phase {
        case current
        case new
        case confirm
    }

    @Environment(AppModel.self) private var model
    @State private var phase: Phase
    @State private var current = ""
    @State private var new = ""
    @State private var confirmation = ""
    @State private var problem: TextKey?
    @State private var isBusy = false
    let mode: Mode
    var onCreated: (String) -> Void = { _ in }
    let onClose: () -> Void

    init(mode: Mode, onCreated: @escaping (String) -> Void = { _ in }, onClose: @escaping () -> Void) {
        _phase = State(initialValue: mode == .create ? .new : .current)
        self.mode = mode
        self.onCreated = onCreated
        self.onClose = onClose
    }

    var body: some View {
        PinScreen(
            title: model.strings(title), subtitle: model.strings(subtitle), pin: entry, error: problem.map { model.strings($0) },
            isBusy: isBusy, limit: phase == .confirm ? new.count : PinRules.lengths.upperBound, onCancel: onClose, onSubmit: submit
        ) { EmptyView() }
            .onChange(of: confirmation) { _, value in if phase == .confirm, !value.isEmpty, value.count == new.count { confirm() } }
            .onDisappear {
                current = ""
                new = ""
                confirmation = ""
            }
    }

    private var entry: Binding<String> {
        switch phase {
        case .current: $current
        case .new: $new
        case .confirm: $confirmation
        }
    }

    private var title: TextKey {
        switch phase {
        case .current: .currentPinTitle
        case .new: mode == .duress ? .setDuressTitle : .newPinTitle
        case .confirm: mode == .duress ? .confirmDuressTitle : .confirmPinTitle
        }
    }

    private var subtitle: TextKey {
        switch phase {
        case .current: .currentPinBody
        case .new: mode == .duress ? .setDuressBody : .newPinBody
        case .confirm: .confirmPinBody
        }
    }

    private func submit() {
        switch phase {
        case .current: phase = .new
        case .new:
            if mode == .duress, new == current { fail(.duressSameAsPin, back: .new) } else { phase = .confirm }
        case .confirm: confirm()
        }
    }

    private func confirm() {
        guard problem == nil, !isBusy else { return }
        guard confirmation == new else { return fail(.pinMismatch, back: .new) }
        guard mode != .create else { return onCreated(new) }
        isBusy = true
        let mode = mode, current = current, new = new
        Task {
            let result = await model.perform { node in
                mode == .change ? try await node.changePin(current: current, new: new) : try await node.setDuressPin(current: current, duress: new)
            }
            isBusy = false
            switch result {
            case .some(.none): onClose()
            case .some(.wrongPin): fail(.wrongCurrentPin, back: .current)
            case .some(.sameAsPin): fail(.duressSameAsPin, back: .new)
            case .some(.lockedOut): model.lockNow()
            case .some(.length), .some(.notDigits): fail(.pinTooShort, back: .new)
            case .some(.unavailable), nil: fail(.storageFailed, back: .current)
            }
        }
    }

    private func fail(_ text: TextKey, back: Phase) {
        problem = text
        Task {
            try? await Task.sleep(for: .milliseconds(800))
            confirmation = ""
            if back != .confirm { new = "" }
            if back == .current { current = "" }
            phase = back
            problem = nil
        }
    }
}
