import XCTest
@testable import Photographer

final class ProcessingRouterTests: XCTestCase {
    typealias Router = ProcessingRouter

    // Remote total is 1 s compute + 0.25 s queue + 0.25 s round trip
    // + 1 s upload + 0.5 s download. Local compute takes four seconds.
    private func router(
        budget: Int = 100, localTime: Double = 4, localBytes: Int = 90, serverBudget: Int = 200,
        quality: Router.Quality = .sRGB16, queue: Double = 0.25, uploadRate: Double = 100
    ) -> Router {
        let job = Router.Capability(.focusStack, .sRGB16)
        let local = Router.Estimate(capabilities: [job], computeSeconds: localTime, workingBytes: localBytes)
        let server = Router.Estimate(
            capabilities: [.init(.focusStack, quality), .init(.develop, .sRGB16)], computeSeconds: 1, workingBytes: 150)
        let remote = Router.RemoteEstimate(
            server: server, serverBudgetBytes: serverBudget, deviceWorkingBytes: 20,
            queueSeconds: queue, roundTripSeconds: 0.25,
            uploadBytes: 100, uploadBytesPerSecond: uploadRate,
            downloadBytes: 100, downloadBytesPerSecond: 200)
        return Router(required: job, deviceBudgetBytes: budget, local: local, remote: remote)
    }

    func testLatencyQueueAndBothTransfersAffectSelection() throws {
        XCTAssertEqual(try router().select().destination, .local)
        let remote = try router().select(permission: .allowUpload)
        XCTAssertEqual(remote.destination, .remote)
        XCTAssertEqual(remote.estimatedSeconds, 3)
        XCTAssertEqual(try router(localTime: 3).select(permission: .allowUpload).destination, .local)
        XCTAssertEqual(try router(queue: 5).select(permission: .allowUpload).destination, .local)
        XCTAssertEqual(try router(uploadRate: 10).select(permission: .allowUpload).destination, .local)
    }

    func testNoSilentDowngradeNoMemoryOvercommit() throws {
        XCTAssertThrowsError(try router(budget: 50).select())
        XCTAssertEqual(try router(budget: 20).select(permission: .allowUpload).destination, .remote)
        for job in [
            router(budget: 19), router(budget: 50, serverBudget: 149),
            router(budget: 50, quality: .preview), router(budget: 50, quality: .linearRGB16),
            router(budget: 50, queue: -1), router(budget: 50, queue: .nan),
            router(budget: 50, uploadRate: 0), router(budget: 50, uploadRate: .infinity),
            router(localTime: .nan, uploadRate: .leastNonzeroMagnitude),
        ] {
            XCTAssertThrowsError(try job.select(permission: .allowUpload)) {
                XCTAssertEqual($0 as? Router.RoutingError, .noEligibleProcessor)
            }
        }
    }

    func testExecutionUsesExactlyTheAuthorizedProcessor() async throws {
        let value = try await router().execute(local: { 31 }, remote: { XCTFail("No upload permission"); return 0 })
        XCTAssertEqual(value, 31)
        let remoteValue = try await router().execute(
            permission: .allowUpload, local: { XCTFail("Unexpected local run"); return 0 }, remote: { 47 })
        XCTAssertEqual(remoteValue, 47)
        do {
            let _: Int = try await router().execute(
                permission: .allowUpload,
                local: { XCTFail("Unexpected retry"); return 0 },
                remote: { throw PhotographyError.invalidSamples })
            XCTFail("Remote failure should propagate")
        } catch PhotographyError.invalidSamples {}
        do {
            let _: Int = try await router(budget: 20).execute(
                local: { XCTFail("Over budget"); return 0 }, remote: { XCTFail("Forbidden upload"); return 0 })
            XCTFail("No eligible processor")
        } catch Router.RoutingError.noEligibleProcessor {}
    }
}
