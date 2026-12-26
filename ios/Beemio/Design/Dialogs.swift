import StadeUI
import SwiftUI

struct DialogItem {
    let id: String
    let dismiss: (() -> Void)?
    let card: AnyView
}

private struct DialogKey: PreferenceKey {
    static var defaultValue: [DialogItem] { [] }
    static func reduce(value: inout [DialogItem], nextValue: () -> [DialogItem]) { value += nextValue() }
}

private struct DialogHost: ViewModifier {
    @State private var isShowing = false

    func body(content: Content) -> some View {
        content
            .accessibilityHidden(isShowing)
            .overlayPreferenceValue(DialogKey.self) { items in
                ZStack {
                    ForEach(items, id: \.id) { DialogCover(item: $0) }
                }
                .onChange(of: items.isEmpty, initial: true) { _, isEmpty in isShowing = !isEmpty }
            }
    }
}

private struct DialogCover: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isVisible = false
    let item: DialogItem

    var body: some View {
        ZStack {
            Color.black.opacity(isVisible ? 0.45 : 0)
                .ignoresSafeArea()
                .onTapGesture { item.dismiss?() }
                .accessibilityHidden(true)
            item.card
                .scaleEffect(isVisible || reduceMotion ? 1 : 0.92)
                .opacity(isVisible ? 1 : 0)
        }
        .onAppear { withAnimation(.easeOut(duration: 0.18)) { isVisible = true } }
        .accessibilityAddTraits(.isModal)
        .accessibilityAction(.escape) { item.dismiss?() }
    }
}

struct DialogCard<Content: View, Actions: View>: View {
    @Environment(\.stadePalette) private var palette
    @State private var height: CGFloat?
    var icon: BeemIcon?
    let title: String
    @ViewBuilder var content: Content
    @ViewBuilder var actions: Actions

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let icon { Icon(icon).foregroundStyle(palette.error.color).frame(maxWidth: .infinity) }
                    Text(title)
                        .typography(.headlineSmall)
                        .foregroundStyle(palette.onBackground.color)
                        .fixedSize(horizontal: false, vertical: true)
                        .multilineTextAlignment(icon == nil ? .leading : .center)
                        .frame(maxWidth: .infinity, alignment: icon == nil ? .leading : .center)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityIdentifier("dialogTitle")
                    content
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
            }
            .scrollBounceBehavior(.basedOnSize)
            .frame(maxHeight: height)
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { actions }
                VStack(alignment: .trailing, spacing: 4) { actions }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .typography(.bodyMedium)
        .foregroundStyle(palette.onSurfaceVariant.color)
        .padding(24)
        .background(palette.surfaceContainerHigh.color, in: RoundedRectangle(cornerRadius: 28))
        .frame(maxWidth: 420)
        .padding(.horizontal, 24)
        .padding(.vertical, 16)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("dialog")
    }
}

extension View {
    func dialogHost() -> some View { modifier(DialogHost()) }

    func dialog(_ id: String, isPresented: Bool, dismiss: (() -> Void)?, @ViewBuilder card: () -> some View) -> some View {
        let item = isPresented ? DialogItem(id: id, dismiss: dismiss, card: AnyView(card())) : nil
        return transformPreference(DialogKey.self) { items in
            if let item { items.append(item) }
        }
    }
}
