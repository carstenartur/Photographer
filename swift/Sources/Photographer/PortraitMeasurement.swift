import Foundation

extension PortraitPlanner {
    /// Five caller-supplied pixel coordinates. Left and right refer to the
    /// photograph as displayed. The origin is at the top left.
    public struct Landmarks: Sendable {
        public let leftEye, rightEye, nose, mouthLeft, mouthRight: SIMD2<Double>

        public init(
            leftEye: SIMD2<Double>, rightEye: SIMD2<Double>, nose: SIMD2<Double>,
            mouthLeft: SIMD2<Double>, mouthRight: SIMD2<Double>
        ) {
            self.leftEye = leftEye
            self.rightEye = rightEye
            self.nose = nose
            self.mouthLeft = mouthLeft
            self.mouthRight = mouthRight
        }
    }

    /// PortraitExposure measurements on nine feature windows. Evaluate
    /// clipping before EV correction and detail on the normalized proxy.
    public static func measure(_ image: RGB16Image, evOffset: Double, landmarks face: Landmarks) throws -> Probe {
        let eyes = face.rightEye - face.leftEye
        let span = hypot(eyes.x, eyes.y)
        let center = (face.leftEye + face.rightEye) * 0.5
        for p in [face.leftEye, face.rightEye, face.nose, face.mouthLeft, face.mouthRight] {
            guard p.x >= 0, p.y >= 0, p.x < Double(image.width), p.y < Double(image.height)
            else { throw PhotographyError.invalidSamples }
        }
        let down = face.nose.y - center.y
        guard span >= 32, eyes.x > 0.9 * span, abs(center.x - face.nose.x) < 0.36 * span,
              down > 0.15 * span, down < 1.1 * span, face.mouthRight.x - face.mouthLeft.x > 0.32 * span,
              min(face.mouthLeft.y, face.mouthRight.y) > face.nose.y
        else { throw PhotographyError.invalidSamples }

        func relative(_ dx: Double, _ dy: Double) -> SIMD2<Double> {
            center + dx * eyes + dy * SIMD2(-eyes.y, eyes.x)
        }
        let points: [(Area, SIMD2<Double>)] = [
            (.nose, face.nose), (.leftEye, face.leftEye), (.rightEye, face.rightEye),
            (.mouth, (face.mouthLeft + face.mouthRight) * 0.5), (.leftEar, relative(-1.22, 0.32)),
            (.rightEar, relative(1.22, 0.32)), (.hair, relative(0, -1.05)),
            (.chin, relative(0, 1.4)), (.neck, relative(0, 1.97)),
        ]
        let radius = min(48, max(6, Int((0.16 * span).rounded())))
        let side = 2 * radius + 1
        let curve = try ExposureCurve(evOffset)
        var histogram = [Int](repeating: 0, count: 256)
        var patch = [Int](repeating: 0, count: side * side)
        var areas = [Area: Reading]()
        let rgb = image.samples
        for (area, point) in points {
            let x = Int(point.x.rounded()), y = Int(point.y.rounded())
            guard x >= radius, y >= radius, x < image.width - radius, y < image.height - radius else { continue }
            var dark = 0, clipped = 0
            for j in 0..<side {
                for i in 0..<side {
                    let k = ((y + j - radius) * image.width + (x + i - radius)) * 3
                    let peak = ExposureCurve.peak(rgb, k)
                    let raw = (peak + 128) / 257
                    if raw < 20 { dark += 1 }
                    if raw >= 250 { clipped += 1 }
                    let r = (Int(curve.normalized(rgb[k], peak: peak)) + 128) / 257
                    let g = (Int(curve.normalized(rgb[k + 1], peak: peak)) + 128) / 257
                    let b = (Int(curve.normalized(rgb[k + 2], peak: peak)) + 128) / 257
                    let grey = (54 * r + 183 * g + 19 * b + 128) >> 8
                    histogram[grey] += 1
                    patch[j * side + i] = grey
                }
            }
            // PortraitFocusStack.detail subtracts an estimate of independent
            // pixel noise from the two-pixel gradient energy.
            var energy = 0.0, noise = 0.0
            for j in 1..<(side - 1) {
                for i in 1..<(side - 1) {
                    let k = j * side + i
                    let dx = patch[k + 1] - patch[k - 1]
                    let dy = patch[k + side] - patch[k - side]
                    let checker = patch[k] + patch[k + side + 1] - patch[k + 1] - patch[k + side]
                    energy += Double(min(22500, dx * dx + dy * dy))
                    noise += Double(checker * checker)
                }
            }
            let n = Double(patch.count)
            let detail = sqrt(max(0, (energy - 1.2 * noise) / Double((side - 2) * (side - 2))))
            areas[area] = Reading(detail: detail, shadows: Double(dark) <= 0.05 * n, highlights: Double(clipped) <= 0.02 * n)
        }
        var seen = 0, level = 0
        for i in histogram.indices {
            seen += histogram[i]
            level = i
            if seen * 2 >= areas.count * patch.count { break }
        }
        return Probe(areas: areas, eyeSpan: span, centerX: center.x, centerY: center.y, level: Double(level))
    }
}
