import ImageIO
import UIKit
import UniformTypeIdentifiers

/// Photos and drawings in notes, as the other apps keep them: files in the
/// notes folder's `attachments` folder, each named by a line in the note such
/// as `![[Photo 2026-12-29 121530 a1b2.jpg]]`, which Obsidian shows too. A file
/// never changes once written: an edited drawing gets a new name.
enum Images {
    /// Larger files don't sync.
    static let maxBytes = 25 << 20
    /// Longest side of a photo added here, in pixels, as in the other apps.
    private static let maxSide = 2048

    private static let embed = try! NSRegularExpression(pattern: #"!\[\[([^\]|#]+)[^\]]*]]|!\[[^\]]*]\((?:<([^>]+)>|([^)\s]+))[^)]*\)"#)
    /// The names the apps give. Only these files are ever cleaned up: others may be used elsewhere in the vault.
    private static let ours = #"^(Photo|Drawing) \d{4}-\d\d-\d\d \d{6} [0-9a-f]{4}\.\w+$"#

    static func isImage(_ file: String) -> Bool {
        file.range(of: #"(?i)^.+\.(jpe?g|png|webp|gif|svg|avif|bmp|heic)$"#, options: .regularExpression) != nil
    }
    static func isOurs(_ file: String) -> Bool { file.range(of: ours, options: .regularExpression) != nil }
    static func isDrawing(_ file: String) -> Bool { file.lowercased().hasSuffix(".svg") }
    /// True for the path of an image that syncs, such as `attachments/Photo.jpg`.
    static func isAttachment(_ path: String) -> Bool { Folders.folderOf(path) == Folders.attachments && isImage(Folders.fileOf(path)) }

    private static func file(_ g: [String]) -> String? {
        var path = g[1]
        if path.isEmpty {
            let url = g[2].isEmpty ? g[3] : g[2]
            if url.contains("://") { return nil }
            path = url.removingPercentEncoding ?? url
        }
        let name = Folders.fileOf(path.trimmingCharacters(in: .whitespaces))
        return isImage(name) ? name : nil
    }

    /// The file names of the images a note shows.
    static func embeds(_ body: String) -> Set<String> {
        let ns = body as NSString
        return Set(embed.matches(in: body, range: NSRange(location: 0, length: ns.length)).compactMap { m in
            file((0..<m.numberOfRanges).map { m.range(at: $0).location == NSNotFound ? "" : ns.substring(with: m.range(at: $0)) })
        })
    }

    /// The image a line consists of, or nil.
    static func only(_ line: String) -> String? {
        MdLine.groups(embed, line.trimmingCharacters(in: .whitespaces)).flatMap(file)
    }

    static func without(_ line: String) -> String {
        embed.stringByReplacingMatches(in: line, range: NSRange(location: 0, length: (line as NSString).length), withTemplate: "")
    }

    static func line(_ file: String) -> String { "![[\(file)]]" }

    /// The body with images added after line `at` (nil: at the end); an empty line there is used up.
    static func insert(_ files: [String], into body: String, after at: Int?) -> String {
        guard !files.isEmpty else { return body }
        var lines = body.components(separatedBy: "\n")
        var i = min(at ?? .max, lines.count - 1)
        if lines[i].trimmingCharacters(in: .whitespaces).isEmpty { lines.remove(at: i) } else { i += 1 }
        lines.insert(contentsOf: files.map(line), at: i)
        return lines.joined(separator: "\n")
    }

    /// The body with the changed drawing `new` where `old` was; without `new`, the drawing's line goes.
    static func replace(_ old: String, with new: String?, in body: String) -> String {
        if let new { return body.contains(old) ? body.replacingOccurrences(of: old, with: new) : insert([new], into: body, after: nil) }
        return body.components(separatedBy: "\n").filter { only($0) != old }.joined(separator: "\n")
    }

    /// `Photo 2026-12-29 121530 a1b2.jpg`: unique across devices, so Obsidian finds it by name alone.
    static func newName(_ kind: String, _ ext: String) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd HHmmss"
        return "\(kind) \(f.string(from: Date())) \(String(format: "%04x", UInt32.random(in: 0...0xFFFF))).\(ext)"
    }

    // MARK: files

    private static func folder(_ dir: URL, trash: Bool) -> URL {
        (trash ? dir.appendingPathComponent(".trash") : dir).appendingPathComponent(Folders.attachments, isDirectory: true)
    }

    /// An image's file: in the attachments folder, next to the notes (where Obsidian may put it), or in the trash.
    static func find(_ file: String, in dir: URL) -> URL? {
        [folder(dir, trash: false), dir, folder(dir, trash: true)].map { $0.appendingPathComponent(file) }
            .first { FileManager.default.fileExists(atPath: $0.path) }
    }

    /// The images that sync, by their path in `dir`. Throws when the folder
    /// can't be read or iCloud hasn't fetched an image yet: one that isn't
    /// listed counts as deleted.
    static func attachments(in dir: URL) throws -> [String] {
        let d = folder(dir, trash: false)
        guard FileManager.default.fileExists(atPath: d.path) else { return [] }
        return try FileManager.default.contentsOfDirectory(atPath: d.path).compactMap { name in
            if name.hasPrefix("."), name.hasSuffix(".icloud") {
                try? FileManager.default.startDownloadingUbiquitousItem(at: d.appendingPathComponent(String(name.dropFirst().dropLast(".icloud".count))))
                throw SyncException.Offline(msg: "iCloud is still fetching images for your notes.")
            }
            return isImage(name) ? Folders.join(Folders.attachments, name) : nil
        }
    }

    private static func locked<T>(_ f: () throws -> T) rethrows -> T {
        folderLock.lock()
        defer { folderLock.unlock() }
        return try f()
    }

    /// Adds an image; returns its file name. `kind` is `Photo` or `Drawing`.
    static func add(_ kind: String, _ ext: String, _ data: Data, to dir: URL) throws -> String {
        guard data.count <= maxBytes else { throw Problem("That image is too large (25 MB at most).") }
        let name = newName(kind, ext)
        try locked {
            let d = folder(dir, trash: false)
            try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
            try data.write(to: d.appendingPathComponent(name), options: .atomic)
        }
        return name
    }

    /// Moves an image between the attachments folder and the trash. Its time is when it moved,
    /// so the sync doesn't take a restored one for a copy from before it was deleted.
    static func move(_ file: String, in dir: URL, toTrash: Bool) {
        locked {
            let fm = FileManager.default
            let from = folder(dir, trash: !toTrash).appendingPathComponent(file)
            let to = folder(dir, trash: toTrash).appendingPathComponent(file)
            guard fm.fileExists(atPath: from.path) else { return }
            if fm.fileExists(atPath: to.path) { try? fm.removeItem(at: from); return }
            guard (try? Folders.move(from, to)) != nil else { return }
            try? fm.setAttributes([.modificationDate: Date()], ofItemAtPath: to.path)
        }
    }

    static func bringBack(_ files: Set<String>, in dir: URL) { files.forEach { move($0, in: dir, toTrash: false) } }

    /// The images named by any note, in folders and the trash too. Throws when a note can't be read: then nothing is known to be unused.
    private static func inUse(in dir: URL) throws -> Set<String> {
        let fm = FileManager.default
        var out = Set<String>()
        func walk(_ d: URL, _ depth: Int) throws {
            for u in try fm.contentsOfDirectory(at: d, includingPropertiesForKeys: [.isDirectoryKey]) {
                let name = u.lastPathComponent
                if (try? u.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true {
                    if depth < 9, name == ".trash" || !name.hasPrefix("."), name != Folders.attachments { try walk(u, depth + 1) }
                } else if name.hasSuffix(".md") {
                    out.formUnion(embeds(String(decoding: try Data(contentsOf: u), as: UTF8.self)))
                } else if name.hasSuffix(".md.icloud") {
                    throw Problem("A note isn't on this phone yet.")
                }
            }
        }
        try walk(dir, 0)
        return out
    }

    /// Moves those of `files` that no note shows any more to the trash.
    static func dropUnused(_ files: Set<String>, in dir: URL) {
        let mine = files.filter(isOurs)
        guard !mine.isEmpty, let used = try? inUse(in: dir) else { return }
        mine.subtracting(used).forEach { move($0, in: dir, toTrash: true) }
    }

    /// Deletes images that have been in the trash since before `cutoff`, unless a note still shows them.
    static func purge(in dir: URL, before cutoff: Date) {
        let fm = FileManager.default
        let kids = (try? fm.contentsOfDirectory(at: folder(dir, trash: true), includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        let old = kids.filter { ((try? $0.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date()) < cutoff }
        guard !old.isEmpty, let used = try? inUse(in: dir) else { return }
        for u in old {
            if used.contains(u.lastPathComponent) { move(u.lastPathComponent, in: dir, toTrash: false) } else { try? fm.removeItem(at: u) }
        }
    }

    struct Problem: LocalizedError {
        let errorDescription: String?
        init(_ s: String) { errorDescription = s }
    }

    // MARK: pictures

    private static let cache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.totalCostLimit = 96 << 20
        return c
    }()

    static func cached(_ file: String, side: Int) -> UIImage? { cache.object(forKey: "\(side)/\(file)" as NSString) }

    /// The image at most `side` pixels long, or nil when it isn't on this phone or can't be read. Files never change, so it is kept by name.
    static func load(_ file: String, in dir: URL, side: Int) async -> UIImage? {
        if let i = cached(file, side: side) { return i }
        return await Task.detached(priority: .userInitiated) { () -> UIImage? in
            guard let url = find(file, in: dir), let data = try? Data(contentsOf: url), let i = decode(data, file, side: side) else { return nil }
            cache.setObject(i, forKey: "\(side)/\(file)" as NSString, cost: Int(i.size.width * i.size.height * 4))
            return i
        }.value
    }

    static func decode(_ data: Data, _ file: String, side: Int) -> UIImage? {
        if isDrawing(file) { return Drawing(svg: String(decoding: data, as: UTF8.self))?.image(side: CGFloat(side)) }
        return CGImageSourceCreateWithData(data as CFData, nil).flatMap { photo($0, side: side) }
    }

    /// A photo at most `side` pixels long, turned the right way up.
    private static func photo(_ src: CGImageSource, side: Int) -> UIImage? {
        CGImageSourceCreateThumbnailAtIndex(src, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: side,
        ] as CFDictionary).map { UIImage(cgImage: $0) }
    }

    /// A photo's file and its extension, at a sensible size. The new file has
    /// none of the original's hidden data, such as where it was taken.
    static func shrink(_ data: Data) throws -> (Data, String) {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil), let i = photo(src, side: maxSide) else {
            throw Problem("This phone can't open that kind of image.")
        }
        let type = CGImageSourceGetType(src) as String?
        if type == UTType.gif.identifier { return (data, "gif") } // it may move
        // Screenshots stay sharp and keep see-through parts, unless that makes a huge file.
        if type == UTType.png.identifier, let png = i.pngData(), png.count < 2_000_000 { return (png, "png") }
        let f = UIGraphicsImageRendererFormat()
        f.scale = 1
        f.opaque = true
        let jpeg = UIGraphicsImageRenderer(size: i.size, format: f).jpegData(withCompressionQuality: 0.85) { c in
            UIColor.white.setFill()
            c.fill(CGRect(origin: .zero, size: i.size))
            i.draw(at: .zero)
        }
        return (jpeg, "jpg")
    }
}
