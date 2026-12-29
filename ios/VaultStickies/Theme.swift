import SwiftUI

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255, opacity: alpha)
    }

    /// A color that follows the light or dark theme.
    init(light: UInt32, dark: UInt32, alpha: Double = 1) {
        self.init(uiColor: UIColor { UIColor(Color(hex: $0.userInterfaceStyle == .dark ? dark : light, alpha: alpha)) })
    }
}

/// Note colors, the same as the desktop app's `common.css` and Android's
/// `Theme.kt`. In the dark theme the paper is a muted tint with light text; the
/// swatches keep their bright colors.
struct Paper {
    let paper: Color, bar: Color, swatch: Color, ink: Color, faint: Color

    private init(_ paper: UInt32, _ bar: UInt32, dark: UInt32, darkBar: UInt32, swatch: UInt32, ink: UInt32 = 0x202124) {
        self.paper = Color(light: paper, dark: dark)
        self.bar = Color(light: bar, dark: darkBar)
        self.swatch = Color(hex: swatch)
        self.ink = Color(light: ink, dark: 0xEDECE8)
        faint = Color(light: ink, dark: 0xEDECE8, alpha: 0.6)
    }

    static let all: [String: Paper] = [
        "yellow": Paper(0xFFF6C4, 0xFFEB8A, dark: 0x5C5426, darkBar: 0x494319, swatch: 0xFFE66E),
        "green": Paper(0xE2F7D4, 0xC4ECAC, dark: 0x33502A, darkBar: 0x273F1F, swatch: 0xA8E08A),
        "pink": Paper(0xFFE1EC, 0xFFC3D8, dark: 0x67384C, darkBar: 0x522A3B, swatch: 0xFF9FC1),
        "purple": Paper(0xECE3FF, 0xD8C7FF, dark: 0x4A3A66, darkBar: 0x3A2C53, swatch: 0xBFA5FF),
        "blue": Paper(0xDDEFFF, 0xBDDFFF, dark: 0x2B4A62, darkBar: 0x203A4E, swatch: 0x94CBFF),
        "gray": Paper(0xF1F0EC, 0xDFDDD6, dark: 0x3D3C39, darkBar: 0x31302D, swatch: 0xC8C5BC),
        "charcoal": Paper(0x3A3936, 0x2C2B29, dark: 0x1C1B1A, darkBar: 0x131211, swatch: 0x4A4946, ink: 0xEDECE8),
    ]

    static func of(_ color: String) -> Paper { all[color] ?? all["yellow"]! }
}

enum Theme {
    static let background = Color(light: 0xFBFAF6, dark: 0x262624)
    static let accent = Color(light: 0x8A6D00, dark: 0xE8C84A)
    static let link = Color(light: 0x1A5FB4, dark: 0x9CCBFF)
    static let wikiLink = Color(light: 0x5B3FB0, dark: 0xCDBBFF)
}

/// Light, dark, or the iPhone's own theme; picked in Settings, kept on this device.
enum AppTheme: String, CaseIterable {
    case system, light, dark

    static let key = "theme"

    /// Applies the saved choice to every window, sheets included.
    @MainActor static func apply() {
        let t = AppTheme(rawValue: UserDefaults.standard.string(forKey: key) ?? "") ?? .system
        let style: UIUserInterfaceStyle = t == .light ? .light : t == .dark ? .dark : .unspecified
        for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
            for w in scene.windows { w.overrideUserInterfaceStyle = style }
        }
    }
}

/// A row of color dots to pick a note's color.
struct PaperPicker: View {
    let selected: String
    let pick: (String) -> Void

    var body: some View {
        HStack(spacing: 10) {
            ForEach(NoteFormat.colors, id: \.self) { c in
                Circle()
                    .fill(Paper.of(c).swatch)
                    .frame(width: 28, height: 28)
                    .overlay(Circle().stroke(Color.primary.opacity(c == selected ? 0.7 : 0.15), lineWidth: c == selected ? 2 : 1))
                    .onTapGesture { pick(c) }
                    .accessibilityLabel(c)
                    .accessibilityAddTraits(c == selected ? .isSelected : [])
            }
        }
    }
}
