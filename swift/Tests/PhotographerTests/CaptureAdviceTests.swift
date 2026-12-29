import XCTest
@testable import Photographer

final class CaptureAdviceTests: XCTestCase {
    private func frame(left: Bool) throws -> RGB16Image {
        var samples = [UInt16]()
        for y in 0..<8 {
            for x in 0..<16 {
                let v: UInt16 = (x < 8) == left && (x + y) % 2 == 0 ? 60000 : 6000
                samples.append(contentsOf: [v, v, v])
            }
        }
        return try RGB16Image(width: 16, height: 8, samples: samples)
    }

    func testJavaCoveragePrefixAndROI() throws {
        var advisor = try CaptureAdvisor(threshold: 0.3, blockSize: 8)
        let a = try frame(left: true), b = try frame(left: false)
        for _ in 1...3 {
            let report = try advisor.observe(a)
            XCTAssertEqual(report.advice, .changeFocus)
            XCTAssertEqual(report.unresolvedTiles, [1])
        }
        let result = try advisor.observe(b)
        XCTAssertEqual(result.frameCount, 4)
        XCTAssertEqual(result.advice, .complete)
        var roi = try CaptureAdvisor(threshold: 0.3, blockSize: 8, tiles: [0])
        XCTAssertEqual(try roi.observe(a).advice, .complete)
    }

    func testExposureGapsAndBudget() throws {
        var advisor = try CaptureAdvisor(threshold: 0.1, maxFrames: 2)
        let white = try RGB16Image(width: 8, height: 8, samples: Array(repeating: .max, count: 192))
        let black = try RGB16Image(width: 8, height: 8, samples: Array(repeating: 0, count: 192))
        XCTAssertEqual(try advisor.observe(white).advice, .shorterExposure)
        XCTAssertThrowsError(try advisor.observe(frame(left: true)))
        XCTAssertEqual(try advisor.observe(black).advice, .budgetExhausted)
        XCTAssertThrowsError(try advisor.observe(black))
        var fresh = try CaptureAdvisor(threshold: 0.1)
        XCTAssertEqual(try fresh.observe(black).advice, .longerExposure)
        XCTAssertThrowsError(try CaptureAdvisor(threshold: .nan))
    }

    func testUnmeasurableEdgeDoesNotPreventCompletion() throws {
        let input = try frame(left: true)
        var samples = [UInt16]()
        for y in 0..<8 { samples.append(contentsOf: input.samples[(y * 48)..<(y * 48 + 27)]) }
        var advisor = try CaptureAdvisor(threshold: 0.3, blockSize: 8)
        let report = try advisor.observe(RGB16Image(width: 9, height: 8, samples: samples))
        XCTAssertEqual(report.requiredTiles, 1)
        XCTAssertEqual(report.advice, .complete)
    }

    func testBlackoutDoesNotStartANewVisit() throws {
        var rule = try BirdTriggerPolicy(repeatSeconds: 0)
        let start = Date(timeIntervalSince1970: 0)
        XCTAssertTrue(rule.shouldCapture(at: start, birdPresent: true))
        rule.captureCommitted(at: start)
        XCTAssertFalse(rule.shouldCapture(at: start, birdPresent: true))
        XCTAssertFalse(rule.shouldCapture(at: start.addingTimeInterval(1), birdPresent: false))
        XCTAssertFalse(rule.shouldCapture(at: start.addingTimeInterval(30), birdPresent: false))
        XCTAssertFalse(rule.shouldCapture(at: start.addingTimeInterval(31), birdPresent: true))
        for i in 32...35 {
            XCTAssertFalse(rule.shouldCapture(at: start.addingTimeInterval(Double(i)), birdPresent: false))
        }
        XCTAssertTrue(rule.shouldCapture(at: start.addingTimeInterval(36), birdPresent: true))
    }
}
