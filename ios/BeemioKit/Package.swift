// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "BeemioKit",
    defaultLocalization: "en",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "BeemioKit", targets: ["BeemioKit"]),
        .library(name: "BeemioTesting", targets: ["BeemioTesting"])
    ],
    dependencies: [
        .package(name: "apple-shared", path: "../../../apple-shared-tor"),
        .package(path: "../../../apple-shared-tor/Vendor/StadeCoreSDK")
    ],
    targets: [
        .target(
            name: "BeemioKit",
            dependencies: [
                .product(name: "StadeCrypto", package: "apple-shared"),
                .product(name: "StadeStorage", package: "apple-shared"),
                .product(name: "StadeSecurity", package: "apple-shared"),
                .product(name: "StadeUI", package: "apple-shared"),
                .product(name: "StadeTor", package: "apple-shared"),
                .product(name: "StadeCore", package: "StadeCoreSDK")
            ],
            resources: [
                .process("Resources/en.lproj"),
                .process("Resources/tr.lproj"),
                .copy("Resources/Licenses")
            ]
        ),
        .target(
            name: "BeemioTesting",
            dependencies: ["BeemioKit", .product(name: "StadeCrypto", package: "apple-shared")],
            path: "Tests/BeemioTesting"
        ),
        .testTarget(
            name: "BeemioKitTests",
            dependencies: ["BeemioKit", "BeemioTesting"],
            resources: [.copy("Golden")]
        )
    ]
)
