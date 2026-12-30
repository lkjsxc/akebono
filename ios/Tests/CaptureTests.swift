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

    func testOneRetryOnlyForAnUnansweredOrUnsupportedPicker() throws {
        let display = CaptureAttempt(.display)
        let deadline = try XCTUnwrap(CaptureStart.picker.timeout(waitingFor: .picker))
        XCTAssertTrue(display.mayRetry(deadline, foreground: true))
        XCTAssertFalse(display.mayRetry(deadline, foreground: false))
        XCTAssertFalse(CaptureAttempt(.present).mayRetry(deadline, foreground: true))
        XCTAssertTrue(display.mayRetry(CaptureFailure("picker", POSIXError(.ETIMEDOUT)), foreground: true))
        XCTAssertTrue(display.mayRetry(CaptureFailure("picker"), foreground: true, unsupported: true))
        XCTAssertFalse(display.mayRetry(CaptureFailure("cancelled", CocoaError(.userCancelled)), foreground: true))
        XCTAssertFalse(display.mayRetry(CaptureFailure("picker", POSIXError(.EPERM)), foreground: true))
        XCTAssertFalse(display.mayRetry(CaptureFailure("stream", POSIXError(.ETIMEDOUT)), foreground: true))
        XCTAssertFalse(display.mayRetry(CaptureFailure("outputs"), foreground: true, unsupported: true))
    }

    func testLocalAndSystemTimeoutAreDistinct() throws {
        let deadline = try XCTUnwrap(CaptureStart.picker.timeout(waitingFor: .picker))
        let system = CaptureFailure("picker", POSIXError(.ETIMEDOUT))
        let display = CaptureAttempt(.display, now: 1).result(deadline, now: 31)
        let standard = CaptureAttempt(.present, now: 31).result(system, now: 31.25)
        XCTAssertEqual(display["source"] as? String, "deadline")
        XCTAssertEqual(standard["source"] as? String, "system")
        XCTAssertEqual(display["elapsedMs"] as? Int, 30000)
        XCTAssertEqual(standard["elapsedMs"] as? Int, 250)
        for row in [display, standard] {
            XCTAssertEqual(row["domain"] as? String, NSPOSIXErrorDomain)
            XCTAssertEqual(row["code"] as? Int, Int(ETIMEDOUT))
            XCTAssertEqual(row["stage"] as? String, "picker")
        }
    }

    func testRetrySuccessKeepsFirstAttempt() throws {
        let previous = Speed.captureAttempts
        defer { Speed.captureAttempts = previous }
        let deadline = try XCTUnwrap(CaptureStart.picker.timeout(waitingFor: .picker))
        var retry = CaptureAttempt(.present, now: 40)
        retry.details["selectedMs"] = 500
        Speed.captureAttempts = [CaptureAttempt(.display, now: 10).result(deadline, now: 40), retry.result(now: 41)]
        let rows = Speed.captureAttempts
        XCTAssertTrue(JSONSerialization.isValidJSONObject(rows))
        XCTAssertEqual(rows.compactMap { $0["method"] as? String }, ["display", "present"])
        XCTAssertEqual(rows.compactMap { $0["stage"] as? String }, ["picker", "sharing"])
        let success = try XCTUnwrap(rows.last)
        XCTAssertEqual(success["selectedMs"] as? Int, 500)
        XCTAssertEqual(success["elapsedMs"] as? Int, 1000)
        XCTAssertNil(success["code"])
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
