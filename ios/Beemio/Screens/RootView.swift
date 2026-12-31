import BeemioKit
import StadeUI
import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.isSceneCaptured) private var isCaptured
    @Environment(\.stadePalette) private var palette

    var body: some View {
        ZStack {
            palette.background.color.ignoresSafeArea()
            stage
            if isCaptured { captureCover }
        }
        .tint(palette.primary.color)
        .typography(.bodyLarge)
        .foregroundStyle(palette.onBackground.color)
        .sensoryFeedback(.success, trigger: model.copies)
        .sensoryFeedback(trigger: model.stage) { _, stage in stage == .unlocked ? .success : nil }
        .sensoryFeedback(trigger: model.unlockProblem) { _, problem in problem == nil ? nil : .error }
    }

    @ViewBuilder private var stage: some View {
        switch model.stage {
        case .loading: Spinner().accessibilityHidden(false).accessibilityLabel(model.strings(.loading))
        case .onboarding: OnboardingScreen()
        case .locked: LockScreen()
        case .unlocked: HomeView()
        case .damaged: BlockedScreen(message: model.strings(.damagedBody), offersReset: true)
        case .unavailable: BlockedScreen(message: model.strings(.storageUnavailable), offersReset: false)
        }
    }

    private var captureCover: some View {
        ZStack {
            StadePrivacyCover(mark: BeemioMark.shape)
            Text(model.strings(.screenCaptured)).typography(.bodyMedium).padding(.top, 180).padding(.horizontal, 32)
        }
        .multilineTextAlignment(.center)
    }
}

struct HomeView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var destination = HomeDestination.beam
    @State private var pairing: PairKind?

    var body: some View {
        ZStack(alignment: .top) {
            palette.background.color.ignoresSafeArea()
            page
                .frame(maxWidth: 720, maxHeight: .infinity, alignment: .top)
                .frame(maxWidth: .infinity)
            Color.clear.frame(height: 0).background(palette.background.color, ignoresSafeAreaEdges: .top)
            if pairing == nil {
                HomeActionBar(selected: destination) { chosen in
                    withAnimation(.easeInOut(duration: 0.26)) { destination = chosen }
                }
                .frame(maxHeight: .infinity, alignment: .bottom)
                .ignoresSafeArea(.keyboard)
            }
            ToastHost()
        }
        .modifier(IncomingDialogs())
        .modifier(FailureDialog())
        .dialogHost()
    }

    @ViewBuilder private var page: some View {
        ZStack {
            if let kind = pairing {
                PairingScreen(initialKind: kind) { pair(nil) }.transition(.opacity)
            } else {
                switch destination {
                case .beam: BeamScreen { pair(.ownDevice) }.transition(.opacity)
                case .devices: DevicesScreen { pair($0) }.transition(.opacity)
                case .activity: ActivityScreen().transition(.opacity)
                case .settings: SettingsScreen().transition(.opacity)
                }
            }
        }
    }

    private func pair(_ kind: PairKind?) {
        withAnimation(.easeInOut(duration: 0.18)) { pairing = kind }
    }
}

struct Page<Content: View>: View {
    @Environment(\.stadePalette) private var palette
    var bottom = HomeActionBar.clearance
    @ViewBuilder let content: Content

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) { content }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, bottom + 24)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(palette.background.color)
    }
}

struct EdgeBack: ViewModifier {
    @Environment(\.layoutDirection) private var direction
    let action: () -> Void

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .leading) {
                Color.clear
                    .frame(width: 20)
                    .contentShape(Rectangle())
                    .gesture(DragGesture(minimumDistance: 20).onEnded { drag in
                        let distance = direction == .rightToLeft ? -drag.translation.width : drag.translation.width
                        if distance > 60, abs(drag.translation.height) < distance { action() }
                    })
                    .accessibilityHidden(true)
            }
            .accessibilityElement(children: .contain)
            .accessibilityAction(.escape, action)
    }
}

private struct FailureDialog: ViewModifier {
    @Environment(AppModel.self) private var model

    func body(content: Content) -> some View {
        content.dialog("failure", isPresented: model.failure != nil, dismiss: { model.failure = nil }) {
            if let failure = model.failure {
                DialogCard(title: model.strings(failure)) { EmptyView() } actions: {
                    Button(model.strings(.ok)) { model.failure = nil }.buttonStyle(.plainAction).accessibilityIdentifier("dialogClose")
                }
            }
        }
    }
}

private struct IncomingDialogs: ViewModifier {
    @Environment(AppModel.self) private var model

