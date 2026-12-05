// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "LocationLab",
    platforms: [.iOS(.v17), .macOS(.v14)],
    products: [
        .library(name: "LocationContracts", targets: ["LocationContracts"]),
        .library(name: "ReplayCore", targets: ["ReplayCore"]),
        .library(name: "DrivingCore", targets: ["DrivingCore"]),
        .library(name: "DeviceRuntime", targets: ["DeviceRuntime"]),
        .library(name: "AppModel", targets: ["AppModel"]),
        .library(name: "HostRelay", targets: ["HostRelay"]),
        .executable(name: "locationlab-host", targets: ["HostValidation"])
    ],
    targets: [
        .target(name: "LocationContracts"),
        .target(name: "ReplayCore", dependencies: ["LocationContracts"]),
        .target(name: "DrivingCore", dependencies: ["LocationContracts"]),
        .target(name: "DeviceRuntime", dependencies: ["LocationContracts"]),
        .target(name: "AppModel", dependencies: ["LocationContracts", "HostRelay"]),
        .target(name: "HostRelay", dependencies: ["LocationContracts"]),
        .executableTarget(name: "HostValidation", dependencies: ["LocationContracts", "ReplayCore", "DrivingCore", "DeviceRuntime", "HostRelay"]),
        .testTarget(name: "LocationContractsTests", dependencies: ["LocationContracts"]),
        .testTarget(name: "ReplayCoreTests", dependencies: ["ReplayCore", "LocationContracts"]),
        .testTarget(name: "DrivingCoreTests", dependencies: ["DrivingCore", "LocationContracts"]),
        .testTarget(name: "DeviceRuntimeTests", dependencies: ["DeviceRuntime", "LocationContracts"]),
        .testTarget(name: "AppModelTests", dependencies: ["AppModel", "LocationContracts", "ReplayCore", "DrivingCore", "DeviceRuntime", "HostRelay"]),
        .testTarget(name: "HostRelayTests", dependencies: ["HostRelay", "LocationContracts", "DeviceRuntime"])
    ]
)
