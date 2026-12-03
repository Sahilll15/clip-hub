// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "ClipHubMac",
    platforms: [.macOS(.v13)],
    targets: [
        .executableTarget(name: "ClipHubMac", path: "Sources/ClipHubMac")
    ]
)
