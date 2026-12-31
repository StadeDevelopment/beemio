import XCTest
import notify

final class ProtectionTests: BeemioUITestCase {
    private func setBiometricsEnrolled(_ enrolled: Bool) {
        var token: Int32 = 0
        notify_register_check("com.apple.BiometricKit.enrollmentChanged", &token)
        notify_set_state(token, enrolled ? 1 : 0)
        notify_post("com.apple.BiometricKit.enrollmentChanged")
        notify_cancel(token)
        Thread.sleep(forTimeInterval: 1)
    }

    private func answerBiometrics(matching: Bool) {
        Thread.sleep(forTimeInterval: 1.5)
        for sensor in ["pearl", "fingerTouch"] {
            notify_post("com.apple.BiometricKit_Sim.\(sensor).\(matching ? "match" : "nomatch")")
        }
    }

    private func waitUntilTheScreenStandsStill() {
        let end = Date.now.addingTimeInterval(10)
        var last = Data(), repeats = 0
        while repeats < 3, Date.now < end {
            let shown = XCUIScreen.main.screenshot().pngRepresentation
            repeats = shown == last ? repeats + 1 : 0
            last = shown
            Thread.sleep(forTimeInterval: 0.4)
        }
        XCTAssertEqual(repeats, 3)
    }

    func testBiometricUnlock() throws {
        setBiometricsEnrolled(true)
        defer { setBiometricsEnrolled(false) }
        startFresh()
        createIdentity()
        openSettings("security")
        let toggle = app.switches["biometrics"]
        reveal(toggle)
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons["Allow"]
        if allow.waitForExistence(timeout: 5) { allow.tap() }
        answerBiometrics(matching: true)
        let isOn = expectation(for: NSPredicate(format: "value == '1'"), evaluatedWith: toggle)
        wait(for: [isOn], timeout: 10)
        waitUntilTheScreenStandsStill()
        while !app.buttons["lockNow"].isHittable { app.swipeDown() }
        app.buttons["lockNow"].tap()
        XCTAssertTrue(app.buttons["digit-0"].waitForExistence(timeout: 15))
        let unlock = app.buttons["biometrics"]
        reveal(unlock)
        unlock.tap()
        answerBiometrics(matching: true)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 20))
        reset()
    }

    func testDuressPinErasesTheApp() throws {
        startFresh()
        createIdentity()
        let folder = try SimulatorFiles.received()
        try SimulatorFiles.write("secret.txt", "synthetic", in: folder)
        let duress = String(pin.reversed()) + "7"
        openSettings("security")
        reveal(app.buttons["duressPin"])
        app.buttons["duressPin"].tap()
        enter(pin)
        enter(pin)
        expectProblem("Duress PIN can't match your real PIN")
        enter(duress)
        enter(duress, submits: false)
        XCTAssertTrue(app.buttons["duressPin"].waitForExistence(timeout: 20))
        app.buttons["duressPin"].tap()
        XCTAssertTrue(app.buttons["duressRemove"].waitForExistence(timeout: 20))
        launch()
        XCTAssertTrue(app.buttons["digit-0"].waitForExistence(timeout: 15))
        enter(duress)
        XCTAssertTrue(app.buttons["getStarted"].waitForExistence(timeout: 20))
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.appendingPathComponent("secret.txt").path))
    }
}
