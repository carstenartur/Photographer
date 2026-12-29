// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "Photographer",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "Photographer", targets: ["Photographer"])],
    targets: [
        .target(name: "Photographer", path: "swift/Sources/Photographer"),
        .testTarget(
            name: "PhotographerTests", dependencies: ["Photographer"], path: "swift/Tests/PhotographerTests")
    ]
)
