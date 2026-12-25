import BeemioKit
import StadeUI
import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.isSceneCaptured) private var isCaptured
    @Environment(\.stadePalette) private var palette
    @State private var confirmsReset = false

    var body: some View {
        ZStack {
            palette.background.color.ignoresSafeArea()
            stage
            if isCaptured { captureCover }
        }
        .tint(palette.primary.color)
        .font(StadeFont.body)
        .foregroundStyle(palette.onBackground.color)
        .sensoryFeedback(.success, trigger: model.copies)
        .sensoryFeedback(trigger: model.stage) { _, stage in stage == .unlocked ? .success : nil }
        .sensoryFeedback(trigger: model.unlockProblem) { _, problem in problem == nil ? nil : .error }
        .alert(
            model.failure.map { model.strings($0) } ?? "",
            isPresented: Binding { model.failure != nil } set: { if !$0 { model.failure = nil } }
        ) {
            Button(model.strings(.ok), role: .cancel) {}
        }
    }

    @ViewBuilder private var stage: some View {
        switch model.stage {
        case .loading: ProgressView().accessibilityLabel(model.strings(.loading))
        case .onboarding: OnboardingScreen()
        case .locked: LockScreen()
        case .unlocked: HomeView()
        case .damaged:
            VStack {
                StadeEmptyState(systemImage: "exclamationmark.lock.fill", title: model.strings(.damagedTitle), message: model.strings(.damagedBody))
                ResetButton(confirms: $confirmsReset)
            }
            .frame(maxWidth: 480)
        case .unavailable:
            VStack {
                StadeEmptyState(systemImage: "externaldrive.badge.xmark", title: model.strings(.damagedTitle), message: model.strings(.storageUnavailable))
                Button(model.strings(.tryAgain)) { Task { await model.open() } }.buttonStyle(StadeFilledButtonStyle()).padding(24)
            }
            .frame(maxWidth: 480)
        }
    }

    private var captureCover: some View {
        ZStack {
            StadePrivacyCover(mark: BeemioMark.shape)
            Text(model.strings(.screenCaptured)).padding(.top, 180).padding(.horizontal, 32)
        }
        .multilineTextAlignment(.center)
    }
}

struct HomeView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette

    var body: some View {
        let isAsking = model.snapshot.pairingQuestion != nil || model.snapshot.offerQuestion != nil || !model.snapshot.texts.isEmpty
        ZStack {
            TabView {
                BeamScreen().tabItem { Label(model.strings(.tabBeam), systemImage: "arrow.down.to.line") }
                DevicesScreen().tabItem { Label(model.strings(.tabDevices), systemImage: "laptopcomputer.and.iphone") }
                ActivityScreen().tabItem { Label(model.strings(.tabActivity), systemImage: "clock.fill") }
                SettingsScreen().tabItem { Label(model.strings(.tabSettings), systemImage: "gearshape.fill") }
            }
            .accessibilityHidden(isAsking)
            if isAsking {
                palette.background.color.ignoresSafeArea()
                Group {
                    if let question = model.snapshot.pairingQuestion {
                        PairingQuestionView(question: question)
                    } else if let question = model.snapshot.offerQuestion {
                        OfferQuestionView(question: question)
                    } else if let received = model.snapshot.texts.first {
                        IncomingTextView(received: received)
                    }
                }
                .accessibilityAddTraits(.isModal)
            }
        }
    }
}

struct PairingQuestionView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let question: PairingQuestion

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                Text(model.strings(.sasTitle)).font(StadeFont.titleLarge).accessibilityAddTraits(.isHeader)
                Text(question.code)
                    .font(.system(.largeTitle, design: .monospaced).weight(.semibold))
                    .speechSpellsOutCharacters()
                    .accessibilityIdentifier("sas")
                Text(model.strings(.sasBody, question.peerLabel))
                Text(question.peerId).font(StadeFont.bodySmall.monospaced()).foregroundStyle(palette.onSurfaceVariant.color)
                Button(model.strings(.sasMatch)) { answer(true) }.buttonStyle(StadeFilledButtonStyle()).accessibilityIdentifier("sasMatch")
                Button(model.strings(.sasMismatch)) { answer(false) }.buttonStyle(StadeFilledButtonStyle(.destructive)).accessibilityIdentifier("sasMismatch")
            }
            .multilineTextAlignment(.center)
            .padding(24)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
    }

    private func answer(_ matches: Bool) {
        Task { await model.perform { await $0.answerPairing(matches: matches) } }
    }
}

struct OfferQuestionView: View {
    @Environment(AppModel.self) private var model
    let question: OfferQuestion

    var body: some View {
        Screen {
            VStack(alignment: .leading, spacing: 12) {
                Text(model.strings(.incomingTitle)).font(StadeFont.titleLarge).accessibilityAddTraits(.isHeader)
                Text(model.strings(.incomingBody, question.peerLabel))
                Text(question.peerId).font(StadeFont.bodySmall.monospaced()).foregroundStyle(.secondary)
                if question.files.contains(where: \.isRisky) {
                    Notice(title: model.strings(.riskyFile), message: model.strings(.riskyFiles))
                }
                HStack(spacing: 12) {
                    Button(model.strings(.decline)) { answer(false) }.buttonStyle(StadeFilledButtonStyle(.tonal)).accessibilityIdentifier("decline")
                    Button(model.strings(.accept)) { answer(true) }.buttonStyle(StadeFilledButtonStyle()).accessibilityIdentifier("accept")
                }
            }
            .padding(.top, 24)
            StadeSectionLabel(model.filesSummary(question.files.count, question.totalBytes))
            LazyVStack(spacing: 2) {
                ForEach(Array(question.files.enumerated()), id: \.offset) { index, file in
                    StadeRow(
                        title: file.path, subtitle: model.size(file.size) + (file.isRisky ? " · " + model.strings(.riskyFile) : ""),
                        systemImage: file.isRisky ? "exclamationmark.triangle.fill" : "doc.fill", position: .at(index, of: question.files.count)
                    )
                }
            }
        }
    }

    private func answer(_ accept: Bool) {
        Task { await model.perform { await $0.answerOffer(accept: accept) } }
    }
}
