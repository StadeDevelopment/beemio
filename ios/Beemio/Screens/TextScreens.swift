import BeemioKit
import StadeUI
import SwiftUI

struct TextScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var target: Data?
    @FocusState private var isWriting: Bool

    var body: some View {
        Screen {
            OfflineNotice()
            TextField(model.strings(.textHint), text: $text, axis: .vertical)
                .lineLimit(4...12)
                .focused($isWriting)
                .accessibilityIdentifier("text")
                .padding(.vertical, 14)
                .modifier(StadeFieldBackground(isInvalid: isTooLong))
                .padding(.top, 8)
            if isTooLong { ErrorText(text: model.strings(.textTooLong)).padding(12) }
            Recipients(target: $target)
            Button(model.strings(.send)) {
                guard let target else { return }
                Task { if await model.send(text: text, to: target) { dismiss() } }
            }
            .buttonStyle(StadeFilledButtonStyle())
            .disabled(!model.isOnline || isBlank || !model.snapshot.devices.contains { $0.id == target })
            .accessibilityIdentifier("sendText")
            .padding(.top, 16)
        }
        .navigationTitle(model.strings(.textTitle))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .keyboard) {
                Spacer()
                Button(model.strings(.ok)) { isWriting = false }
            }
        }
    }

    private var isBlank: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private var isTooLong: Bool { text.utf16.count > BeemioNode.textLimit }
}

struct IncomingTextView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.stadePalette) private var palette
    let received: ReceivedText

    var body: some View {
        Screen {
            Text(model.strings(.incomingText, received.peerLabel))
                .font(StadeFont.titleLarge)
                .accessibilityAddTraits(.isHeader)
                .padding(.vertical, 24)
            Text(verbatim: received.text)
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(16)
                .background(palette.surfaceContainer.color, in: RoundedRectangle(cornerRadius: StadeRadius.large, style: .continuous))
                .accessibilityIdentifier("incomingText")
            HStack(spacing: 12) {
                Button(model.strings(.copy)) { model.copy(received.text, expiresAfter: 120) }
                    .buttonStyle(StadeFilledButtonStyle(.tonal))
                    .accessibilityIdentifier("copyText")
                Button(model.strings(.close)) { Task { await model.perform { await $0.dismissText(received.id) } } }
                    .buttonStyle(StadeFilledButtonStyle())
                    .accessibilityIdentifier("closeText")
            }
            .padding(.top, 16)
        }
    }
}
