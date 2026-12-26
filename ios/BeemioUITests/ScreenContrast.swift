import CoreGraphics
import XCTest

struct ScreenContrast {
    private let pixels: [UInt8]
    private let width: Int
    private let height: Int
    private let scale: CGFloat

    @MainActor
    init(_ app: XCUIApplication) throws {
        let image = try XCTUnwrap(app.screenshot().image.cgImage)
        width = image.width
        height = image.height
        scale = CGFloat(image.width) / app.frame.width
        var buffer = [UInt8](repeating: 0, count: width * height * 4)
        let context = CGContext(
            data: &buffer, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
            space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        )
        context?.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        pixels = buffer
    }

    func ratio(in frame: CGRect) -> Double {
        let area = CGRect(
            x: frame.minX * scale, y: frame.minY * scale, width: frame.width * scale, height: frame.height * scale
        ).integral.intersection(CGRect(x: 0, y: 0, width: width, height: height))
        guard !area.isEmpty else { return 1 }
        var counts = [Int: Int]()
        for y in Int(area.minY)..<Int(area.maxY) {
            for x in Int(area.minX)..<Int(area.maxX) { counts[brightness(x, y), default: 0] += 1 }
        }
        guard let background = counts.max(by: { $0.value < $1.value })?.key else { return 1 }
        let visible = max(4, Int(area.width * area.height / 1000))
        func strongest(_ levels: [Int]) -> Int {
            var seen = 0
            for level in levels {
                seen += counts[level] ?? 0
                if seen >= visible { return level }
            }
            return background
        }
        let darkest = strongest(Array(0..<background))
        let lightest = strongest(Array((background + 1..<1001).reversed()))
        return max(Self.ratio(background, darkest), Self.ratio(background, lightest))
    }

    private func brightness(_ x: Int, _ y: Int) -> Int {
        let start = (y * width + x) * 4
        let channels = pixels[start..<start + 3].map { value -> Double in
            let part = Double(value) / 255
            return part <= 0.03928 ? part / 12.92 : pow((part + 0.055) / 1.055, 2.4)
        }
        return Int((0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]) * 1000)
    }

    private static func ratio(_ first: Int, _ second: Int) -> Double {
        (Double(max(first, second)) / 1000 + 0.05) / (Double(min(first, second)) / 1000 + 0.05)
    }
}
