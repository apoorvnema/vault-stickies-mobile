import SwiftUI
import UniformTypeIdentifiers

/// A note as an `.md` file named after its title, without the frontmatter.
struct NoteFile: Transferable {
    let name: String
    let text: String

    init(id: String, body: String) {
        name = NoteFormat.shareName(body, id: id)
        text = NoteFormat.trimEnd(body) + "\n"
    }

    /// Writes the file into a temporary folder of its own, which iOS empties.
    func write() throws -> URL {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appendingPathComponent(name)
        try Data(text.utf8).write(to: url)
        return url
    }

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(exportedContentType: UTType(filenameExtension: "md") ?? .plainText) { SentTransferredFile(try $0.write()) }
    }
}

/// The menu for sharing a note through the system's share sheet.
struct ShareMenu: View {
    let id: String
    let text: String

    var body: some View {
        let file = NoteFile(id: id, body: text)
        Menu {
            ShareLink(item: NoteFormat.trimEnd(text)) { Label("As text", systemImage: "text.alignleft") }
            ShareLink(item: file, preview: SharePreview(file.name)) { Label("As .md file", systemImage: "doc") }
        } label: { Label("Share", systemImage: "square.and.arrow.up") }
    }
}
