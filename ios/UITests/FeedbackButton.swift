import XCTest

/// Send feedback from the sign-in screen, the main screen's toolbar and, on iPad, the sidebar's foot. A simulator has no
/// Mail, so each tap ends in the clipboard toast (`xcrun simctl pbpaste` shows what was copied).
/// Starts signed out: run with RESET=1 TEST=UITests/FeedbackButton and ABS_URL, ABS_USER, ABS_PASS as tour.sh says.
final class FeedbackButton: XCTestCase {
    let env = ProcessInfo.processInfo.environment
    let app = XCUIApplication()

    func shot(_ name: String) {
        let out = env["SHOTS"] ?? "/tmp/absplus-shots"
        try? FileManager.default.createDirectory(atPath: out, withIntermediateDirectories: true)
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(out)/\(name).png"))
    }

    /// Taps and waits for the toast, then for it to go so the next tap shows a new one.
    func send(_ button: XCUIElement, shot name: String) {
        XCTAssert(button.waitForExistence(timeout: 20), "missing \(button)")
        shot(name + "-before")
        button.tap()
        let toast = app.staticTexts["No mail app opened, so the address and details are copied."]
        XCTAssert(toast.waitForExistence(timeout: 5), "no toast")
        shot(name)
        toast.tap() // dismisses it
        XCTAssert(toast.waitForNonExistence(timeout: 5))
    }

    func testFeedback() throws {
        continueAfterFailure = false
        app.launch()
        send(app.buttons["Send feedback"], shot: "feedback-1-sign-in")

        let url = app.textFields["Server URL"]
        url.tap()
        url.typeText(env["ABS_URL"]!)
        app.textFields["Username"].tap()
        app.typeText(env["ABS_USER"]!)
        app.secureTextFields["Password"].tap()
        app.typeText(env["ABS_PASS"]!)
        app.buttons["Sign in"].tap()
        for a in [app, XCUIApplication(bundleIdentifier: "com.apple.springboard")] where a.buttons["Not Now"].waitForExistence(timeout: 5) {
            a.buttons["Not Now"].tap()
            break
        }
        send(app.navigationBars.buttons["Feedback"], shot: "feedback-2-home")

        if UIDevice.current.userInterfaceIdiom == .pad {
            let foot = app.buttons.matching(NSPredicate(format: "label == 'Send feedback'")).firstMatch
            if !(foot.exists && foot.isHittable) { // open the sidebar unless it already is
                app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'sidebar' AND NOT label CONTAINS[c] 'hide'")).firstMatch.tap()
            }
            send(foot, shot: "feedback-3-sidebar")
        }
    }
}
