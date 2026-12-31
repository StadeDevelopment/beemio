import XCTest

final class ScreenshotTests: BeemioUITestCase {
    func testMainScreens() throws {
        startFresh()
        for (language, theme) in [("en", "light"), ("tr", "light"), ("tr", "dark")] {
            launch(language, theme: theme)
            XCTAssertTrue(app.buttons["getStarted"].waitForExistence(timeout: 15))
            capture("\(language)-\(theme)-onboarding")
        }
        launch()
        createIdentity()
        for language in ["en", "tr"] {
            for theme in ["light", "dark"] {
                launch(language, theme: theme)
                tour("\(language)-\(theme)-")
            }
        }
        launch("tr", extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"])
        tour("tr-large-text-")
        reset(confirm: "Sıfırla ve sil")
    }

    private func tour(_ prefix: String) {
        XCTAssertTrue(app.buttons["digit-0"].waitForExistence(timeout: 15))
        capture(prefix + "lock")
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 20))
        waitForTor()
        capture(prefix + "beam")
        for (screen, name) in [("openText", "text"), ("openBeam", "open-link")] {
            reveal(app.buttons[screen])
            app.buttons[screen].tap()
            XCTAssertTrue(element(screen == "openText" ? "text" : "beamLink").waitForExistence(timeout: 5))
            capture(prefix + name)
            app.buttons[screen == "openText" ? "closeText" : "dialogCancel"].tap()
        }
        tab(1)
        capture(prefix + "devices")
        reveal(app.buttons["pairDevice"])
        app.buttons["pairDevice"].tap()
        XCTAssertTrue(element("qr").waitForExistence(timeout: 10))
        capture(prefix + "pair-show")
        app.buttons["enterCode"].tap()
        XCTAssertTrue(element("cameraMissing").waitForExistence(timeout: 5))
        capture(prefix + "pair-scan")
        goBack()
        tab(2)
        capture(prefix + "activity")
        tab(3)
        capture(prefix + "settings")
        reveal(app.buttons["reset"])
        capture(prefix + "settings-end")
        for row in ["theme", "language", "network", "security", "about"] {
            tab(0)
            openSettings(row)
            capture(prefix + row)
        }
    }
}
