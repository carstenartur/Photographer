// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "Photographer",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [.library(name: "Photographer", targets: ["Photographer"])],
    targets: [
        .target(name: "CPhotographerSIMD", path: "swift/Sources/CPhotographerSIMD"),
        .target(name: "Photographer", dependencies: ["CPhotographerSIMD"], path: "swift/Sources/Photographer"),
        .testTarget(
            name: "PhotographerTests", dependencies: ["Photographer", "CPhotographerSIMD"], path: "swift/Tests/PhotographerTests")
    ]
)
