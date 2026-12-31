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
        app.launchArguments = ["-AppleLanguages", "(\(language))", "-ui.locale", language, "-ui.themeMode", theme, "-security.scramblePad", "YES", "-security.autoLock", "0"] + extra
        app.launch()
    }

    func startFresh() {
        launch()
        let start = app.buttons["getStarted"]
        if !start.waitForExistence(timeout: 10), app.buttons["reset"].exists {
            reveal(app.buttons["reset"])
            app.buttons["reset"].tap()
            app.buttons["dialogConfirm"].tap()
        }
        XCTAssertTrue(start.waitForExistence(timeout: 15))
    }

    func createIdentity() {
        app.buttons["getStarted"].tap()
        enter(pin)
        enter(pin, submits: false)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 30))
        answerNotificationQuestion()
    }

    func enter(_ digits: String, submits: Bool = true) {
        XCTAssertTrue(app.buttons["digit-0"].waitForExistence(timeout: 15))
        let frames = (0...9).map { app.buttons["digit-\($0)"].frame }
        let origin = app.coordinate(withNormalizedOffset: .zero)
        for digit in digits.compactMap(\.wholeNumberValue) {
            origin.withOffset(CGVector(dx: frames[digit].midX, dy: frames[digit].midY)).tap()
        }
        guard submits else { return }
        reveal(app.buttons["pinContinue"])
        app.buttons["pinContinue"].tap()
    }

    func tab(_ index: Int) {
        app.buttons["tab-" + ["beam", "devices", "activity", "settings"][index]].tap()
    }

    var tabArea: CGRect {
        let bar = element("homeBar")
        return bar.exists ? bar.frame : .null
    }

    func goBack() {
        app.buttons["back"].tap()
    }

    func openSettings(_ row: String) {
        tab(3)
        reveal(app.buttons[row])
        app.buttons[row].tap()
    }

    func waitForTor() {
        let ready = expectation(for: NSPredicate(format: "label IN {'Ready over Tor', 'Tor üzerinden hazır'}"), evaluatedWith: element("torChip"))
        wait(for: [ready], timeout: 180)
    }

    func expectProblem(_ text: String) {
        XCTAssertTrue(briefly(text, timeout: 5))
        XCTAssertTrue(app.staticTexts[text].waitForNonExistence(timeout: 5))
    }

    func briefly(_ text: String, timeout: TimeInterval) -> Bool {
        let end = Date.now.addingTimeInterval(timeout)
        repeat {
            if app.staticTexts[text].exists { return true }
        } while Date.now < end
        return false
    }

    func answerNotificationQuestion() {
        let question = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.firstMatch
        if question.waitForExistence(timeout: 5) { question.buttons.element(boundBy: 1).tap() }
    }

    func reveal(_ element: XCUIElement) {
        for _ in 0..<10 where !element.isHittable { app.swipeUp() }
    }

    func element(_ identifier: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: identifier).firstMatch
    }

    func reset(confirm: String = "Reset and wipe") {
        tab(0)
        tab(3)
        reveal(app.buttons["reset"])
        app.buttons["reset"].tap()
        app.buttons[confirm].tap()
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
