import Foundation

/// Days as the other apps write them: `2026-12-29`, whatever calendar the phone uses.
enum Day {
    static let calendar: Calendar = {
        var c = Calendar(identifier: .gregorian)
        c.locale = Locale.current
        c.firstWeekday = Calendar.current.firstWeekday
        return c
    }()

    static var today: String { string(Date()) }

    static func string(_ d: Date) -> String {
        let c = calendar.dateComponents([.year, .month, .day], from: d)
        return String(format: "%04d-%02d-%02d", c.year ?? 0, c.month ?? 0, c.day ?? 0)
    }

    /// Noon on that day, which no clock change moves to another day.
    static func date(_ s: String) -> Date? {
        let p = s.split(separator: "-", omittingEmptySubsequences: false).compactMap { Int($0) }
        guard p.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: p[0], month: p[1], day: p[2], hour: 12))
    }

    static func add(_ n: Int, to s: String) -> String {
        date(s).flatMap { calendar.date(byAdding: .day, value: n, to: $0) }.map(string) ?? s
    }

    /// "Today", "Yesterday", or "Mon 29 Dec" (with the year when it isn't this one).
    static func label(_ s: String, today: String = Day.today) -> String {
        if s == today { return "Today" }
        if s == add(-1, to: today) { return "Yesterday" }
        if s == add(1, to: today) { return "Tomorrow" }
        guard let d = date(s) else { return s }
        let f = DateFormatter()
        f.calendar = calendar
        f.dateFormat = s.prefix(4) == today.prefix(4) ? "EEE d MMM" : "EEE d MMM yyyy"
        return f.string(from: d)
    }
}

/// Project folders and journals, as in the other apps.
///
/// A project is a subfolder of the notes folder; a note's id is its path inside
/// the notes folder (`Project A/Plan.md`). A journal is a folder named
/// `Journal`, in a project or at the top, with one note per day
/// (`Project A/Journal/2026-12-29.md`). Its id is the folder with a slash at
/// the end (`Project A/Journal/`).
enum Folders {
    static let journal = "Journal"
    /// Where the apps keep images; never a project.
    static let attachments = "attachments"
    /// How deep notes may be: seven folders and the file.
    static let maxDepth = 8

    /// The folder a note or journal is in; empty at the top.
    static func folderOf(_ id: String) -> String {
        let path = id.hasSuffix("/") ? String(id.dropLast()) : id
        return path.lastIndex(of: "/").map { String(path[..<$0]) } ?? ""
    }

    static func fileOf(_ id: String) -> String {
        id.lastIndex(of: "/").map { String(id[id.index(after: $0)...]) } ?? id
    }

    static func isIn(_ id: String, _ folder: String) -> Bool { folder.isEmpty || id.hasPrefix(folder + "/") }

    static func isJournal(_ id: String) -> Bool { id.hasSuffix("/") }

    static func isJournalFolder(_ path: String) -> Bool { fileOf(path).caseInsensitiveCompare(journal) == .orderedSame }

    /// The day (`2026-12-29`) a page file is for; nil for other notes.
    static func dateOf(_ file: String) -> String? {
        guard file.hasSuffix(".md") else { return nil }
        let day = String(file.dropLast(3))
        // Reading and writing it again gives the same only for a real day.
        return Day.date(day).map(Day.string) == day ? day : nil
    }

    /// For a journal's page: the journal's id and the page's day.
    static func pageOf(_ id: String) -> (journal: String, day: String)? {
        let folder = folderOf(id)
        guard !isJournal(id), isJournalFolder(folder), let day = dateOf(fileOf(id)) else { return nil }
        return (folder + "/", day)
    }

    static func page(_ journal: String, _ day: String) -> String { "\(journal)\(day).md" }

    /// A project's name for display: `A / B` for one inside another.
    static func label(_ path: String) -> String { path.replacingOccurrences(of: "/", with: " / ") }

    /// `id` after the folder `from` became `to`; both without a slash at the end.
    static func moved(_ id: String, from: String, to: String) -> String {
        id.hasPrefix(from + "/") ? to + id.dropFirst(from.count) : id
    }

