#if canImport(Metal)
import Foundation
import Metal
#endif

/// Reusable Metal pipelines for development and focus fusion. Pass the same
/// instance to Development and FocusStack. The CPU path remains the default.
/// Calls wait for bounded strips of work and should run off the main thread.
/// Only immutable pipelines and a thread-safe queue are shared between calls.
public final class MetalProcessor: @unchecked Sendable {
    #if canImport(Metal)
    private let device: any MTLDevice
    private let queue: any MTLCommandQueue
    let develop, detail, horizontal, merge: any MTLComputePipelineState

    public init() throws {
        guard let device = MTLCreateSystemDefaultDevice(), let queue = device.makeCommandQueue() else {
            throw PhotographyError.unsupported("No Metal command queue")
        }
        let library = try device.makeLibrary(source: Self.shaders, options: nil)
        func pipeline(_ name: String) throws -> any MTLComputePipelineState {
            guard let function = library.makeFunction(name: name) else {
                throw PhotographyError.unsupported("Missing Metal kernel " + name)
            }
            return try device.makeComputePipelineState(function: function)
        }
        self.device = device
        self.queue = queue
        develop = try pipeline("developRGB")
        detail = try pipeline("focusDetail")
        horizontal = try pipeline("focusHorizontal")
        merge = try pipeline("focusMerge")
    }

    func buffer(_ bytes: Int) throws -> any MTLBuffer {
        guard bytes > 0, bytes <= device.maxBufferLength,
            let result = device.makeBuffer(length: bytes, options: .storageModeShared)
        else { throw PhotographyError.unsupported("Metal strip exceeds available memory") }
        return result
    }

    /// Keep a single strip in flight. Separate serial encoders give Metal
    /// tracked buffer dependencies between the focus passes.
    func submit(_ body: (any MTLCommandBuffer) throws -> Void) throws {
        try Task.checkCancellation()
        try autoreleasepool {
            guard let command = queue.makeCommandBuffer() else {
                throw PhotographyError.unsupported("Metal command buffer unavailable")
            }
            try body(command)
            command.commit()
            command.waitUntilCompleted()
            try Task.checkCancellation()
            if let error = command.error { throw error }
            guard command.status == .completed else {
                throw PhotographyError.unsupported("Metal processing did not complete")
            }
        }
    }

    func encode(
        _ pipeline: any MTLComputePipelineState, on command: any MTLCommandBuffer,
        width: Int, height: Int, buffers: [any MTLBuffer], shape: [SIMD4<UInt32>],
        color: [SIMD4<Float>] = []
    ) throws {
        guard let encoder = command.makeComputeCommandEncoder() else {
            throw PhotographyError.unsupported("Metal encoder unavailable")
        }
        encoder.setComputePipelineState(pipeline)
        for (i, buffer) in buffers.enumerated() {
            encoder.setBuffer(buffer, offset: 0, index: i)
        }
        shape.withUnsafeBytes { bytes in
            encoder.setBytes(bytes.baseAddress!, length: bytes.count, index: buffers.count)
        }
        if !color.isEmpty {
            color.withUnsafeBytes { bytes in
                encoder.setBytes(bytes.baseAddress!, length: bytes.count, index: buffers.count + 1)
            }
        }
        let w = min(pipeline.threadExecutionWidth, device.maxThreadsPerThreadgroup.width)
        let h = min(8, device.maxThreadsPerThreadgroup.height, pipeline.maxTotalThreadsPerThreadgroup / w)
        let groups = MTLSize(width: (width + w - 1) / w, height: (height + h - 1) / h, depth: 1)
        encoder.dispatchThreadgroups(groups, threadsPerThreadgroup: MTLSize(width: w, height: h, depth: 1))
        encoder.endEncoding()
    }
    #else
    public init() throws {
        throw PhotographyError.unsupported("Metal is unavailable on this platform")
    }
    #endif
}
