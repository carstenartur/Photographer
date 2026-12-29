#if canImport(Metal)
import Metal

/// Optional synchronous implementation of FocusAnalysis.sharpness for live-view
/// RGB16 frames. Reuse an instance off the UI thread. A nil initializer means the
/// GPU or shader pipeline is unavailable. The caller chooses any CPU fallback.
public final class MetalSharpness {
    private static let lanes = 256
    private let device: any MTLDevice
    private let queue: any MTLCommandQueue
    private let pipeline: any MTLComputePipelineState

    public init?() {
        guard let device = MTLCreateSystemDefaultDevice(),
              let queue = device.makeCommandQueue(),
              let library = try? device.makeLibrary(source: Self.source, options: nil),
              let kernel = library.makeFunction(name: "photographerSharpness"),
              let pipeline = try? device.makeComputePipelineState(function: kernel),
              Self.lanes <= pipeline.maxTotalThreadsPerThreadgroup,
              Self.lanes <= device.maxThreadsPerThreadgroup.width
        else { return nil }
        self.device = device
        self.queue = queue
        self.pipeline = pipeline
    }

    /// The input is limited to 4096 pixels per side and 4096 × 2160 pixels total.
    /// GPU partial sums use Float, so compare scores with an absolute tolerance.
    public func sharpness(_ image: RGB16Image) throws -> Double {
        try Task.checkCancellation()
        let w = image.width, h = image.height
        guard w <= 4096, h <= 4096, w * h <= 4096 * 2160 else {
            throw PhotographyError.unsupported("Metal sharpness requires a live-view sized frame")
        }
        guard w >= 3, h >= 3 else { return 0 }
        let count = (w - 2) * (h - 2)
        let groups = (count + Self.lanes - 1) / Self.lanes
        let resultBytes = groups * MemoryLayout<Float>.stride
        let input = image.samples.withUnsafeBytes { bytes -> (any MTLBuffer)? in
            guard let start = bytes.baseAddress, bytes.count <= device.maxBufferLength else { return nil }
            return device.makeBuffer(bytes: start, length: bytes.count, options: .storageModeShared)
        }
        guard let input, resultBytes <= device.maxBufferLength,
              let partials = device.makeBuffer(length: resultBytes, options: .storageModeShared),
              let command = queue.makeCommandBuffer(),
              let encoder = command.makeComputeCommandEncoder()
        else { throw PhotographyError.unsupported("Metal could not allocate live-view resources") }

        var shape = SIMD2<UInt32>(UInt32(w), UInt32(count))
        encoder.setComputePipelineState(pipeline)
        encoder.setBuffer(input, offset: 0, index: 0)
        encoder.setBuffer(partials, offset: 0, index: 1)
        encoder.setBytes(&shape, length: MemoryLayout<SIMD2<UInt32>>.stride, index: 2)
        encoder.dispatchThreadgroups(
            MTLSize(width: groups, height: 1, depth: 1),
            threadsPerThreadgroup: MTLSize(width: Self.lanes, height: 1, depth: 1))
        encoder.endEncoding()
        command.commit()
        command.waitUntilCompleted()
        try Task.checkCancellation()
        guard command.status == .completed else {
            if let error = command.error { throw error }
            throw PhotographyError.unsupported("Metal sharpness did not complete")
        }

        let values = partials.contents().bindMemory(to: Float.self, capacity: groups)
        var energy = 0.0
        for group in 0..<groups { energy += Double(values[group]) }
        guard energy.isFinite, energy >= 0 else { throw PhotographyError.invalidSamples }
        let scale = 256.0 * 257.0
        return min(1.0, energy / (scale * scale) / Double(count) / 16_256.25)
    }

    // Compute the integer Laplacian before conversion to Float. Even the maximum
    // contrast fits in a signed 32-bit accumulator. Extra lanes must participate
    // in the barriers but contribute zero to the last group.
    private static var source: String {
        """
        #include <metal_stdlib>
        using namespace metal;

        inline int photographerLuma(device const ushort *samples, uint site) {
            uint p = 3u * site;
            return 54 * int(samples[p]) + 183 * int(samples[p + 1u]) + 19 * int(samples[p + 2u]);
        }

        kernel void photographerSharpness(
            device const ushort *samples [[buffer(0)]],
            device float *partials [[buffer(1)]],
            constant uint2 &shape [[buffer(2)]],
            uint i [[thread_position_in_grid]],
            uint lane [[thread_index_in_threadgroup]],
            uint group [[threadgroup_position_in_grid]])
        {
            threadgroup float energies[\(lanes)];
            float laplacian = 0.0f;
            if (i < shape.y) {
                uint width = shape.x;
                uint row = i / (width - 2u);
                uint site = i + 2u * row + width + 1u;
                laplacian = float(photographerLuma(samples, site - width)
                                + photographerLuma(samples, site + width)
                                + photographerLuma(samples, site - 1u)
                                + photographerLuma(samples, site + 1u)
                                - 4 * photographerLuma(samples, site));
            }
            energies[lane] = laplacian * laplacian;
            for (uint step = \(lanes / 2)u; step != 0u; step >>= 1u) {
                threadgroup_barrier(mem_flags::mem_threadgroup);
                if (lane < step) energies[lane] += energies[lane + step];
            }
            if (lane == 0u) partials[group] = energies[0];
        }
        """
    }
}
#endif
