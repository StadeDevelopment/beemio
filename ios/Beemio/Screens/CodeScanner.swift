@preconcurrency import AVFoundation
import BeemioKit
import StadeUI
import SwiftUI
import UIKit

struct CodeScanner: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openURL) private var openURL
    @State private var status = AVCaptureDevice.authorizationStatus(for: .video)
    let onCode: @MainActor (String) -> Void

    var body: some View {
        if AVCaptureDevice.default(for: .video) == nil {
            Notice(title: model.strings(.enterCode), message: model.strings(.cameraMissing), systemImage: "video.slash.fill")
                .accessibilityIdentifier("cameraMissing")
        } else {
            switch status {
            case .authorized:
                CameraView(onCode: onCode)
                    .frame(maxWidth: .infinity)
                    .aspectRatio(1, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: StadeRadius.large, style: .continuous))
                    .accessibilityLabel(model.strings(.enterCodeHint))
            case .notDetermined:
                Notice(title: model.strings(.enterCode), message: model.strings(.cameraReason), systemImage: "camera.fill")
                Button(model.strings(.cameraAllow)) {
                    Task { status = await AVCaptureDevice.requestAccess(for: .video) ? .authorized : .denied }
                }
                .buttonStyle(StadeFilledButtonStyle(.tonal))
            default:
                Notice(title: model.strings(.enterCode), message: model.strings(.cameraDenied), systemImage: "video.slash.fill")
                Button(model.strings(.openSettings)) {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                }
                .buttonStyle(StadeFilledButtonStyle(.tonal))
            }
        }
    }
}

private struct CameraView: UIViewRepresentable {
    let onCode: @MainActor (String) -> Void

    func makeCoordinator() -> Camera { Camera(onCode) }

    func makeUIView(context: Context) -> PreviewView {
        let view = PreviewView()
        view.preview.videoGravity = .resizeAspectFill
        view.preview.session = context.coordinator.session
        context.coordinator.start()
        return view
    }

    func updateUIView(_ view: PreviewView, context: Context) {}

    static func dismantleUIView(_ view: PreviewView, coordinator: Camera) {
        coordinator.stop()
    }

    final class PreviewView: UIView {
        override static var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }

    @MainActor
    final class Camera: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        let session = AVCaptureSession()
        private let queue = DispatchQueue(label: "dev.stade.beemio.camera")
        private let onCode: @MainActor (String) -> Void
        private var hasFinished = false

        init(_ onCode: @escaping @MainActor (String) -> Void) {
            self.onCode = onCode
        }

        func start() {
            guard let device = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: device) else { return }
            let output = AVCaptureMetadataOutput()
            session.beginConfiguration()
            if session.canAddInput(input) { session.addInput(input) }
            if session.canAddOutput(output) { session.addOutput(output) }
            session.commitConfiguration()
            guard output.availableMetadataObjectTypes.contains(.qr) else { return }
            output.setMetadataObjectsDelegate(self, queue: .main)
            output.metadataObjectTypes = [.qr]
            queue.async { [session] in session.startRunning() }
        }

        func stop() {
            hasFinished = true
            queue.async { [session] in session.stopRunning() }
        }

        nonisolated func metadataOutput(
            _ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection
        ) {
            guard let text = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue else { return }
            MainActor.assumeIsolated {
                guard !hasFinished else { return }
                stop()
                onCode(text)
            }
        }
    }
}
