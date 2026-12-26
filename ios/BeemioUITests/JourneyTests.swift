import XCTest

final class JourneyTests: BeemioUITestCase {
    func testIdentityPairingScreensAndLock() throws {
        startFresh()
        XCTAssertFalse(app.staticTexts["This early iPhone version does not include Tor yet, so it cannot exchange files."].exists)
        app.buttons["getStarted"].tap()
        enter(pin)
        enter(String(pin.reversed()) + "0")
        XCTAssertTrue(app.staticTexts["The PINs did not match. Start again."].waitForExistence(timeout: 5))
        enter(pin)
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 30))
        XCTAssertFalse(element("offline").exists)
        XCTAssertFalse(app.buttons["send"].isEnabled)

        tab(1)
        app.buttons["pairDevice"].tap()
        XCTAssertTrue(element("qr").waitForExistence(timeout: 10))
        XCTAssertFalse(element("offlineCode").exists)
        app.segmentedControls.buttons["Scan code"].tap()
        XCTAssertTrue(element("cameraMissing").waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["connect"].isEnabled)
        let field = element("code")
        field.tap()
        field.typeText("not a code")
        app.buttons["connect"].tap()
        XCTAssertTrue(app.staticTexts["That is not a Beemio pairing code."].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()

        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 10) || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(app.staticTexts["Beemio is locked"].waitForExistence(timeout: 15))
        enter(pin + "0")
        XCTAssertTrue(app.staticTexts["Wrong PIN"].waitForExistence(timeout: 10))
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 15))

        launch()
        XCTAssertTrue(app.staticTexts["Beemio is locked"].waitForExistence(timeout: 15))
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 15))
        reset()
    }

    func testRenameAndSettings() throws {
        startFresh()
        createIdentity()
        tab(1)
        app.buttons["rename"].tap()
        let field = app.alerts.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.typeText(" test")
        app.alerts.buttons["Save"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS ' test'")).firstMatch.waitForExistence(timeout: 5))
        tab(3)
        reveal(element("tor"))
        XCTAssertFalse(element("tor").label.contains("Not included in this version"))
        app.buttons["licenses"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Stade Core'")).firstMatch.waitForExistence(timeout: 10))
        let tor = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Tor'")).firstMatch
        reveal(tor)
        XCTAssertTrue(tor.exists)
        app.navigationBars.buttons.element(boundBy: 0).tap()
        reset()
    }

    func testChoosingAPhoto() throws {
        startFresh()
        createIdentity()
        app.buttons["choosePhotos"].tap()
        let photo = app.images.matching(NSPredicate(format: "label BEGINSWITH 'Photo'")).firstMatch
        XCTAssertTrue(photo.waitForExistence(timeout: 30))
        photo.tap()
        app.buttons["Add"].firstMatch.tap()
        XCTAssertTrue(app.buttons["clear"].waitForExistence(timeout: 30))
        XCTAssertFalse(app.buttons["send"].isEnabled)
        app.buttons["clear"].tap()
        XCTAssertTrue(app.buttons["clear"].waitForNonExistence(timeout: 5))
        reset()
    }
}
