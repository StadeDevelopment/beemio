import StadeUI
import SwiftUI

struct CardSurface<Content: View>: View {
    @Environment(\.stadePalette) private var palette
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 4) { content }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(20)
            .background(palette.surfaceContainer.color, in: RoundedRectangle(cornerRadius: 24))
            .padding(.horizontal, 16)
    }
}

struct Tag: View {
    let text: String
    let color: Color

    var body: some View {
        Text(text)
            .typography(.labelSmall)
            .foregroundStyle(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.14), in: RoundedRectangle(cornerRadius: 6))
    }
}

struct SectionLabel: View {
    @Environment(\.stadePalette) private var palette
    let text: String

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .typography(.labelMedium)
            .foregroundStyle(palette.onSurfaceVariant.color)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 28)
            .padding(.top, 20)
            .padding(.bottom, 8)
            .accessibilityAddTraits(.isHeader)
    }
}

struct RowGroup<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        VStack(spacing: 2) { content }.padding(.horizontal, 16)
    }
}

private struct RowSurface: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let position: GroupPosition
    let tone: TonePair
    var isPressed = false

    func body(content: Content) -> some View {
        let top: CGFloat = isPressed ? 36 : position == .single || position == .top ? 20 : 6
        let bottom: CGFloat = isPressed ? 36 : position == .single || position == .bottom ? 20 : 6
        let shape = UnevenRoundedRectangle(
            topLeadingRadius: top, bottomLeadingRadius: bottom, bottomTrailingRadius: bottom, topTrailingRadius: top
        )
        content
            .background(tone.color, in: shape)
            .contentShape(shape)
            .scaleEffect(isPressed && !reduceMotion ? 0.97 : 1)
            .animation(reduceMotion ? nil : .spring(duration: 0.4, bounce: 0.5), value: isPressed)
    }
}

struct RowPressStyle: ButtonStyle {
    let position: GroupPosition
    let tone: TonePair

    func makeBody(configuration: Configuration) -> some View {
        configuration.label.modifier(RowSurface(position: position, tone: tone, isPressed: configuration.isPressed))
    }
}

struct DeviceRow<Trailing: View>: View {
    @Environment(\.stadePalette) private var palette
    @Environment(\.isEnabled) private var isEnabled
    let title: String
    let subtitle: String
    let icon: BeemIcon
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 0) {
            Icon(icon, size: 22)
                .foregroundStyle(palette.onBackground.color)
                .frame(width: 44, height: 44)
                .background(palette.surfaceContainerHighest.color, in: Circle())
                .padding(.trailing, 16)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).typography(.titleMedium).foregroundStyle(palette.onBackground.color.opacity(isEnabled ? 1 : 0.38))
                Text(subtitle).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing.padding(.leading, 12)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .frame(minHeight: 72)
    }
}

extension View {
    func rowSurface(_ position: GroupPosition, _ tone: TonePair) -> some View {
        modifier(RowSurface(position: position, tone: tone))
    }
}

struct SettingsLabel<Trailing: View>: View {
    @Environment(\.stadePalette) private var palette
    let icon: BeemIcon?
    let title: String
    var subtitle: String?
    var tint: TonePair?
    var titleTone: TonePair?
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 0) {
            if let icon {
                let tone = (tint ?? palette.primary).color
                Icon(icon, size: 21)
                    .foregroundStyle(tone)
                    .frame(width: 42, height: 42)
                    .background(tone.opacity(0.12), in: Circle())
                    .padding(.trailing, 14)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).typography(.titleMedium).foregroundStyle((titleTone ?? palette.onBackground).color)
                if let subtitle { Text(subtitle).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color) }
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .frame(minHeight: 68)
    }
}

struct NavigationRow: View {
    @Environment(\.stadePalette) private var palette
    let icon: BeemIcon
    let title: String
    var subtitle: String?
    var tint: TonePair?
    var position = GroupPosition.single
    let identifier: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            SettingsLabel(icon: icon, title: title, subtitle: subtitle, tint: tint) {
                Icon(.chevronRight).foregroundStyle(palette.onSurfaceVariant.color).padding(.leading, 12)
            }
        }
        .buttonStyle(RowPressStyle(position: position, tone: palette.surfaceContainerHigh))
        .accessibilityIdentifier(identifier)
    }
}

struct ActionRow: View {
    @Environment(\.stadePalette) private var palette
    let icon: BeemIcon
    let title: String
    var subtitle: String?
    var isDestructive = false
    var position = GroupPosition.single
    let identifier: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            SettingsLabel(
                icon: icon, title: title, subtitle: subtitle, tint: isDestructive ? palette.error : nil,
                titleTone: isDestructive ? palette.error : nil
            ) { EmptyView() }
        }
        .buttonStyle(RowPressStyle(position: position, tone: palette.surfaceContainerHigh))
        .accessibilityIdentifier(identifier)
    }
}

struct InfoRow: View {
    @Environment(\.stadePalette) private var palette
    let icon: BeemIcon
    let title: String
    let subtitle: String
    var position = GroupPosition.single
    let identifier: String

    var body: some View {
        SettingsLabel(icon: icon, title: title, subtitle: subtitle) { EmptyView() }
            .rowSurface(position, palette.surfaceContainerHigh)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier(identifier)
    }
}

struct ChoiceRow: View {
    @Environment(\.stadePalette) private var palette
    let title: String
    let isSelected: Bool
    let position: GroupPosition
    let identifier: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            SettingsLabel(icon: nil, title: title) {
                if isSelected { Icon(.check).foregroundStyle(palette.primary.color) }
            }
        }
        .buttonStyle(RowPressStyle(position: position, tone: palette.surfaceContainerHigh))
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier(identifier)
    }
}

struct SwitchRow: View {
    @Environment(\.stadePalette) private var palette
    let icon: BeemIcon
    let title: String
    let subtitle: String
    @Binding var isOn: Bool
    var position = GroupPosition.single
    let identifier: String

    var body: some View {
        Button { isOn.toggle() } label: {
            SettingsLabel(icon: icon, title: title, subtitle: subtitle) { SwitchTrack(isOn: isOn).padding(.leading, 12) }
        }
        .buttonStyle(RowPressStyle(position: position, tone: palette.surfaceContainerHigh))
        .accessibilityRepresentation {
            Toggle(isOn: $isOn) { EmptyView() }
                .accessibilityLabel(title + ", " + subtitle)
                .accessibilityIdentifier(identifier)
        }
    }
}

private struct SwitchTrack: View {
    @Environment(\.stadePalette) private var palette
    let isOn: Bool

    var body: some View {
        Capsule()
            .fill(isOn ? palette.primary.color : palette.surfaceContainerHighest.color)
            .overlay { if !isOn { Capsule().strokeBorder(palette.outline.color, lineWidth: 2) } }
            .overlay(alignment: isOn ? .trailing : .leading) {
                Circle()
                    .fill(isOn ? palette.onPrimary.color : palette.outline.color)
                    .frame(width: isOn ? 24 : 16, height: isOn ? 24 : 16)
                    .padding(.horizontal, isOn ? 4 : 8)
            }
            .frame(width: 52, height: 32)
            .animation(.easeOut(duration: 0.18), value: isOn)
    }
}
