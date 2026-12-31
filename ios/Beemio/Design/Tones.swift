import StadeUI
import SwiftUI
import UIKit

extension StadePalette {
    var primaryContainer: TonePair { TonePair(0xe2e2e2, 0x2c2c2c) }
    var onPrimaryContainer: TonePair { TonePair(0x000000, 0xf2f2f2) }
    var surfaceContainerLow: TonePair { TonePair(0xf6f6f6, 0x121212) }
    var tertiary: TonePair { TonePair(0x565656, 0xaeaeae) }
    var outlineVariant: TonePair { TonePair(0xdadada, 0x2e2e2e) }
}

enum BeemColor {
    static let online = TonePair(0x22c55e, 0x22c55e).color
    static let offline = TonePair(0x98a2b3, 0x98a2b3).color
    static let warning = TonePair(0xe79b24, 0xe79b24).color
    static let danger = TonePair(0xd92d20, 0xd92d20).color
}

enum TypeStyle {
    case headlineLarge
    case headlineMedium
    case headlineSmall
    case titleLarge
    case titleMedium
    case titleSmall
    case bodyLarge
    case bodyMedium
    case bodySmall
    case labelLarge
    case labelMedium
    case labelSmall

    var size: CGFloat {
        switch self {
        case .headlineLarge: 34
        case .headlineMedium: 28
        case .headlineSmall: 24
        case .titleLarge: 22
        case .titleMedium: 17
        case .bodyLarge: 16
        case .titleSmall, .bodyMedium, .labelLarge: 14
        case .bodySmall: 13
        case .labelMedium: 12
        case .labelSmall: 11
        }
    }

    var weight: Font.Weight {
        switch self {
        case .headlineLarge, .headlineMedium, .bodyLarge, .bodyMedium, .bodySmall: .regular
        case .titleLarge, .titleMedium, .titleSmall: .semibold
        case .headlineSmall, .labelLarge, .labelMedium, .labelSmall: .medium
        }
    }

    var tracking: CGFloat {
        switch self {
        case .headlineLarge: -0.6
        case .headlineMedium: -0.4
        case .headlineSmall: -0.3
        case .titleLarge: -0.2
        case .labelMedium, .labelSmall: 0.4
        default: 0
        }
    }

    var lineSpacing: CGFloat {
        switch self {
        case .bodyLarge: 4
        case .bodyMedium: 3
        case .bodySmall: 2
        default: 0
        }
    }

    private var textStyle: UIFont.TextStyle {
        switch self {
        case .headlineLarge: .largeTitle
        case .headlineMedium, .headlineSmall: .title1
        case .titleLarge: .title2
        case .titleMedium: .headline
        case .bodyLarge: .callout
        case .titleSmall, .bodyMedium, .labelLarge: .subheadline
        case .bodySmall: .footnote
        case .labelMedium, .labelSmall: .caption1
        }
    }

    func size(at typeSize: DynamicTypeSize) -> CGFloat {
        size * Self.systemSize(textStyle, UIContentSizeCategory(typeSize)) / Self.systemSize(textStyle, .large)
    }

    private static func systemSize(_ style: UIFont.TextStyle, _ category: UIContentSizeCategory) -> CGFloat {
        UIFont.preferredFont(forTextStyle: style, compatibleWith: UITraitCollection(preferredContentSizeCategory: category)).pointSize
    }
}

private struct Typography: ViewModifier {
    @Environment(\.dynamicTypeSize) private var typeSize
    let style: TypeStyle
    let design: Font.Design

    func body(content: Content) -> some View {
        content
            .font(.system(size: style.size(at: typeSize), weight: style.weight, design: design))
            .tracking(style.tracking)
            .lineSpacing(style.lineSpacing)
    }
}

extension View {
    func typography(_ style: TypeStyle, design: Font.Design = .default) -> some View {
        modifier(Typography(style: style, design: design))
    }
}

struct BrandMark: View {
    @Environment(\.stadePalette) private var palette
    let size: CGFloat
    var tone: TonePair?

    var body: some View {
        BeemioMark.shape
            .fill((tone ?? palette.onBackground).color)
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }
}
