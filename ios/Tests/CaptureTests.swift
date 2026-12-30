import XCTest
@testable import akebono

final class CaptureTests: XCTestCase {
    func testUnansweredPickerAndStream() {
        var step = CaptureStart.picker
        XCTAssertEqual(step.timeout(waitingFor: .picker)?.stage, "picker")
        XCTAssertEqual(step.timeout(waitingFor: .picker)?.error?.code, Int(ETIMEDOUT))
        step = .stream
        XCTAssertNil(step.timeout(waitingFor: .picker))
        XCTAssertEqual(step.timeout(waitingFor: .stream)?.stage, "stream")
        step.started(hasPicture: false)
        XCTAssertNil(step.timeout(waitingFor: .stream))
        XCTAssertEqual(step.timeout(waitingFor: .firstPicture)?.stage, "firstPicture")
        step = .sharing
        XCTAssertNil(step.timeout(waitingFor: .firstPicture))
        XCTAssertNil(step.seconds)
    }

    func testPictureBeforeStartCompletion() {
        var step = CaptureStart.stream
        step.started(hasPicture: true)
        XCTAssertEqual(step, .sharing)
        XCTAssertNil(step.timeout(waitingFor: .stream))
    }

    func testFailureBeforeAnyConnection() throws {
        let previous = Speed.captureFailure
        defer { Speed.captureFailure = previous }
        let error = NSError(domain: "test", code: 17, userInfo: [NSLocalizedDescriptionKey: "Detail", "irrelevant": Data()])
        let info: JSON = ["UIBackgroundModes": ["screen-capture"], "NSScreenCaptureUsageDescription": "Reason"]
        Speed.captureFailure = CaptureFailure("outputs", error).measurement(info: info)
        let row = try XCTUnwrap(Speed.captureFailure)
        XCTAssertTrue(JSONSerialization.isValidJSONObject(row))
        XCTAssertEqual(row["stage"] as? String, "outputs")
        XCTAssertEqual(row["domain"] as? String, "test")
        XCTAssertEqual(row["code"] as? Int, 17)
        XCTAssertEqual(row["description"] as? String, "Detail")
        XCTAssertEqual(row["background"] as? Bool, true)
        XCTAssertEqual(row["usageDescription"] as? Bool, true)
        XCTAssertNil(row["irrelevant"])
        let unavailable = CaptureFailure("unavailable").measurement(info: [:])
        XCTAssertEqual(unavailable["usageDescription"] as? Bool, false)
        XCTAssertEqual(unavailable["background"] as? Bool, false)
        XCTAssertNil(unavailable["code"])
    }
}
