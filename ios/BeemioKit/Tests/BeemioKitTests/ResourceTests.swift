import StadeUI
import XCTest
@testable import BeemioKit

final class ResourceTests: XCTestCase {
    private func arguments(_ text: String) -> [String] {
        text.matches(of: /%(@|lld)/).map { String($0.output.0) }
    }

    func testEveryTextExistsInBothLanguages() {
        let english = BeemioResources.localizer(.english)
        let turkish = BeemioResources.localizer(.turkish)
        XCTAssertEqual(english.keys, turkish.keys)
        let used = Set(TextKey.allCases.map(\.rawValue))
        for key in used { XCTAssertTrue(english.keys.contains(key) || english.keys.contains(key + ".other"), key) }
        for key in english.keys {
            XCTAssertTrue(used.contains(key.components(separatedBy: ".")[0]), key)
            XCTAssertFalse(english.text(key).isEmpty)
            XCTAssertFalse(turkish.text(key).isEmpty)
            if !key.hasSuffix(".one") { XCTAssertEqual(arguments(english.text(key)), arguments(turkish.text(key)), key) }
        }
        XCTAssertEqual(english.plural(.fileCount, 1), "1 file")
        XCTAssertEqual(turkish.plural(.fileCount, 3), "3 dosya")
    }

    func testLicencesAreComplete() throws {
        let catalog = try BeemioResources.licenses()
        XCTAssertEqual(catalog.components.first?.name, "Beemio")
        XCTAssertGreaterThan(catalog.components.count, 90)
        for component in catalog.components {
            for digest in component.texts { XCTAssertFalse(try catalog.text(digest).isEmpty) }
        }
    }
}