    func body(content: Content) -> some View {
        let snapshot = model.snapshot
        let text = snapshot.pairingQuestion == nil && snapshot.offerQuestion == nil ? snapshot.texts.first : nil
        content
            .dialog("pairing", isPresented: snapshot.pairingQuestion != nil, dismiss: nil) {
                if let question = snapshot.pairingQuestion { PairingDialog(question: question) }
            }
            .dialog("text", isPresented: text != nil, dismiss: { dismiss(text) }) {
                if let text { TextDialog(received: text) { dismiss(text) } }
            }
            .dialog("offer", isPresented: snapshot.offerQuestion != nil, dismiss: nil) {
                if let question = snapshot.offerQuestion { OfferDialog(question: question) }
            }
    }

    private func dismiss(_ text: ReceivedText?) {
        guard let text else { return }
        Task { await model.perform { await $0.dismissText(text.id) } }
    }
}

private struct PairingDialog: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let question: PairingQuestion

    var body: some View {
        DialogCard(title: model.strings(.sasTitle)) {
            VStack(spacing: 12) {
                Text(question.code)
                    .typography(.headlineLarge, design: .monospaced)
                    .foregroundStyle(palette.onBackground.color)
                    .speechSpellsOutCharacters()
                    .accessibilityIdentifier("sas")
                Text(question.peerLabel + "\n" + question.peerId).typography(.bodySmall).multilineTextAlignment(.center)
                Text(model.strings(.sasBody, question.peerLabel)).frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(maxWidth: .infinity)
        } actions: {
            Button(model.strings(.sasMismatch)) { answer(false) }
                .buttonStyle(.plainAction(palette.error))
                .accessibilityIdentifier("sasMismatch")
            Button(model.strings(.sasMatch)) { answer(true) }.buttonStyle(.plainAction).accessibilityIdentifier("sasMatch")
        }
    }

    private func answer(_ matches: Bool) {
        Task { await model.perform { await $0.answerPairing(matches: matches) } }
    }
}

private struct OfferDialog: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var height: CGFloat = 240
    let question: OfferQuestion

    var body: some View {
        DialogCard(title: model.strings(.incomingTitle)) {
            VStack(alignment: .leading, spacing: 10) {
                Text(model.strings(.incomingFrom, question.peerLabel))
                Text(question.peerId).typography(.labelSmall)
                Text(model.filesSummary(question.files.count, question.totalBytes))
                    .typography(.titleSmall)
                    .foregroundStyle(palette.onBackground.color)
                ScrollView {
                    LazyVStack(spacing: 0) { ForEach(Array(question.files.enumerated()), id: \.offset) { row($0.element) } }
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
                }
                .scrollBounceBehavior(.basedOnSize)
                .frame(height: min(max(height, 32), 240))
                if question.files.contains(where: \.isRisky) { WarningRow(text: model.strings(.incomingRisky)) }
            }
        } actions: {
            Button(model.strings(.decline)) { answer(false) }.buttonStyle(.plainAction(palette.error)).accessibilityIdentifier("decline")
            Button(model.strings(.accept)) { answer(true) }.buttonStyle(.plainAction).accessibilityIdentifier("accept")
        }
    }

    private func row(_ file: OfferedFile) -> some View {
        HStack(spacing: 6) {
            Icon(.descriptionOutlined, size: 18).padding(.trailing, 4)
            Text(file.path).typography(.bodySmall).lineLimit(1).truncationMode(.middle).frame(maxWidth: .infinity, alignment: .leading)
            if file.isRisky { Tag(text: model.strings(.riskyFile), color: BeemColor.warning) }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
    }

    private func answer(_ accept: Bool) {
        Task { await model.perform { await $0.answerOffer(accept: accept) } }
    }
}

private struct TextDialog: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    @State private var height: CGFloat = 320
    let received: ReceivedText
    let dismiss: () -> Void

    var body: some View {
        DialogCard(title: model.strings(.incomingText, received.peerLabel)) {
            ScrollView {
                Text(received.text)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
                    .accessibilityIdentifier("receivedText")
            }
            .scrollBounceBehavior(.basedOnSize)
            .frame(height: min(max(height, 20), 320))
        } actions: {
            Button(model.strings(.close), action: dismiss)
                .buttonStyle(.plainAction(palette.onSurfaceVariant))
                .accessibilityIdentifier("closeText")
            Button(model.strings(.copy)) {
                model.copy(received.text)
                model.show(toast: model.strings(.copied))
                dismiss()
            }
            .buttonStyle(.plainAction)
            .accessibilityIdentifier("copyText")
        }
    }
}
