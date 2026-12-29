import SwiftUI
import UIKit

/// The strokes on the drawing board, with undo and redo.
final class DrawBoard: ObservableObject {
    @Published private(set) var strokes: [Stroke]
    @Published private var past: [[Stroke]] = []
    @Published private var future: [[Stroke]] = []

    init(_ start: [Stroke]) { strokes = start }

    var canUndo: Bool { !past.isEmpty }
    var canRedo: Bool { !future.isEmpty }

    func change(_ next: [Stroke]) {
        past.append(strokes)
        future = []
        strokes = next
    }

    func undo() {
        guard let to = past.popLast() else { return }
        future.append(strokes)
        strokes = to
    }

    func redo() {
        guard let to = future.popLast() else { return }
        past.append(strokes)
        strokes = to
    }

    /// Removes the strokes at a point. One drag of the eraser (`continued`) is one step to undo. Returns whether any were.
    func erase(at p: CGPoint, slack: CGFloat, continued: Bool) -> Bool {
        let left = strokes.filter { $0.distance(to: p) > $0.width / 2 + slack }
        guard left.count < strokes.count else { return false }
        if continued { strokes = left } else { change(left) }
        return true
    }

    /// What to save: the file, empty for an empty board, or nil when nothing changed.
    var result: String? { canUndo ? Drawing.svg(strokes) : nil }
}

/// The same colors and sizes as the other apps' drawing boards.
enum Pen: CaseIterable {
    case pen, marker, eraser

    static let inks: [UInt32] = [0x202124, 0x5F6368, 0xD93025, 0xF29900, 0x188038, 0x1A73E8, 0x9334E6, 0xA0522D]

    var label: String { self == .pen ? "Pen" : self == .marker ? "Highlighter" : "Eraser" }
    var symbol: String { self == .pen ? "pencil.tip" : self == .marker ? "highlighter" : "eraser" }
    var widths: [CGFloat] { self == .marker ? [14, 20, 28] : [2, 4, 8] }
    var opacity: CGFloat { self == .marker ? 0.4 : 1 }
}

/// The drawing board: a white sheet with a pen, a highlighter and an eraser.
/// `onDone` gets the drawing's file, an empty text when it was emptied, or nil
/// when nothing changed.
struct DrawView: View {
    let start: Drawing?
    let onDone: (String?) -> Void
    @StateObject private var board: DrawBoard
    @State private var pen = Pen.pen
    @State private var ink = Pen.inks[0]
    @State private var size = 1

