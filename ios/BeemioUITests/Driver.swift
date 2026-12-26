import XCTest

@MainActor
class BeemioUITestCase: XCTestCase {
    let app = XCUIApplication()
    private(set) var pin = ""

    override func setUp() async throws {
        continueAfterFailure = false
        pin = String(Int.random(in: 10_000_000...99_999_999))
    }

    func launch(_ language: String = "en", theme: String = "light", extra: [String] = []) {
        app.terminate()
        app.launchArguments = ["-AppleLanguages", "(\(language))", "-ui.locale", language, "-ui.themeMode", theme, "-security.scramblePad", "YES"] + extra
        app.launch()
    }

    func startFresh() {
        launch()
        let start = app.buttons["getStarted"]
        if !start.waitForExistence(timeout: 10), app.buttons["reset"].exists {
            reveal(app.buttons["reset"])
            app.buttons["reset"].tap()
            app.alerts.buttons["Reset and wipe"].tap()
        }
        XCTAssertTrue(start.waitForExistence(timeout: 15))
    }

    func createIdentity() {
        app.buttons["getStarted"].tap()
        enter(pin)
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 30))
    }

    func enter(_ digits: String) {
        XCTAssertTrue(app.buttons["digit-0"].waitForExistence(timeout: 15))
        let frames = (0...9).map { app.buttons["digit-\($0)"].frame }
        let origin = app.coordinate(withNormalizedOffset: .zero)
        for digit in digits.compactMap(\.wholeNumberValue) {
            origin.withOffset(CGVector(dx: frames[digit].midX, dy: frames[digit].midY)).tap()
        }
        reveal(app.buttons["pinContinue"])
        app.buttons["pinContinue"].tap()
    }

    func tab(_ index: Int) {
        (UIDevice.current.userInterfaceIdiom == .pad ? topTab(index) : app.tabBars.buttons.element(boundBy: index)).tap()
    }

    func topTab(_ index: Int) -> XCUIElement {
        let kinds = [XCUIElement.ElementType.button, .cell, .radioButton, .tab].map(\.rawValue)
        let name = ["Beam", "Devices", "Activity", "Settings"][index]
        return app.descendants(matching: .any).matching(NSPredicate(format: "label == %@ AND elementType IN %@", name, kinds)).firstMatch
    }

    var tabArea: CGRect {
        guard UIDevice.current.userInterfaceIdiom == .pad else {
            return app.tabBars.firstMatch.exists ? app.tabBars.firstMatch.frame : .null
        }
        return (0..<4).map(topTab).filter(\.exists).reduce(CGRect.null) { $0.union($1.frame) }
    }

    func reveal(_ element: XCUIElement) {
        for _ in 0..<10 where !element.isHittable { app.swipeUp() }
    }

    func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    func reset(confirm: String = "Reset and wipe") {
        tab(3)
        reveal(app.buttons["reset"])
        app.buttons["reset"].tap()
        app.alerts.buttons[confirm].tap()
        XCTAssertTrue(app.buttons["getStarted"].waitForExistence(timeout: 15))
    }

    func capture(_ name: String) {
        Thread.sleep(forTimeInterval: 0.8)
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
