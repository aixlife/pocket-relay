// swift-tools-version: 6.2
import PackageDescription
let package = Package(name: "PocketRead", platforms: [.macOS(.v15)], targets: [
    .target(name: "OsmoticCore"),
    .executableTarget(name: "PocketRead", dependencies: ["OsmoticCore"]),
    .testTarget(name: "ReaderTests", dependencies: ["OsmoticCore"])
])
