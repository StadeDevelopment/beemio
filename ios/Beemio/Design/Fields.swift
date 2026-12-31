import StadeUI
import SwiftUI

struct OutlinedField: View {
    @Environment(\.stadePalette) private var palette
    @FocusState private var isFocused: Bool
    let title: String
    @Binding var text: String
    let identifier: String
    var lines: ClosedRange<Int> = 1...1
    var isCode = false

    var body: some View {
        let floats = isFocused || !text.isEmpty
        let isMultiline = lines.upperBound > 1
        VStack(alignment: .leading, spacing: 2) {
            if floats { Text(title).typography(.labelMedium).foregroundStyle(accent).accessibilityHidden(true) }
            field(isMultiline)
                .overlay(alignment: .topLeading) {
                    if !floats {
                        Text(title)
                            .typography(.bodyLarge)
                            .foregroundStyle(palette.onSurfaceVariant.color)
                            .allowsHitTesting(false)
                            .accessibilityHidden(true)
                    }
                }
                .focused($isFocused)
                .accessibilityLabel(title)
                .accessibilityIdentifier(identifier)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, floats ? 8 : 16)
        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
        .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(accent, lineWidth: isFocused ? 2 : 1) }
        .contentShape(Rectangle())
        .onTapGesture { isFocused = true }
    }

    private var accent: Color { isFocused ? palette.primary.color : palette.outline.color }

    @ViewBuilder private func field(_ isMultiline: Bool) -> some View {
        if isMultiline {
            TextField("", text: $text, axis: .vertical)
                .lineLimit(lines)
                .typography(isCode ? .bodySmall : .bodyLarge, design: isCode ? .monospaced : .default)
                .textInputAutocapitalization(isCode ? .never : .sentences)
                .autocorrectionDisabled(isCode)
                .keyboardType(isCode ? .asciiCapable : .default)
        } else {
            TextField("", text: $text)
                .typography(.bodyLarge)
                .autocorrectionDisabled()
                .submitLabel(.done)
        }
    }
}
