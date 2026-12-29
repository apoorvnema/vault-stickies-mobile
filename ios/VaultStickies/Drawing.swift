import UIKit

/// A line drawn in one go.
struct Stroke: Equatable {
    var color: UInt32 // 0xRRGGBB
    var width: CGFloat
    var opacity: CGFloat
    var points: [CGPoint]

    /// How far a point is from the line.
    func distance(to p: CGPoint) -> CGFloat {
        var best = CGFloat.greatestFiniteMagnitude
        for (i, b) in points.enumerated() {
            let a = points[max(0, i - 1)]
            let dx = b.x - a.x, dy = b.y - a.y
            let len = dx * dx + dy * dy
            let t = len > 0 ? min(1, max(0, ((p.x - a.x) * dx + (p.y - a.y) * dy) / len)) : 0
            best = min(best, hypot(p.x - a.x - t * dx, p.y - a.y - t * dy))
        }
        return best
    }

    func draw() {
        guard let first = points.first else { return }
        let path = UIBezierPath()
        path.move(to: first)
        if points.count == 1 { path.addLine(to: first) } // a dot
        points.dropFirst().forEach { path.addLine(to: $0) }
        path.lineWidth = width
        path.lineCapStyle = .round
        path.lineJoinStyle = .round
        UIColor(red: CGFloat(color >> 16 & 0xFF) / 255, green: CGFloat(color >> 8 & 0xFF) / 255, blue: CGFloat(color & 0xFF) / 255, alpha: 1).setStroke()
        path.stroke(with: .normal, alpha: opacity)
    }
}

/// A drawing: an SVG file with one `<path>` per stroke on a white sheet, the
/// same as the desktop and Android apps', so any app can show it and ours can
/// change it again.
struct Drawing {
    var strokes: [Stroke]
    var box: CGRect

    private static let mark = "data-app=\"vault-stickies\""
    private static let boxRe = try! NSRegularExpression(pattern: #"viewBox="([^"]+)""#)
    private static let pathRe = try! NSRegularExpression(pattern: #"<path\s([^>]*)>"#)
    private static let attrRe = try! NSRegularExpression(pattern: #"([\w-]+)="([^"]*)""#)
    private static let numberRe = try! NSRegularExpression(pattern: #"-?\d+(?:\.\d+)?"#)

    private static func matches(_ re: NSRegularExpression, _ s: String) -> [[String]] {
        let ns = s as NSString
        return re.matches(in: s, range: NSRange(location: 0, length: ns.length)).map { m in
            (0..<m.numberOfRanges).map { m.range(at: $0).location == NSNotFound ? "" : ns.substring(with: m.range(at: $0)) }
        }
    }

    private static func numbers(_ s: String) -> [CGFloat] { matches(numberRe, s).compactMap { Double($0[0]).map { CGFloat($0) } } }

    /// Nil for an SVG the apps didn't draw.
    init?(svg: String) {
        guard svg.contains(Self.mark), let view = Self.matches(Self.boxRe, svg).first else { return nil }
        let b = Self.numbers(view[1])
        guard b.count == 4, b[2] > 0, b[3] > 0 else { return nil }
        box = CGRect(x: b[0], y: b[1], width: b[2], height: b[3])
        strokes = Self.matches(Self.pathRe, svg).compactMap { m in
            let a = Dictionary(Self.matches(Self.attrRe, m[1]).map { ($0[1], $0[2]) }, uniquingKeysWith: { x, _ in x })
            let n = Self.numbers(a["d"] ?? "")
            guard n.count >= 2 else { return nil }
            let hex = a["stroke"].flatMap { $0.count == 7 && $0.hasPrefix("#") ? UInt32($0.dropFirst(), radix: 16) : nil }
            return Stroke(color: hex ?? 0x202124,
                          width: CGFloat(Double(a["stroke-width"] ?? "") ?? 4),
                          opacity: CGFloat(Double(a["stroke-opacity"] ?? "") ?? 1),
                          points: stride(from: 0, to: n.count - 1, by: 2).map { CGPoint(x: n[$0], y: n[$0 + 1]) })
        }
    }

    private static func num(_ v: CGFloat) -> String {
        let t = Int((v * 10).rounded())
        return t % 10 == 0 ? "\(t / 10)" : "\(t < 0 ? "-" : "")\(abs(t) / 10).\(abs(t) % 10)"
    }

    /// The file for some strokes, cut to what is drawn; empty for none.
    static func svg(_ strokes: [Stroke]) -> String {
        var r = CGRect.null
        for s in strokes {
            for p in s.points { r = r.union(CGRect(origin: p, size: .zero).insetBy(dx: -s.width / 2 - 16, dy: -s.width / 2 - 16)) }
        }
        if r.isNull { return "" }
        // A dot shouldn't fill the note.
        r = r.insetBy(dx: -max(0, 200 - r.width) / 2, dy: -max(0, 120 - r.height) / 2)
        let (x, y, w, h) = (num(r.minX), num(r.minY), num(r.width), num(r.height))
        var out = "<svg xmlns=\"http://www.w3.org/2000/svg\" \(mark) viewBox=\"\(x) \(y) \(w) \(h)\" width=\"\(w)\" height=\"\(h)\">\n"
        out += "<rect x=\"\(x)\" y=\"\(y)\" width=\"\(w)\" height=\"\(h)\" fill=\"#ffffff\"/>\n"
        for s in strokes {
            let points = s.points.count > 1 ? s.points : [s.points[0], s.points[0]]
            let d = points.enumerated().map { "\($0 == 0 ? "M" : "L")\(num($1.x)) \(num($1.y))" }.joined()
            out += "<path d=\"\(d)\" fill=\"none\" stroke=\"#\(String(format: "%06x", s.color))\" stroke-width=\"\(num(s.width))\""
            if s.opacity < 1 { out += " stroke-opacity=\"\(num(s.opacity))\"" }
            out += " stroke-linecap=\"round\" stroke-linejoin=\"round\"/>\n"
        }
        return out + "</svg>\n"
    }

    /// The drawing as an image at most `side` pixels long.
    func image(side: CGFloat) -> UIImage {
        let k = min(side / max(box.width, box.height), 3)
        let size = CGSize(width: max(1, (box.width * k).rounded()), height: max(1, (box.height * k).rounded()))
        let f = UIGraphicsImageRendererFormat()
        f.scale = 1
        f.opaque = true
        return UIGraphicsImageRenderer(size: size, format: f).image { c in
            UIColor.white.setFill()
            c.fill(CGRect(origin: .zero, size: size))
            c.cgContext.scaleBy(x: k, y: k)
            c.cgContext.translateBy(x: -box.minX, y: -box.minY)
            strokes.forEach { $0.draw() }
        }
    }
}
