import XCTest

final class DiscoveryUITests: XCTestCase {
    func testSampleRefinementAndEdition() {
        let app = XCUIApplication()
        app.launch()
        let sample = app.buttons["sample-square-neck-puff-midi"]
        XCTAssertTrue(sample.waitForExistence(timeout: 15))
        sample.tap()
        let focus = app.buttons["focus"]
        XCTAssertTrue(focus.waitForExistence(timeout: 8))
        focus.tap()
        app.buttons["Bodice and neckline"].tap()
        let screenshot = XCTAttachment(screenshot: app.screenshot())
        screenshot.name = "SeamLens native pattern matches"
        screenshot.lifetime = .keepAlways
        add(screenshot)
        let maker = app.buttons["maker-1"]
        for _ in 0..<4 where !maker.isHittable { app.swipeUp() }
        XCTAssertTrue(maker.exists)
        maker.tap()
        XCTAssertTrue(app.alerts["Demo maker link"].waitForExistence(timeout: 5))
    }
}
