import BeemioKit
import CoreImage
import Foundation
import StadeCrypto
import XCTest
@testable import Beemio

@MainActor
final class PlatformTests: XCTestCase {
    func testDeviceKeyLivesInTheKeychain() throws {
        let store = KeychainDeviceKeyStore(namespace: AppModel.keychain, purpose: "tests")
        try store.delete()
        XCTAssertNil(try store.load())
        let created = try store.create().withData { Data($0) }
        XCTAssertEqual(try store.load()?.withData { Data($0) }, created)
        XCTAssertEqual(created.count, 32)
        try store.delete()
        XCTAssertNil(try store.load())
    }

    func testCodeImageCanBeScanned() throws {
        let text = "BEEMIO-SYNTHETIC-" + String(repeating: "A7", count: 130)
        let image = try XCTUnwrap(CodeImage.render(text))
        let large = CIImage(cgImage: image).transformed(by: CGAffineTransform(scaleX: 6, y: 6))
        let padded = large.composited(over: CIImage(color: .white).cropped(to: large.extent.insetBy(dx: -40, dy: -40)))
        let detector = try XCTUnwrap(CIDetector(ofType: CIDetectorTypeQRCode, context: CIContext(), options: nil))
        XCTAssertEqual((detector.features(in: padded).first as? CIQRCodeFeature)?.messageString, text)
    }

    func testDeclaredCapabilities() throws {
        let information = try XCTUnwrap(Bundle.main.infoDictionary)
        XCTAssertNotNil(information["NSCameraUsageDescription"])
        XCTAssertNotNil(information["NSFaceIDUsageDescription"])
        XCTAssertNotNil(information["NSLocalNetworkUsageDescription"])
        XCTAssertNil(information["UIBackgroundModes"])
        XCTAssertNil(information["NSAppTransportSecurity"])
        for language in ["en", "tr"] {
            let url = try XCTUnwrap(Bundle.main.url(forResource: "InfoPlist", withExtension: "strings", subdirectory: nil, localization: language))
            let texts = try XCTUnwrap(NSDictionary(contentsOf: url) as? [String: String])
            XCTAssertEqual(Set(texts.keys), ["NSCameraUsageDescription", "NSFaceIDUsageDescription", "NSLocalNetworkUsageDescription"])
        }
        XCTAssertNotNil(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
    }
}
