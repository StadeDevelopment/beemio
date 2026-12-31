import XCTest

final class ScreenTests: BeemioUITestCase {
    func testChangingThePin() throws {
        startFresh()
        createIdentity()
        let old = pin
        let next = String(old.reversed()) + "7"
        openSettings("security")
        app.buttons["changePin"].tap()
        enter(next)
        enter(next)
        enter(next, submits: false)
        expectProblem("Current PIN is incorrect")
        enter(old)
        enter(next)
        enter(old)
        expectProblem("PINs do not match")
        enter(next)
        enter(next, submits: false)
        XCTAssertTrue(app.buttons["lockNow"].waitForExistence(timeout: 20))
        app.buttons["lockNow"].tap()
        enter(old)
        XCTAssertTrue(briefly("Wrong PIN", timeout: 15))
        enter(next)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 20))
        reset()
    }

    func testChoosingAFile() throws {
        startFresh()
        createIdentity()
        let name = "beemio-synthetic.txt"
        let folder = try SimulatorFiles.onMyPhone()
        try SimulatorFiles.write(name, "synthetic", in: folder)
        defer { try? FileManager.default.removeItem(at: folder.appendingPathComponent(name)) }
        app.buttons["chooseFiles"].tap()
        let file = app.cells.matching(NSPredicate(format: "label CONTAINS 'beemio-synthetic'")).firstMatch
        if !file.waitForExistence(timeout: 15) {
            let browse = app.tabBars.buttons["Browse"]
            if browse.exists { browse.tap() }
            let local = app.cells.matching(NSPredicate(format: "label CONTAINS 'On My iP'")).firstMatch
            if local.waitForExistence(timeout: 5) { local.tap() }
        }
        XCTAssertTrue(file.waitForExistence(timeout: 15))
        file.tap()
        let open = app.buttons["Open"].firstMatch
        if open.waitForExistence(timeout: 5), open.isEnabled { open.tap() }
        XCTAssertTrue(app.staticTexts[name].waitForExistence(timeout: 20))
        XCTAssertFalse(app.buttons["send-0"].exists)
        waitForTor()
        XCTAssertTrue(app.buttons["createBeam"].isEnabled)
        app.buttons["Remove " + name].tap()
        XCTAssertTrue(app.staticTexts[name].waitForNonExistence(timeout: 5))
        reset()
    }

    func testReceivedFilesOpenShareAndDelete() throws {
        startFresh()
        createIdentity()
        let folder = try SimulatorFiles.received()
        try SimulatorFiles.write("note.txt", "synthetic preview text", in: folder)
        try SimulatorFiles.write("setup.sh", "synthetic", in: folder)
        tab(2)
        let note = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'received-' AND label CONTAINS 'note.txt'")).firstMatch
        let script = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'received-' AND label CONTAINS 'setup.sh'")).firstMatch
        XCTAssertTrue(note.waitForExistence(timeout: 10))
        XCTAssertFalse(script.isEnabled)
        note.tap()
        let shown = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'synthetic preview text' OR value CONTAINS 'synthetic preview text'")).firstMatch
        XCTAssertTrue(shown.waitForExistence(timeout: 20))
        capture("en-light-preview")
        app.buttons["QLOverlayDoneButtonAccessibilityIdentifier"].tap()
        XCTAssertTrue(element("QLPreviewControllerView").waitForNonExistence(timeout: 10))

        app.buttons["Share note.txt"].tap()
        XCTAssertTrue(element("ActivityListView").waitForExistence(timeout: 20))
        XCTAssertTrue(element("LP.CaptionBar.TopCaption").waitForExistence(timeout: 10))
        XCTAssertEqual(element("LP.CaptionBar.TopCaption").label, "note")
        XCTAssertTrue(app.cells["Copy"].waitForExistence(timeout: 10))
        capture("en-light-share")
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap()
        XCTAssertTrue(element("ActivityListView").waitForNonExistence(timeout: 10))

        app.buttons["Delete note.txt"].tap()
        app.buttons["dialogConfirm"].tap()
        XCTAssertTrue(note.waitForNonExistence(timeout: 10))
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.appendingPathComponent("note.txt").path))
        reset()
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.appendingPathComponent("setup.sh").path))
    }

    func testTextNeedsARecipientAndLinksAreChecked() throws {
        startFresh()
        createIdentity()
        reveal(app.buttons["openText"])
        app.buttons["openText"].tap()
        let text = element("text")
        XCTAssertTrue(text.waitForExistence(timeout: 5))
        text.tap()
        text.typeText("hello")
        XCTAssertFalse(app.buttons["send-0"].exists)
        app.buttons["closeText"].tap()
        XCTAssertTrue(text.waitForNonExistence(timeout: 5))
        waitForTor()
        app.buttons["openBeam"].tap()
        let link = element("beamLink")
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        link.tap()
        link.typeText("BEEMIO:B1:AAAA")
        reveal(app.buttons["connect"])
        app.buttons["connect"].tap()
        XCTAssertTrue(app.staticTexts["That is not a Beemio beam link."].waitForExistence(timeout: 5))
        app.buttons["dialogCancel"].tap()
        reset()
    }

    func testScreensPassTheAccessibilityAudit() throws {
        startFresh()
        continueAfterFailure = true
        try audit("onboarding")
        app.buttons["getStarted"].tap()
        try audit("new pin")
        enter(pin)
        enter(pin, submits: false)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 30))
        answerNotificationQuestion()
        waitForTor()
        try audit("beam")
        for (index, name) in [(1, "devices"), (2, "activity"), (3, "settings")] {
            tab(index)
            try audit(name)
            app.swipeUp()
            try audit(name + " end")
        }
        for row in ["theme", "language", "network", "security", "about"] {
            tab(0)
            openSettings(row)
            try audit(row)
            if row == "network" { checkTheSpokenSwitch() }
        }
        tab(0)
        app.swipeUp()
        try audit("beam end")
        for screen in ["openText", "openBeam"] {
            reveal(app.buttons[screen])
            app.buttons[screen].tap()
            XCTAssertTrue(element(screen == "openText" ? "text" : "beamLink").waitForExistence(timeout: 5))
            try audit(screen)
            app.buttons[screen == "openText" ? "closeText" : "dialogCancel"].tap()
        }
        tab(1)
        reveal(app.buttons["pairDevice"])
        app.buttons["pairDevice"].tap()
        XCTAssertTrue(element("qr").waitForExistence(timeout: 10))
        try audit("pair")
        goBack()
        reset()
    }

    private func checkTheSpokenSwitch() {
        let boost = app.switches["lanBoost"]
        XCTAssertEqual(
            boost.label,
            "Local network boost, When both devices are on the same Wi-Fi, send directly instead of through Tor. Still end-to-end "
                + "encrypted; your local IP is shown only to the paired device. Turn it on on both devices."
        )
        XCTAssertEqual(boost.value as? String, "0")
    }

    private func audit(_ screen: String) throws {
        let checks: [XCUIAccessibilityAuditType] = [
            .elementDetection, .hitRegion, .sufficientElementDescription, .trait, .dynamicType, .textClipped, .contrast
        ]
        do {
            try auditOnce(screen, XCUIAccessibilityAuditType(checks))
        } catch let error as NSError where error.domain == "com.apple.xcode.xctest.accessibilityAudit" && error.code == -56 {
            print("AUDIT \(screen): timed out, running each check alone")
            for check in checks { try auditOnce(screen, check) }
        }
    }

    private func auditOnce(_ screen: String, _ checks: XCUIAccessibilityAuditType) throws {
        Thread.sleep(forTimeInterval: 1.5)
        let buttons = app.buttons.allElementsBoundByIndex.map { (label: $0.label.trimmingCharacters(in: .whitespaces), frame: $0.frame) }
        let labelled = buttons.filter { !$0.label.isEmpty }.map(\.frame)
        XCTAssertFalse(labelled.isEmpty)
        for button in buttons where button.label.isEmpty {
            XCTAssertTrue(labelled.contains(button.frame), "unlabelled button on \(screen) at \(button.frame)")
        }
        let tabBar = tabArea
        try app.performAccessibilityAudit(for: checks) { issue in
            guard let element = issue.element else {
                print("AUDIT \(screen): \(issue.detailedDescription)")
                return false
            }
            let frame = element.frame
            let measured = issue.auditType == .contrast ? (try? ScreenContrast(self.app))?.ratio(in: Self.textArea(of: frame)) ?? 0 : 0
            let isExempt = switch issue.auditType {
            case .contrast:
                !element.isEnabled || tabBar.contains(CGPoint(x: element.frame.midX, y: element.frame.midY))
                    || measured >= 4.5
            case .hitRegion: [.textField, .textView, .other].contains(element.elementType)
            default: false
            }
            print("AUDIT\(isExempt ? " exempt" : "") \(screen): \(issue.compactDescription) \(element.elementType.rawValue) \(element.identifier) \(element.label) \(measured) \(frame)")
            return isExempt
        }
    }

    private static func textArea(of frame: CGRect) -> CGRect {
        guard frame.height >= 72, frame.width > 240 else { return frame }
        return CGRect(x: frame.minX + 76, y: frame.minY, width: frame.width - 76 - 44, height: frame.height)
    }
}