    /// The folders in `dir`, journals too, by their path there. None in a whole vault.
    static func all(in dir: URL) -> [String] {
        guard !isVaultRoot(dir) else { return [] }
        let fm = FileManager.default
        var out: [String] = []
        func walk(_ folder: URL, _ prefix: String, _ depth: Int) {
            for u in (try? fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.isDirectoryKey])) ?? [] {
                let name = u.lastPathComponent
                guard !name.hasPrefix("."), (try? u.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true else { continue }
                if prefix.isEmpty && name.caseInsensitiveCompare(attachments) == .orderedSame { continue }
                out.append(prefix + name)
                if depth + 1 < maxDepth { walk(u, "\(prefix)\(name)/", depth + 1) }
            }
        }
        walk(dir, "", 1)
        return out.sorted { $0.lowercased() < $1.lowercased() }
    }

    /// `folder/name`, or just `name` at the top.
    static func join(_ folder: String, _ name: String) -> String { folder.isEmpty ? name : "\(folder)/\(name)" }

    /// True when `dir` is itself an Obsidian vault: its folders are the rest of the vault, not projects.
    static func isVaultRoot(_ dir: URL) -> Bool {
        var isDir: ObjCBool = false
        return FileManager.default.fileExists(atPath: dir.appendingPathComponent(".obsidian").path, isDirectory: &isDir) && isDir.boolValue
    }

    /// The notes in `dir` and its folders by their path there, without hidden
    /// folders. Throws when a folder can't be read, so that its notes aren't
    /// taken for deleted ones.
    static func notes(in dir: URL) throws -> [String] {
        let fm = FileManager.default
        let deep = !isVaultRoot(dir)
        var out: [String] = []
        func walk(_ folder: URL, _ prefix: String, _ depth: Int) throws {
            for u in try fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.isDirectoryKey]) {
                let name = u.lastPathComponent
                if name.hasPrefix(".") {
                    // A note in iCloud Drive that isn't on this phone yet shows as `.Name.md.icloud`: fetch it.
                    if name.hasSuffix(".md.icloud") {
                        let real = folder.appendingPathComponent(String(name.dropFirst().dropLast(".icloud".count)))
                        try? fm.startDownloadingUbiquitousItem(at: real)
                    }
                } else if (try? u.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true {
                    if deep && depth < maxDepth { try walk(u, "\(prefix)\(name)/", depth + 1) }
                } else if name.hasSuffix(".md") {
                    out.append(prefix + name)
                }
            }
        }
        try walk(dir, "", 1)
        return out
    }

    /// Removes the folder `path` is in, and the ones around it, when nothing is left in them.
    static func removeEmpty(in dir: URL, around path: String) {
        let fm = FileManager.default
        var folder = folderOf(path)
        while !folder.isEmpty {
            let url = dir.appendingPathComponent(folder)
            // Removing a folder takes everything in it along: look first.
            guard let kids = try? fm.contentsOfDirectory(atPath: url.path), kids.isEmpty,
                  (try? fm.removeItem(at: url)) != nil else { return }
            folder = folderOf(folder)
        }
    }

    /// A free path in `folder` of `dir` for a note called `base`.
    static func freePath(in dir: URL, folder: String, base: String) -> String {
        let taken = Set((try? FileManager.default.contentsOfDirectory(atPath: dir.appendingPathComponent(folder).path)) ?? [])
        return join(folder, NoteFormat.uniqueName(taken, base))
    }

    /// Moves a file, making the folder it goes to.
    static func move(_ from: URL, _ to: URL) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: to.deletingLastPathComponent(), withIntermediateDirectories: true)
        try fm.moveItem(at: from, to: to)
    }

    /// Moves the note `id` of `dir` into its trash, which keeps the note's folder. Returns its path there.
    static func trash(_ id: String, in dir: URL) throws -> String {
        let trash = dir.appendingPathComponent(".trash", isDirectory: true)
        let to = freePath(in: trash, folder: folderOf(id), base: NoteFormat.stem(fileOf(id)))
        let dest = trash.appendingPathComponent(to)
        try move(dir.appendingPathComponent(id), dest)
        // The file's time records when it was trashed.
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: dest.path)
        return to
    }
}
