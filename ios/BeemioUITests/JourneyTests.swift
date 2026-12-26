import XCTest

final class JourneyTests: BeemioUITestCase {
    func testIdentityPairingScreensAndLock() throws {
        startFresh()
        XCTAssertTrue(app.staticTexts["Routed over Tor onion services, never through a server"].exists)
        app.buttons["getStarted"].tap()
        enter(pin)
        enter(String((Int(String(pin.last!))! + 1) % 10) + pin.dropFirst(), submits: false)
        expectProblem("PINs do not match")
        enter(pin)
        enter(pin, submits: false)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 30))
        answerNotificationQuestion()
        XCTAssertTrue(app.buttons["pairNow"].exists)
        XCTAssertFalse(app.buttons["send-0"].exists)
        waitForTor()

        tab(1)
        app.buttons["pairDevice"].tap()
        XCTAssertTrue(element("qr").waitForExistence(timeout: 10))
        app.buttons["enterCode"].tap()
        XCTAssertTrue(element("cameraMissing").waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["connect"].isEnabled)
        let field = element("code")
        field.tap()
        field.typeText("not a code")
        app.buttons["connect"].tap()
        XCTAssertTrue(app.staticTexts["That is not a Beemio pairing code."].waitForExistence(timeout: 5))
        goBack()

        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 10) || app.state == .runningBackgroundSuspended)
        app.activate()
        XCTAssertTrue(app.buttons["digit-0"].waitForExistence(timeout: 15))
        enter(pin + "0")
        XCTAssertTrue(app.staticTexts["Wrong PIN"].waitForExistence(timeout: 10))
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 15))

        launch()
        XCTAssertTrue(app.buttons["digit-0"].waitForExistence(timeout: 15))
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 15))
        reset()
    }

    func testRenameAndSettings() throws {
        startFresh()
        createIdentity()
        tab(1)
        app.buttons["rename"].tap()
        let field = element("newName")
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(" test")
        app.buttons["Save"].tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS ' test'")).firstMatch.waitForExistence(timeout: 5))
        openSettings("network")
        XCTAssertTrue(element("tor").waitForExistence(timeout: 5))
        XCTAssertTrue(app.switches["lanBoost"].exists)
        goBack()
        openSettings("about")
        app.buttons["licenses"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Stade Core'")).firstMatch.waitForExistence(timeout: 10))
        let tor = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Tor'")).firstMatch
        reveal(tor)
        XCTAssertTrue(tor.exists)
        goBack()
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
        XCTAssertFalse(app.buttons["send-0"].exists)
        app.buttons["clear"].tap()
        XCTAssertTrue(app.buttons["clear"].waitForNonExistence(timeout: 5))
        reset()
    }
}
