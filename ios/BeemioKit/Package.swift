// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "BeemioKit",
    defaultLocalization: "en",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "BeemioKit", targets: ["BeemioKit"])
    ],
    dependencies: [
        .package(path: "../../../apple-shared"),
        .package(path: "../../../apple-shared/Vendor/StadeCoreSDK")
    ],
    targets: [
        .target(
            name: "BeemioKit",
            dependencies: [
                .product(name: "StadeCrypto", package: "apple-shared"),
                .product(name: "StadeStorage", package: "apple-shared"),
                .product(name: "StadeSecurity", package: "apple-shared"),
                .product(name: "StadeUI", package: "apple-shared"),
                .product(name: "StadeCore", package: "StadeCoreSDK")
            ],
            resources: [
                .process("Resources/en.lproj"),
                .process("Resources/tr.lproj"),
                .copy("Resources/Licenses")
            ]
        ),
        .testTarget(
            name: "BeemioKitTests",
            dependencies: ["BeemioKit"],
            resources: [.copy("Golden")]
        )
    ]
)
