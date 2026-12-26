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

    func testBiometricUnlock() throws {
        setBiometricsEnrolled(true)
        defer { setBiometricsEnrolled(false) }
        startFresh()
        createIdentity()
        tab(3)
        let toggle = app.switches["biometrics"]
        reveal(toggle)
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons["Allow"]
        if allow.waitForExistence(timeout: 5) { allow.tap() }
        answerBiometrics(matching: true)
        let isOn = expectation(for: NSPredicate(format: "value == '1'"), evaluatedWith: toggle)
        wait(for: [isOn], timeout: 10)
        while !app.buttons["lockNow"].isHittable { app.swipeDown() }
        app.buttons["lockNow"].tap()
        XCTAssertTrue(app.staticTexts["Beemio is locked"].waitForExistence(timeout: 15))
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
        tab(3)
        reveal(app.buttons["duressPin"])
        app.buttons["duressPin"].tap()
        enter(pin)
        enter(pin)
        enter(pin)
        XCTAssertTrue(app.staticTexts["The duress PIN cannot match your real PIN."].waitForExistence(timeout: 15))
        enter(pin)
        enter(duress)
        enter(duress)
        XCTAssertTrue(app.buttons["duressRemove"].waitForExistence(timeout: 20))
        launch()
        XCTAssertTrue(app.staticTexts["Beemio is locked"].waitForExistence(timeout: 15))
        enter(duress)
        XCTAssertTrue(app.buttons["getStarted"].waitForExistence(timeout: 20))
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.appendingPathComponent("secret.txt").path))
    }
}
