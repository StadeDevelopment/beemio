import BeemioKit
import StadeUI
import SwiftUI

enum HomeDestination: String, CaseIterable {
    case beam
    case devices
    case activity
    case settings

    var title: TextKey {
        switch self {
        case .beam: .tabBeam
        case .devices: .tabDevices
        case .activity: .tabActivity
        case .settings: .tabSettings
        }
    }

    func icon(isSelected: Bool) -> BeemIcon {
        switch self {
        case .beam: isSelected ? .send : .sendOutlined
        case .devices: isSelected ? .devices : .devicesOutlined
        case .activity: isSelected ? .swapVert : .swapVertOutlined
        case .settings: isSelected ? .settings : .settingsOutlined
        }
    }
}

struct HomeActionBar: View {
    static let clearance: CGFloat = 112

    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let selected: HomeDestination
    let onSelect: (HomeDestination) -> Void

    var body: some View {
        HStack(spacing: 0) { ForEach(HomeDestination.allCases, id: \.self, content: item) }
            .background { selection }
            .padding(8)
            .background(palette.surfaceContainerHigh.color.opacity(0.66), in: Capsule())
            .background(.ultraThinMaterial, in: Capsule())
            .overlay { Capsule().strokeBorder(palette.outlineVariant.color.opacity(0.5), lineWidth: 1) }
            .frame(maxWidth: 440)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("homeBar")
    }

    private var selection: some View {
        GeometryReader { area in
            let all = HomeDestination.allCases
            let index = all.firstIndex(of: selected) ?? 0
            let width = area.size.width / CGFloat(all.count)
            let end = area.size.height / 2, inner = min(20, end)
            let leading = index == 0 ? end : inner, trailing = index == all.count - 1 ? end : inner
            let shape = UnevenRoundedRectangle(
                topLeadingRadius: leading, bottomLeadingRadius: leading, bottomTrailingRadius: trailing, topTrailingRadius: trailing
            )
            shape
                .fill(palette.onBackground.color.opacity(0.10))
                .overlay { shape.strokeBorder(palette.onBackground.color.opacity(0.14), lineWidth: 1) }
                .frame(width: width)
                .offset(x: CGFloat(index) * width)
        }
        .accessibilityHidden(true)
    }

    private func item(_ destination: HomeDestination) -> some View {
        let isSelected = destination == selected
        return Button { onSelect(destination) } label: {
            VStack(spacing: 3) {
                Icon(destination.icon(isSelected: isSelected), size: 21)
                Text(model.strings(destination.title)).typography(.labelSmall).lineLimit(1).minimumScaleFactor(0.6)
            }
            .foregroundStyle(isSelected ? palette.onBackground.color : palette.onSurfaceVariant.color)
            .padding(8)
            .frame(maxWidth: .infinity, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(ShrinkStyle(scale: 0.92))
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityShowsLargeContentViewer()
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .accessibilityIdentifier("tab-" + destination.rawValue)
    }
}

struct ScreenTitle<Trailing: View>: View {
    let title: String
    @ViewBuilder var trailing: Trailing

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                text.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                trailing
            }
            VStack(alignment: .leading, spacing: 8) {
                text
                trailing
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.leading, 28)
        .padding(.trailing, 16)
        .padding(.top, 24)
        .padding(.bottom, 20)
    }

    private var text: some View {
        Text(title).typography(.headlineLarge).accessibilityAddTraits(.isHeader).accessibilityIdentifier("screenTitle")
    }
}

extension ScreenTitle where Trailing == EmptyView {
    init(_ title: String) { self.init(title: title) { EmptyView() } }
}

struct SubpageTopBar: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let title: String
    var tone: TonePair?
    let onBack: () -> Void

    var body: some View {
        HStack(spacing: 4) {
            Button(action: onBack) { Icon(.arrowBack).frame(width: 48, height: 48).contentShape(Rectangle()) }
                .buttonStyle(StadePressStyle())
                .accessibilityLabel(model.strings(.back))
                .accessibilityIdentifier("back")
            Text(title)
                .typography(.titleLarge)
                .lineLimit(1)
                .minimumScaleFactor(0.6)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("screenTitle")
        }
        .foregroundStyle((tone == nil ? palette.onBackground : palette.onPrimaryContainer).color)
        .padding(.horizontal, 4)
        .frame(minHeight: 64)
        .background((tone ?? palette.background).color)
    }
}

struct TorChip: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.stadePalette) private var palette
    @State private var isDimmed = false

    var body: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(color)
                .frame(width: 8, height: 8)
                .opacity(isPulsing && isDimmed && !reduceMotion ? 0.35 : 1)
                .animation(isPulsing ? .linear(duration: 0.9).repeatForever(autoreverses: true) : .default, value: isDimmed)
                .onAppear { isDimmed = true }
            Text(model.torStatus).typography(.labelMedium).foregroundStyle(palette.onBackground.color).lineLimit(1)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 7)
        .background(palette.surfaceContainerHigh.color, in: Capsule())
        .fixedSize()
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("torChip")
    }

    private var isPulsing: Bool {
        switch model.snapshot.connection {
        case .online, .failed: false
        default: true
        }
    }

    private var color: Color {
        switch model.snapshot.connection {
        case .online: BeemColor.online
        case .failed: BeemColor.danger
        case .starting, .publishing: BeemColor.warning
        case .off, .suspended: BeemColor.offline
        }
    }
}

struct ToastHost: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.stadePalette) private var palette

    var body: some View {
        ZStack {
            if let toast = model.toast {
                HStack(spacing: 8) {
                    BrandMark(size: 18, tone: palette.onPrimary)
                    Text(toast.text).typography(.titleSmall).foregroundStyle(palette.onPrimary.color)
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 10)
                .background(palette.primary.color, in: Capsule())
                .shadow(color: .black.opacity(0.22), radius: 8, y: 4)
                .transition(reduceMotion ? .opacity : .move(edge: .top).combined(with: .opacity))
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("toast")
                .id(toast.id)
            }
        }
        .padding(.top, 12)
        .animation(reduceMotion ? .easeOut(duration: 0.2) : .spring(duration: 0.45, bounce: 0.4), value: model.toast)
        .allowsHitTesting(false)
        .task(id: model.toast?.id) {
            guard let toast = model.toast else { return }
            UIAccessibility.post(notification: .announcement, argument: toast.text)
            guard (try? await Task.sleep(for: .milliseconds(1800))) != nil else { return }
            model.hide(toast)
        }
    }
}
