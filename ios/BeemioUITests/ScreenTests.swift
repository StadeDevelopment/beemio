import XCTest

final class ScreenTests: BeemioUITestCase {
    func testChangingThePin() throws {
        startFresh()
        createIdentity()
        let old = pin
        let next = String(old.reversed()) + "7"
        tab(3)
        app.buttons["changePin"].tap()
        enter(next)
        enter(next)
        enter(next)
        XCTAssertTrue(app.staticTexts["Wrong PIN"].waitForExistence(timeout: 15))
        enter(old)
        enter(next)
        enter(old)
        XCTAssertTrue(app.staticTexts["The PINs did not match. Start again."].waitForExistence(timeout: 5))
        enter(next)
        enter(next)
        XCTAssertTrue(app.buttons["lockNow"].waitForExistence(timeout: 20))
        app.buttons["lockNow"].tap()
        enter(old)
        XCTAssertTrue(app.staticTexts["Wrong PIN"].waitForExistence(timeout: 15))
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
        XCTAssertFalse(app.buttons["send"].isEnabled)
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
        app.alerts.buttons["Delete"].tap()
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
        XCTAssertFalse(element("offline").exists)
        text.tap()
        text.typeText("hello")
        app.buttons["OK"].firstMatch.tap()
        reveal(app.buttons["sendText"])
        XCTAssertFalse(app.buttons["sendText"].isEnabled)
        app.navigationBars.buttons.element(boundBy: 0).tap()
        reveal(app.buttons["openBeam"])
        app.buttons["openBeam"].tap()
        let link = element("beamLink")
        XCTAssertTrue(link.waitForExistence(timeout: 5))
        XCTAssertFalse(element("offline").exists)
        link.tap()
        link.typeText("BEEMIO:B1:AAAA")
        reveal(app.buttons["connect"])
        app.buttons["connect"].tap()
        XCTAssertTrue(app.staticTexts["That is not a Beemio beam link."].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        reset()
    }

    func testScreensPassTheAccessibilityAudit() throws {
        startFresh()
        continueAfterFailure = true
        try audit("onboarding")
        app.buttons["getStarted"].tap()
        try audit("new pin")
        enter(pin)
        enter(pin)
        XCTAssertTrue(app.buttons["chooseFiles"].waitForExistence(timeout: 30))
        try audit("beam")
        for (index, name) in [(1, "devices"), (2, "activity"), (3, "settings")] {
            tab(index)
            try audit(name)
            app.swipeUp()
            try audit(name + " end")
        }
        tab(0)
        app.swipeUp()
        try audit("beam end")
        for screen in ["openText", "openBeam"] {
            reveal(app.buttons[screen])
            app.buttons[screen].tap()
            XCTAssertTrue(element(screen == "openText" ? "text" : "beamLink").waitForExistence(timeout: 5))
            try audit(screen)
            app.navigationBars.buttons.element(boundBy: 0).tap()
        }
        tab(1)
        reveal(app.buttons["pairDevice"])
        app.buttons["pairDevice"].tap()
        XCTAssertTrue(element("qr").waitForExistence(timeout: 10))
        try audit("pair")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        reset()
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
        let contrast = try ScreenContrast(app)
        var systemTabTitles = tabBar.isNull || UIDevice.current.userInterfaceIdiom != .pad ? 0 : 4
        try app.performAccessibilityAudit(for: checks) { issue in
            guard let element = issue.element else {
                let isTabTitle = issue.auditType == .dynamicType && issue.detailedDescription.hasSuffix("UILabel") && systemTabTitles > 0
                if isTabTitle { systemTabTitles -= 1 }
                print("AUDIT\(isTabTitle ? " exempt" : "") \(screen): \(issue.detailedDescription)")
                return isTabTitle
            }
            let measured = issue.auditType == .contrast ? contrast.ratio(in: Self.textArea(of: element.frame)) : 0
            let isExempt = switch issue.auditType {
            case .contrast:
                !element.isEnabled || tabBar.contains(CGPoint(x: element.frame.midX, y: element.frame.midY))
                    || measured >= 4.5
            case .hitRegion: [.textField, .textView, .other].contains(element.elementType)
            default: false
            }
            print("AUDIT\(isExempt ? " exempt" : "") \(screen): \(issue.compactDescription) \(element.elementType.rawValue) \(element.identifier) \(element.label) \(measured)")
            return isExempt
        }
    }

    private static func textArea(of frame: CGRect) -> CGRect {
        guard frame.height >= 72, frame.width > 240 else { return frame }
        return CGRect(x: frame.minX + 76, y: frame.minY, width: frame.width - 76 - 44, height: frame.height)
    }
}
