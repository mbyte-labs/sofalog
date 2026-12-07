// Builds the Play listing's tablet screenshots: each raw capture in screenshots/tablet/raw (the Pixel Tablet
// emulator's own 2560x1600, landscape) is placed in a drawn tablet frame on the brand gradient, under a two-line
// caption. The look matches frame-screenshots.swift (the phone set).
// Output: screenshots/tablet/NN-name.png, 2560x1440 (16:9, accepted for both the 7" and the 10" slots), opaque
// (Play refuses an alpha channel).
//
//   swift androidApp/store/frame-tablet-screenshots.swift
import AppKit

let shots: [(file: String, title: String, sub: String)] = [
    ("01-up-next", "Know what's next", "The next episode of every show you follow"),
    ("02-show-details", "Every show, in detail", "Seasons, cast, trailers and where to watch"),
    ("03-stats", "See your numbers", "Hours, streaks and favourites, year by year"),
    ("04-lists", "Keep your lists", "Watchlist, favorites and dropped shows"),
    ("05-discover", "Find something new", "Trending and popular, filtered your way"),
    ("06-watchlist", "Save it for later", "One watchlist for movies and shows"),
    ("07-movie-details", "Log every movie", "Dates, rewatches and ratings from 1 to 10"),
]

let W: CGFloat = 2560, H: CGFloat = 1440
let screenW: CGFloat = 1600, bezel: CGFloat = 30
let screenH = (screenW * 1600 / 2560).rounded()  // the tablet's own 16:10, not the canvas ratio
let bodyW = screenW + bezel * 2, bodyH = screenH + bezel * 2
let bodyX = ((W - bodyW) / 2).rounded(), bodyY: CGFloat = 300
let bodyRadius: CGFloat = 64, screenRadius: CGFloat = 36

func color(_ hex: UInt32, _ alpha: CGFloat = 1) -> CGColor {
    CGColor(
        red: CGFloat((hex >> 16) & 0xff) / 255, green: CGFloat((hex >> 8) & 0xff) / 255,
        blue: CGFloat(hex & 0xff) / 255, alpha: alpha)
}

func centred(_ text: String, font: NSFont, color: NSColor, top: CGFloat, kern: CGFloat = 0) {
    let style = NSMutableParagraphStyle()
    style.alignment = .center
    let attrs: [NSAttributedString.Key: Any] = [
        .font: font, .foregroundColor: color, .paragraphStyle: style, .kern: kern,
    ]
    let str = NSAttributedString(string: text, attributes: attrs)
    let height = str.boundingRect(with: NSSize(width: W - 192, height: 400), options: [.usesLineFragmentOrigin]).height
    str.draw(with: NSRect(x: 96, y: top, width: W - 192, height: height), options: [.usesLineFragmentOrigin])
}

let dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("screenshots/tablet")
let space = CGColorSpace(name: CGColorSpace.sRGB)!

for shot in shots {
    let rawURL = dir.appendingPathComponent("raw/\(shot.file).png")
    guard let src = CGImageSourceCreateWithURL(rawURL as CFURL, nil),
        let raw = CGImageSourceCreateImageAtIndex(src, 0, nil)
    else { fatalError("cannot read \(rawURL.path)") }

    let ctx = CGContext(
        data: nil, width: Int(W), height: Int(H), bitsPerComponent: 8, bytesPerRow: 0, space: space,
        bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    // Top-left origin from here on, like the layout numbers above.
    ctx.translateBy(x: 0, y: H)
    ctx.scaleBy(x: 1, y: -1)

    // Background: the logo tile's gradient, with a soft light behind the tablet.
    let bg = CGGradient(colorsSpace: space, colors: [color(0x2563eb), color(0x1e3a8a)] as CFArray, locations: [0, 1])!
    ctx.drawLinearGradient(bg, start: .zero, end: CGPoint(x: 0, y: H), options: [])
    let glow = CGGradient(colorsSpace: space, colors: [color(0xffffff, 0.16), color(0xffffff, 0)] as CFArray, locations: [0, 1])!
    ctx.drawRadialGradient(
        glow, startCenter: CGPoint(x: W / 2, y: 820), startRadius: 0, endCenter: CGPoint(x: W / 2, y: 820),
        endRadius: 1200, options: [])

    // Caption.
    NSGraphicsContext.current = NSGraphicsContext(cgContext: ctx, flipped: true)
    centred(shot.title, font: .systemFont(ofSize: 100, weight: .bold), color: .white, top: 60, kern: -1.5)
    centred(
        shot.sub, font: .systemFont(ofSize: 48, weight: .medium),
        color: NSColor(cgColor: color(0xdbeafe))!, top: 196)

    // Tablet: top buttons, body with a drop shadow, a thin rim, then the screen.
    let body = CGRect(x: bodyX, y: bodyY, width: bodyW, height: bodyH)
    ctx.setFillColor(color(0x1b1d24))
    for button in [CGRect(x: body.minX + 140, y: bodyY - 5, width: 150, height: 8),
        CGRect(x: body.maxX - 290, y: bodyY - 5, width: 110, height: 8)]
    {
        ctx.addPath(CGPath(roundedRect: button, cornerWidth: 3, cornerHeight: 3, transform: nil))
        ctx.fillPath()
    }
    let bodyPath = CGPath(roundedRect: body, cornerWidth: bodyRadius, cornerHeight: bodyRadius, transform: nil)
    ctx.saveGState()
    ctx.setShadow(offset: CGSize(width: 0, height: -36), blur: 90, color: color(0x020617, 0.55))
    ctx.setFillColor(color(0x0b0c10))
    ctx.addPath(bodyPath)
    ctx.fillPath()
    ctx.restoreGState()
    ctx.setStrokeColor(color(0x3a3f4b))
    ctx.setLineWidth(3)
    ctx.addPath(CGPath(roundedRect: body.insetBy(dx: 1.5, dy: 1.5), cornerWidth: bodyRadius - 1.5, cornerHeight: bodyRadius - 1.5, transform: nil))
    ctx.strokePath()

    let screen = body.insetBy(dx: bezel, dy: bezel)
    ctx.saveGState()
    ctx.addPath(CGPath(roundedRect: screen, cornerWidth: screenRadius, cornerHeight: screenRadius, transform: nil))
    ctx.clip()
    // An image draws bottom-up in a flipped context: flip back around the screen's own box.
    ctx.translateBy(x: screen.minX, y: screen.maxY)
    ctx.scaleBy(x: 1, y: -1)
    ctx.interpolationQuality = .high
    ctx.draw(raw, in: CGRect(x: 0, y: 0, width: screen.width, height: screen.height))
    ctx.restoreGState()

    // Front camera, in the bezel above the screen (landscape).
    ctx.setFillColor(color(0x05060a))
    ctx.fillEllipse(in: CGRect(x: W / 2 - 8, y: body.minY + bezel / 2 - 8, width: 16, height: 16))

    let outURL = dir.appendingPathComponent("\(shot.file).png")
    let dest = CGImageDestinationCreateWithURL(outURL as CFURL, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
    guard CGImageDestinationFinalize(dest) else { fatalError("cannot write \(outURL.path)") }
    print("wrote \(outURL.lastPathComponent)")
}
