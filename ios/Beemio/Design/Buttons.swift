import StadeUI
import SwiftUI

struct CapsuleButtonStyle: ButtonStyle {
    enum Kind {
        case primary
        case secondary
        case destructive
    }

    @Environment(\.stadePalette) private var palette
    @Environment(\.isEnabled) private var isEnabled
    var kind = Kind.primary
    var fills = false

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .typography(.labelLarge)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 24)
            .padding(.vertical, 8)
            .frame(maxWidth: fills ? .infinity : nil, minHeight: kind == .destructive ? 44 : 52)
            .foregroundStyle(isEnabled ? content : palette.onBackground.color.opacity(0.38))
            .background(container, in: Capsule())
            .overlay { if kind == .secondary { Capsule().strokeBorder(outline, lineWidth: 1) } }
            .contentShape(Capsule())
            .opacity(configuration.isPressed ? 0.75 : 1)
    }

    private var content: Color {
        switch kind {
        case .primary: palette.onPrimary.color
        case .secondary: palette.onBackground.color
        case .destructive: palette.onError.color
        }
    }

    private var container: Color {
        guard kind != .secondary else { return .clear }
        guard isEnabled else { return palette.onBackground.color.opacity(0.12) }
        return kind == .primary ? palette.primary.color : palette.error.color
    }

    private var outline: Color { isEnabled ? palette.outline.color : palette.onBackground.color.opacity(0.12) }
}

struct PlainActionStyle: ButtonStyle {
    @Environment(\.stadePalette) private var palette
    @Environment(\.isEnabled) private var isEnabled
    var tone: TonePair?

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .typography(.labelLarge)
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .frame(minWidth: 44, minHeight: 44)
            .foregroundStyle(isEnabled ? (tone ?? palette.onBackground).color : palette.onBackground.color.opacity(0.38))
            .contentShape(Capsule())
            .background(palette.onBackground.color.opacity(configuration.isPressed ? 0.10 : 0), in: Capsule())
    }
}

extension ButtonStyle where Self == CapsuleButtonStyle {
    static func capsule(_ kind: CapsuleButtonStyle.Kind = .primary, fills: Bool = false) -> CapsuleButtonStyle {
        CapsuleButtonStyle(kind: kind, fills: fills)
    }
}

extension ButtonStyle where Self == PlainActionStyle {
    static var plainAction: PlainActionStyle { PlainActionStyle() }
    static func plainAction(_ tone: TonePair) -> PlainActionStyle { PlainActionStyle(tone: tone) }
}

struct IconLabel: View {
    let icon: BeemIcon
    let title: String
    var size: CGFloat = 16

    var body: some View {
        HStack(spacing: 6) {
            Icon(icon, size: size)
            Text(title)
        }
    }
}

struct IconButton: View {
    @Environment(\.stadePalette) private var palette
    let icon: BeemIcon
    let label: String
    var size: CGFloat = 18
    let action: () -> Void

    var body: some View {
        Button(action: action) { IconTarget(icon: icon, size: size) }
            .buttonStyle(StadePressStyle())
            .accessibilityLabel(label)
    }
}

struct IconTarget: View {
    @Environment(\.stadePalette) private var palette
    let icon: BeemIcon
    var size: CGFloat = 18

    var body: some View {
        Icon(icon, size: size)
            .foregroundStyle(palette.onSurfaceVariant.color)
            .frame(width: 44, height: 44)
            .contentShape([.interaction, .accessibility], Rectangle())
    }
}

struct CircleBackButton: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Icon(.arrowBack, size: 20)
                .foregroundStyle(palette.onBackground.color)
                .frame(width: 44, height: 44)
                .background(palette.surfaceContainerHigh.color, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(ShrinkStyle(scale: 0.88))
        .accessibilityLabel(model.strings(.back))
        .accessibilityIdentifier("back")
    }
}

struct ShrinkStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let scale: CGFloat

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !reduceMotion ? scale : 1)
            .animation(reduceMotion ? nil : .spring(duration: 0.4, bounce: 0.5), value: configuration.isPressed)
    }
}

struct Spinner: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.stadePalette) private var palette
    @State private var turns = 0.0
    var size: CGFloat = 22

    var body: some View {
        Circle()
            .trim(from: 0, to: 0.72)
            .stroke(palette.onBackground.color, style: StrokeStyle(lineWidth: 2, lineCap: .round))
            .frame(width: size, height: size)
            .rotationEffect(.degrees(turns * 360))
            .onAppear { withAnimation(.linear(duration: reduceMotion ? 3 : 1).repeatForever(autoreverses: false)) { turns = 1 } }
            .accessibilityHidden(true)
    }
}

struct BusyRow: View {
    let text: String

    var body: some View {
        HStack(spacing: 14) {
            Spinner()
            Text(text).typography(.bodyMedium).frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 8)
        .accessibilityElement(children: .combine)
    }
}
