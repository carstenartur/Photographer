/// Chooses a processor for one job using measurements provided by the caller.
/// Refresh the estimates for the input size and the current network and queue.
/// This type never opens a connection. Only the supplied remote closure can
/// send image data, after the caller authorizes this particular job.
public struct ProcessingRouter: Sendable {
    public enum Operation: Hashable, Sendable {
        case decode, develop, focusStack, refocus, exposureFusion, portrait, astroStack
    }

    public enum Quality: Hashable, Sendable {
        case preview, sensorSamples, linearRGB16, sRGB16
    }

    /// A worker must support this exact pairing. Preview capability cannot
    /// authorize a lower-precision substitute for a full-resolution result.
    public struct Capability: Hashable, Sendable {
        public let operation: Operation
        public let quality: Quality

        public init(_ operation: Operation, _ quality: Quality) {
            self.operation = operation
            self.quality = quality
        }
    }

    public struct Estimate: Sendable {
        public let capabilities: Set<Capability>
        public let computeSeconds: Double
        public let workingBytes: Int

        public init(capabilities: Set<Capability>, computeSeconds: Double, workingBytes: Int) {
            self.capabilities = capabilities
            self.computeSeconds = computeSeconds
            self.workingBytes = workingBytes
        }

        fileprivate func supports(_ capability: Capability, budget: Int) -> Bool {
            capabilities.contains(capability) && computeSeconds.isFinite && computeSeconds >= 0
                && workingBytes >= 0 && workingBytes <= budget
        }
    }

    public struct RemoteEstimate: Sendable {
        public let server: Estimate
        public let serverBudgetBytes, deviceWorkingBytes: Int
        public let queueSeconds, roundTripSeconds: Double
        public let uploadBytes, downloadBytes: Int
        public let uploadBytesPerSecond, downloadBytesPerSecond: Double

        /// Include client-side transfer buffers and the returned image in
        /// deviceWorkingBytes, even when the server does the computation.
        public init(
            server: Estimate, serverBudgetBytes: Int, deviceWorkingBytes: Int,
            queueSeconds: Double, roundTripSeconds: Double,
            uploadBytes: Int, uploadBytesPerSecond: Double,
            downloadBytes: Int, downloadBytesPerSecond: Double
        ) {
            self.server = server
            self.serverBudgetBytes = serverBudgetBytes
            self.deviceWorkingBytes = deviceWorkingBytes
            self.queueSeconds = queueSeconds
            self.roundTripSeconds = roundTripSeconds
            self.uploadBytes = uploadBytes
            self.uploadBytesPerSecond = uploadBytesPerSecond
            self.downloadBytes = downloadBytes
            self.downloadBytesPerSecond = downloadBytesPerSecond
        }

        fileprivate func duration(for required: Capability, deviceBudget: Int) -> Double? {
            guard server.supports(required, budget: serverBudgetBytes),
                  deviceWorkingBytes >= 0, deviceWorkingBytes <= deviceBudget,
                  queueSeconds >= 0, roundTripSeconds >= 0,
                  uploadBytes >= 0, downloadBytes >= 0,
                  uploadBytesPerSecond.isFinite, uploadBytesPerSecond > 0,
                  downloadBytesPerSecond.isFinite, downloadBytesPerSecond > 0
            else { return nil }
            let transfer = Double(uploadBytes) / uploadBytesPerSecond + Double(downloadBytes) / downloadBytesPerSecond
            let total = server.computeSeconds + queueSeconds + roundTripSeconds + transfer
            return total.isFinite ? total : nil
        }
    }

    public enum Permission: Sendable { case localOnly, allowUpload }
    public enum Destination: Sendable { case local, remote }
    public enum RoutingError: Error, Equatable { case noEligibleProcessor }

    public struct Decision: Equatable, Sendable {
        public let destination: Destination
        public let estimatedSeconds: Double
    }

    private let required: Capability
    private let deviceBudgetBytes: Int
    private let local: Estimate?
    private let remote: RemoteEstimate?

    public init(
        required: Capability, deviceBudgetBytes: Int, local: Estimate?, remote: RemoteEstimate? = nil
    ) {
        self.required = required
        self.deviceBudgetBytes = deviceBudgetBytes
        self.local = local
        self.remote = remote
    }

    /// An invalid measurement disqualifies that route. Equal times favor local work.
    public func select(permission: Permission = .localOnly) throws -> Decision {
        var choice: Decision?
        if let local, local.supports(required, budget: deviceBudgetBytes) {
            choice = Decision(destination: .local, estimatedSeconds: local.computeSeconds)
        }
        if permission == .allowUpload,
           let duration = remote?.duration(for: required, deviceBudget: deviceBudgetBytes),
           duration < (choice?.estimatedSeconds ?? .infinity) {
            choice = Decision(destination: .remote, estimatedSeconds: duration)
        }
        guard let choice else { throw RoutingError.noEligibleProcessor }
        return choice
    }

    /// Run one operation. Cancellation and processor errors propagate without
    /// retrying locally or sending data to another processor.
    public func execute<Output: Sendable>(
        permission: Permission = .localOnly,
        local: @Sendable () async throws -> Output,
        remote: @Sendable () async throws -> Output
    ) async throws -> Output {
        try Task.checkCancellation()
        switch try select(permission: permission).destination {
        case .local: return try await local()
        case .remote: return try await remote()
        }
    }
}
