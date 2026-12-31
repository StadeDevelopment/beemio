import BeemioKit
import StadeUI
import SwiftUI

struct AboutPage: View {
    private struct Social {
        let name: String
        let handle: String
        let image: String
        let url: String
    }

    private static let socials = [
        Social(name: "X", handle: "@stadeapp", image: "BrandX", url: "https://x.com/stadeapp"),
        Social(name: "Instagram", handle: "@stade.dev", image: "BrandInstagram", url: "https://instagram.com/stade.dev"),
        Social(name: "GitHub", handle: "StadeDevelopment", image: "BrandGitHub", url: "https://github.com/StadeDevelopment"),
        Social(name: "Discord", handle: "https://discord.gg/stade", image: "BrandDiscord", url: "https://discord.gg/stade"),
        Social(name: "Website", handle: "stade.dev", image: "IconPublic", url: "https://stade.dev"),
        Social(name: "Email", handle: "contact@stade.dev", image: "IconEmail", url: "mailto:contact@stade.dev")
    ]

    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @Environment(\.stadePalette) private var palette
    let openLicenses: () -> Void
    let onBack: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            SubpageTopBar(title: model.strings(.sectionAbout), tone: palette.primaryContainer, onBack: onBack)
                .zIndex(1)
            Page(bottom: HomeActionBar.clearance + 32) {
                header
                RowGroup {
                    NavigationRow(
                        icon: .info, title: model.strings(.licenses), subtitle: model.strings(.licensesSubtitle), identifier: "licenses",
                        action: openLicenses
                    )
                }
                .padding(.top, 24)
                Text(model.strings(.followUs).uppercased(with: model.language.locale))
                    .typography(.labelSmall)
                    .foregroundStyle(palette.primary.color)
                    .padding(.leading, 28)
                    .padding(.trailing, 16)
                    .padding(.top, 24)
                    .padding(.bottom, 6)
                    .accessibilityAddTraits(.isHeader)
                VStack(spacing: 2) { ForEach(Self.socials.indices, id: \.self) { row($0) } }.padding(.horizontal, 16)
            }
        }
    }

    private var header: some View {
        VStack(spacing: 0) {
            BrandMark(size: 96, tone: palette.onPrimaryContainer)
            Text("Beemio").typography(.headlineSmall).padding(.top, 12)
            Text(model.strings(.byStade)).typography(.labelSmall).opacity(0.65)
            Text(model.strings(.version, version)).typography(.labelMedium).opacity(0.65).padding(.top, 4).accessibilityIdentifier("version")
            Text(model.strings(.aboutDescription)).typography(.bodyMedium).opacity(0.85).padding(.top, 12)
        }
        .multilineTextAlignment(.center)
        .foregroundStyle(palette.onPrimaryContainer.color)
        .padding(.top, 24)
        .padding(.bottom, 32)
        .padding(.horizontal, 24)
        .frame(maxWidth: .infinity)
        .background {
            UnevenRoundedRectangle(bottomLeadingRadius: 28, bottomTrailingRadius: 28)
                .fill(palette.primaryContainer.color)
                .padding(.top, -1000)
        }
    }

    private func row(_ index: Int) -> some View {
        let social = Self.socials[index]
        let top: CGFloat = index == 0 ? 16 : 4, bottom: CGFloat = index == Self.socials.count - 1 ? 16 : 4
        let shape = UnevenRoundedRectangle(
            topLeadingRadius: top, bottomLeadingRadius: bottom, bottomTrailingRadius: bottom, topTrailingRadius: top
        )
        return Button { if let url = URL(string: social.url) { openURL(url) } } label: {
            HStack(spacing: 0) {
                Image(social.image)
                    .resizable()
                    .renderingMode(.template)
                    .scaledToFit()
                    .frame(width: 20, height: 20)
                    .foregroundStyle(palette.primary.color)
                    .frame(width: 40, height: 40)
                    .background(palette.primary.color.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                    .padding(.trailing, 14)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 0) {
                    Text(social.name).typography(.bodyLarge).foregroundStyle(palette.onBackground.color)
                    Text(social.handle).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Icon(.openInNew, size: 18).foregroundStyle(palette.onSurfaceVariant.color).padding(.leading, 8)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 14)
            .background(palette.surfaceContainerHigh.color, in: shape)
            .contentShape(shape)
        }
        .buttonStyle(StadePressStyle())
        .accessibilityAddTraits(.isLink)
        .accessibilityIdentifier("social-\(index)")
    }

    private var version: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "" }
}

struct LicensesPage: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var catalog = try? BeemioResources.licenses()
    @State private var component: LicensedComponent?
    @State private var digest: String?
    let onBack: () -> Void

    var body: some View {
        if let catalog, let component {
            if let digest {
                Subpage(title: component.license, onBack: { self.digest = nil }) {
                    Text((try? catalog.text(digest)) ?? model.strings(.licensesUnavailable))
                        .typography(.bodySmall, design: .monospaced)
                        .textSelection(.enabled)
                        .padding(20)
                }
            } else {
                Subpage(title: component.name, onBack: { self.component = nil }) { detail(component) }
            }
        } else {
            Subpage(title: model.strings(.licenses), onBack: onBack) { list }
        }
    }

    @ViewBuilder private var list: some View {
        if let catalog {
            Text(model.strings(.licensesIntro))
                .typography(.bodyMedium)
                .foregroundStyle(palette.onSurfaceVariant.color)
                .padding(.horizontal, 20)
                .padding(.vertical, 12)
            LazyVStack(spacing: 0) {
                ForEach(Array(catalog.components.enumerated()), id: \.element.id) { index, entry in
                    row(identifier: "license-\(index)") { component = entry } label: {
                        Text(entry.name).typography(.bodyLarge).foregroundStyle(palette.onBackground.color)
                        Text(entry.license).typography(.bodySmall).foregroundStyle(palette.onSurfaceVariant.color)
                    }
                }
            }
        } else {
            Text(model.strings(.licensesUnavailable)).typography(.bodyMedium).padding(20)
        }
    }

    @ViewBuilder private func detail(_ component: LicensedComponent) -> some View {
        field(.licenseName, component.license)
        if let attribution = component.attribution { field(.licenseCopyright, attribution) }
        if let source = component.source { field(.licensesSource, source) }
        field(.licenseIncludes, component.coordinate)
        Text(model.strings(.licensesText))
            .typography(.labelMedium)
            .foregroundStyle(palette.primary.color)
            .padding(.horizontal, 20)
            .padding(.top, 16)
            .padding(.bottom, 4)
        ForEach(Array(component.texts.enumerated()), id: \.offset) { index, text in
            row(identifier: "licenseText-\(index)") { digest = text } label: {
                Text(component.license + (component.texts.count > 1 ? " · \(index + 1)" : ""))
                    .typography(.bodyLarge)
                    .foregroundStyle(palette.onBackground.color)
            }
        }
    }

    private func field(_ label: TextKey, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(model.strings(label)).typography(.labelMedium).foregroundStyle(palette.primary.color)
            Text(value).typography(.bodyMedium).textSelection(.enabled)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    private func row(identifier: String, action: @escaping () -> Void, @ViewBuilder label: () -> some View) -> some View {
        VStack(spacing: 0) {
            Button(action: action) {
                VStack(alignment: .leading, spacing: 0, content: label)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
            }
            .buttonStyle(StadePressStyle())
            .accessibilityIdentifier(identifier)
            Rectangle().fill(palette.outlineVariant.color).frame(height: 1).accessibilityHidden(true)
        }
    }
}
