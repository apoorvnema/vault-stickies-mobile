import SwiftUI

/// A photo or drawing that has a line of its own. Without `onTap`, a tap goes to what is around it (a card).
struct NoteImage: View {
    @EnvironmentObject var store: NoteStore
    let file: String
    let paper: Paper
    let compact: Bool
    var onTap: (() -> Void)?
    var onRemove: (() -> Void)?
    @State private var image: UIImage?
    @State private var missing = false

    private var side: Int { compact ? 640 : 1600 }
    private var what: String { Images.isDrawing(file) ? "Drawing" : "Photo" }

    var body: some View {
        let shown = image ?? Images.cached(file, side: side)
        Group {
            if let i = shown {
                let ratio = max(i.size.width / max(1, i.size.height), compact ? 0.9 : 0.4)
                // The shape decides the size, whatever the image's own size is.
                Color.clear.aspectRatio(ratio, contentMode: .fit)
                    .overlay { Image(uiImage: i).resizable().scaledToFill() }
                    .clipped()
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                HStack(spacing: 8) {
                    Image(systemName: "photo")
                    if missing { Text("\(what) not on this device yet").font(.system(size: 12)) }
                    Spacer(minLength: 0)
                }
                .foregroundStyle(paper.faint)
                .padding(12)
                .background(paper.ink.opacity(0.06))
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 10))
        .contentShape(Rectangle())
        .modifier(Tap(action: onTap))
        .overlay(alignment: .topTrailing) {
            if let onRemove {
                Button(action: onRemove) {
                    Image(systemName: "xmark").font(.system(size: 12, weight: .bold)).foregroundStyle(paper.ink)
                        .frame(width: 28, height: 28).background(paper.paper.opacity(0.85), in: Circle()).padding(6)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Remove \(what.lowercased())")
            }
        }
        .padding(.vertical, 3)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(what)
        // A missing image may have arrived with the sync that changed the notes.
        .task(id: "\(file)|\(missing ? store.version : 0)") {
            guard image == nil else { return }
            image = await Images.load(file, in: store.dir, side: side)
            missing = image == nil
        }
    }

    private struct Tap: ViewModifier {
        let action: (() -> Void)?
        func body(content: Content) -> some View {
            if let action { content.onTapGesture(perform: action) } else { content }
        }
    }
}