    init(start: Drawing?, onDone: @escaping (String?) -> Void) {
        self.start = start
        self.onDone = onDone
        _board = StateObject(wrappedValue: DrawBoard(start?.strokes ?? []))
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 20) {
                Spacer()
                Button { board.undo() } label: { Image(systemName: "arrow.uturn.backward") }
                    .disabled(!board.canUndo).accessibilityLabel("Undo")
                Button { board.redo() } label: { Image(systemName: "arrow.uturn.forward") }
                    .disabled(!board.canRedo).accessibilityLabel("Redo")
                Button("Done") { onDone(board.result) }.fontWeight(.semibold)
            }
            .padding(.horizontal, 16).frame(height: 48)
            SheetView(board: board, box: start?.box, pen: pen, ink: ink, width: pen.widths[size])
            HStack(spacing: 4) {
                ForEach(Pen.allCases, id: \.self) { t in
                    tool(t.label, on: pen == t) { pen = t } content: { Image(systemName: t.symbol).font(.title3) }
                }
                Spacer().frame(width: 12)
                ForEach(0..<3, id: \.self) { i in
                    tool(["Thin", "Medium", "Thick"][i], on: size == i) { size = i } content: {
                        Circle().frame(width: CGFloat(6 + 5 * i), height: CGFloat(6 + 5 * i))
                    }
                }
            }
            .padding(.top, 4)
            HStack(spacing: 0) {
                ForEach(Pen.inks, id: \.self) { c in
                    Button { ink = c; if pen == .eraser { pen = .pen } } label: {
                        Circle().fill(Color(hex: c)).padding(5)
                            .overlay(Circle().stroke(c == ink ? Color(hex: 0x1A73E8) : .clear, lineWidth: 2))
                            .frame(width: 32, height: 32).frame(maxWidth: 48, minHeight: 44).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Color")
                }
            }
            .padding(.horizontal, 8)
        }
        // A white sheet whatever the theme, as notes show it.
        .background(Color(hex: 0xF1F3F4).ignoresSafeArea())
        .tint(Color(hex: 0x202124))
        .foregroundStyle(Color(hex: 0x202124))
        .environment(\.colorScheme, .light)
        .interactiveDismissDisabled()
    }

    private func tool<C: View>(_ label: String, on: Bool, action: @escaping () -> Void, @ViewBuilder content: () -> C) -> some View {
        Button(action: action) {
            content().frame(width: 44, height: 44)
                .background(on ? Color(hex: 0x1A73E8).opacity(0.16) : .clear, in: RoundedRectangle(cornerRadius: 8))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

private struct SheetView: UIViewRepresentable {
    @ObservedObject var board: DrawBoard
    let box: CGRect?
    let pen: Pen
    let ink: UInt32
    let width: CGFloat

    func makeUIView(context: Context) -> DrawSheet { DrawSheet(board: board, box: box) }

    func updateUIView(_ v: DrawSheet, context: Context) {
        v.pen = pen
        v.ink = ink
        v.width = width
        v.setNeedsDisplay()
    }
}

/// The sheet itself. Its unit is a point, so a line is as thick as in the other apps.
final class DrawSheet: UIView {
    private let board: DrawBoard
    private let box: CGRect?
    var pen = Pen.pen
    var ink: UInt32 = Pen.inks[0]
    var width: CGFloat = 4
    private var current: Stroke?
    private var finger: UITouch?
    private var erased = false

    init(board: DrawBoard, box: CGRect?) {
        self.board = board
        self.box = box
        super.init(frame: .zero)
        backgroundColor = .white
        contentMode = .redraw
    }

    required init?(coder: NSCoder) { fatalError() }

    /// A drawing made on a larger screen is shown smaller, so that all of it can be reached.
    private var fit: (scale: CGFloat, origin: CGPoint) {
        guard let box, bounds.width > 0, bounds.height > 0 else { return (1, .zero) }
        let k = min(1, bounds.width / box.width, bounds.height / box.height)
        return (k, CGPoint(x: (bounds.width - box.width * k) / 2 - box.minX * k, y: (bounds.height - box.height * k) / 2 - box.minY * k))
    }

    override func draw(_ rect: CGRect) {
        guard let c = UIGraphicsGetCurrentContext() else { return }
        let f = fit
        c.translateBy(x: f.origin.x, y: f.origin.y)
        c.scaleBy(x: f.scale, y: f.scale)
        board.strokes.forEach { $0.draw() }
        current?.draw()
    }

    private func add(_ t: UITouch) {
        let f = fit
        let at = t.preciseLocation(in: self)
        let p = CGPoint(x: (at.x - f.origin.x) / f.scale, y: (at.y - f.origin.y) / f.scale)
        if pen == .eraser {
            if board.erase(at: p, slack: 8 / f.scale, continued: erased) { erased = true }
        } else if let last = current?.points.last {
            if hypot(p.x - last.x, p.y - last.y) * f.scale >= 1.5 { current?.points.append(p) }
        } else {
            current = Stroke(color: ink, width: width, opacity: pen.opacity, points: [p])
        }
        setNeedsDisplay()
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard finger == nil, let t = touches.first else { return } // one finger draws
        finger = t
        erased = false
        add(t)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let t = finger, touches.contains(t) else { return }
        (event?.coalescedTouches(for: t) ?? [t]).forEach(add)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let t = finger, touches.contains(t) else { return }
        finger = nil
        if let s = current { current = nil; board.change(board.strokes + [s]) }
        setNeedsDisplay()
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { touchesEnded(touches, with: event) }
}

/// The system's camera screen. `onPhoto` gets nil when it was cancelled.
struct CameraView: UIViewControllerRepresentable {
    let onPhoto: (UIImage?) -> Void

    static var isAvailable: Bool { UIImagePickerController.isSourceTypeAvailable(.camera) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let c = UIImagePickerController()
        c.sourceType = .camera
        c.delegate = context.coordinator
        return c
    }

    func updateUIViewController(_ c: UIImagePickerController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(onPhoto) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let onPhoto: (UIImage?) -> Void
        init(_ f: @escaping (UIImage?) -> Void) { onPhoto = f }
        func imagePickerController(_ p: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            onPhoto(info[.originalImage] as? UIImage)
        }
        func imagePickerControllerDidCancel(_ p: UIImagePickerController) { onPhoto(nil) }
    }
}
