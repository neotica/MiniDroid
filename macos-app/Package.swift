// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "MiniDroidMac",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .executable(name: "MiniDroidMac", targets: ["MiniDroidMac"])
    ],
    targets: [
        .binaryTarget(
            name: "MiniDroidCore",
            path: "Frameworks/MiniDroidCore.xcframework"
        ),
        .executableTarget(
            name: "MiniDroidMac",
            dependencies: ["MiniDroidCore"],
            path: "Sources/MiniDroidMac"
        )
    ]
)
