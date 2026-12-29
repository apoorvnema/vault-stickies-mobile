import Foundation
import UIKit

struct Note: Identifiable, Equatable {
    /// The file name, e.g. `Groceries.md` (the same id the other apps use).
    let id: String
    let title: String
    let body: String
    let color: String
    let updated: String
    let modified: Date
    let pinned: Bool
    /// The whole note's reminder; those of its items are in the text.
    var reminder: Date?
}

/// One lock for the notes folder: the app's edits and a sync never write at the same time.
let folderLock = NSRecursiveLock()

/// Where the notes are kept, as on Android: the app's own folder, or a folder
/// the user picked (for example an Obsidian vault's `Sticky` folder, in
/// Files › On My iPhone › Obsidian or in iCloud Drive).
enum StorageMode: String {
    case app, folder
}

/// Sticky notes as Markdown files, either in the app's Documents folder
/// (`Documents/Sticky`, visible in the Files app) or in a picked folder.
/// Deleted notes go to `<folder>/.trash`, as in the other apps.
@MainActor
final class NoteStore: ObservableObject {
    @Published private(set) var notes: [Note] = []
    @Published private(set) var trash: [Note] = []
    /// Nil until a storage location is chosen (the setup screen shows then).
    @Published private(set) var mode: StorageMode?
    /// Where notes are kept, for display ("App storage", "Obsidian › Vault › Sticky").
    @Published private(set) var folderLabel = ""
    /// The last note moved to the trash from the board or editor, for Undo.
    @Published var lastTrashed: Trashed?
    /// Why the picked folder can't be used any more (moved, access lost).
    @Published var folderProblem: String?

    struct Trashed: Equatable {
        let trashName: String
        let title: String
    }

    private(set) var dir: URL
    private var trashDir: URL { dir.appendingPathComponent(".trash", isDirectory: true) }
    private let fm = FileManager.default
    private let defaults: UserDefaults
    /// The picked folder whose security-scoped access the app holds while it runs.
    private var scoped: URL?

    /// Called after the app changed a note (sync schedules itself here).
    var onLocalChange: (() -> Void)?
    /// Called after the notes were read again (the reminders check themselves).
    var onNotes: (() -> Void)?
    /// Called after the notes folder changed (sync starts over with the new folder).
    var onFolderChange: (() -> Void)?

    static let marker = ".stickies.json"
    static var appDir: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("Sticky", isDirectory: true)
    }

    private static let modeKey = "storage_mode"
    private static let bookmarkKey = "storage_bookmark"

    /// `dir`: a fixed folder (tests).
    init(dir: URL? = nil, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.dir = dir ?? Self.appDir
        if let dir {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
            mode = .app
            folderLabel = dir.lastPathComponent
        } else {
            restoreLocation()
        }
        reload()
    }

    // MARK: storage location

    var usesAppStorage: Bool { mode == .app }

    /// A picked folder is shared with other apps (Obsidian): only then are its flag files used.
    var sharedWithObsidian: Bool { mode == .folder }

    private func restoreLocation() {
        switch defaults.string(forKey: Self.modeKey).flatMap(StorageMode.init) {
        case .app?:
            useAppDir()
        case .folder?:
            guard let data = defaults.data(forKey: Self.bookmarkKey) else { mode = nil; return }
            var stale = false
            guard let url = try? URL(resolvingBookmarkData: data, bookmarkDataIsStale: &stale) else {
                folderProblem = "The notes folder can't be found any more. Pick it again, or use app storage."
                mode = nil
                return
            }
            do { try open(folder: url, refreshBookmark: stale) } catch {
                folderProblem = "Vault Stickies lost access to the notes folder. Pick it again, or use app storage."
                mode = nil
            }
        case nil:
            // Before 0.6 the app always used its own folder: keep using it when it has notes.
            if !noteFiles(in: Self.appDir).isEmpty { useAppStorage() } else { mode = nil }
        }
    }

    private func useAppDir() {
        try? fm.createDirectory(at: Self.appDir, withIntermediateDirectories: true)
        dir = Self.appDir
        mode = .app
        folderLabel = "App storage"
    }

    /// Keeps notes in the app's own folder.
    func useAppStorage() {
        releaseScope()
        useAppDir()
        defaults.set(StorageMode.app.rawValue, forKey: Self.modeKey)
        defaults.removeObject(forKey: Self.bookmarkKey)
        folderProblem = nil
        reload()
        onFolderChange?()
    }

    /// Keeps notes in a folder picked in the Files picker. When it is an Obsidian
    /// vault (it has `.obsidian`) with a `Sticky` folder, that folder is used.
    func useFolder(_ picked: URL) throws {
        releaseScope()
        try open(folder: picked, refreshBookmark: true)
        defaults.set(StorageMode.folder.rawValue, forKey: Self.modeKey)
        folderProblem = nil
        if !fm.fileExists(atPath: dir.appendingPathComponent(Self.marker).path) {
            try? Data("{\n  \"app\": \"Vault Stickies\"\n}\n".utf8).write(to: dir.appendingPathComponent(Self.marker), options: .atomic)
        }
        reload()
        onFolderChange?()
    }

    private func open(folder picked: URL, refreshBookmark: Bool) throws {
        // Folders from the Files picker need security-scoped access; one inside the app's own sandbox doesn't.
        let gotScope = picked.startAccessingSecurityScopedResource()
        guard gotScope || fm.isReadableFile(atPath: picked.path) else {
            throw CocoaError(.fileReadNoPermission)
        }
        if refreshBookmark {
            let data = try picked.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil)
            defaults.set(data, forKey: Self.bookmarkKey)
        }
        scoped = gotScope ? picked : nil
        var target = picked
        let sticky = picked.appendingPathComponent("Sticky", isDirectory: true)
        var isDir: ObjCBool = false
        if fm.fileExists(atPath: picked.appendingPathComponent(".obsidian").path),
           fm.fileExists(atPath: sticky.path, isDirectory: &isDir), isDir.boolValue {
            target = sticky
        }
        dir = target
        mode = .folder
        folderLabel = Self.label(for: target)
    }

    private func releaseScope() {
        scoped?.stopAccessingSecurityScopedResource()
        scoped = nil
    }

    /// The folder's last few path parts, as Files shows them.
    static func label(for url: URL) -> String {
        let parts = url.standardizedFileURL.pathComponents.filter { $0 != "/" }
        if let i = parts.firstIndex(of: "com~apple~CloudDocs") { return (["iCloud Drive"] + parts[(i + 1)...]).joined(separator: " › ") }
        // Files › On My iPhone is the "File Provider Storage" folder of a shared app group.
        if let i = parts.lastIndex(of: "File Provider Storage") {
            let device = UIDevice.current.userInterfaceIdiom == .pad ? "On My iPad" : "On My iPhone"
            return ([device] + parts[(i + 1)...]).joined(separator: " › ")
        }
        if let i = parts.lastIndex(of: "Documents"), i > 0 {
            let app = parts[i - 1].hasPrefix("iCloud~") ? (parts[i - 1].components(separatedBy: "~").last ?? "") : ""
            let rest = Array(parts[(i + 1)...])
            if !app.isEmpty { return ([app.capitalized] + rest).joined(separator: " › ") }
            if !rest.isEmpty { return rest.suffix(3).joined(separator: " › ") }
        }
        return parts.suffix(3).joined(separator: " › ")
    }

    // MARK: flag files (taking turns with Obsidian)

    /// A small hidden file in the notes folder (never synced), or nil in app storage.
    func readFlag(_ name: String) -> String? {
        guard sharedWithObsidian else { return nil }
        return try? String(contentsOf: dir.appendingPathComponent(name), encoding: .utf8)
    }

    nonisolated static func writeFlag(_ dir: URL, _ name: String, _ text: String) {
        try? Data(text.utf8).write(to: dir.appendingPathComponent(name), options: .atomic)
    }

    func writeFlag(_ name: String, _ text: String) {
        guard sharedWithObsidian else { return }
        Self.writeFlag(dir, name, text)
    }

    func deleteFlag(_ name: String) {
        guard sharedWithObsidian else { return }
        try? fm.removeItem(at: dir.appendingPathComponent(name))
    }

    // MARK: board order

    /// The board's manual card order (file names), kept on this device.
    private var orderKey: String { mode == .folder ? "order:" + dir.path : "order" }
    private var order: [String] {
        get { defaults.stringArray(forKey: orderKey) ?? [] }
        set { defaults.set(newValue, forKey: orderKey) }
    }

    func saveOrder(_ ids: [String]) { order = ids; reload() }

    /// Moves a card on the board: before `target` (nil: the end of its section),
    /// pinning or unpinning it to match the section it lands in, like dragging on the desktop board.
    func move(_ id: String, before target: String?, pinned: Bool) {
        guard let moving = notes.first(where: { $0.id == id }), id != target else { return }
        if moving.pinned != pinned { setPinned(id, pinned) }
        var ids = notes.map(\.id).filter { $0 != id }
        let pinnedIds = Set(notes.filter { $0.pinned && $0.id != id }.map(\.id))
        if let target, let i = ids.firstIndex(of: target) {
            ids.insert(id, at: i)
        } else {
            // The end of the section: after the last pinned note, or at the very end.
            let at = pinned ? (ids.lastIndex(where: { pinnedIds.contains($0) }).map { $0 + 1 } ?? 0) : ids.count
            ids.insert(id, at: at)
        }
        saveOrder(ids)
    }

    private func forget(_ id: String) { if order.contains(id) { order.removeAll { $0 == id } } }

    private func renamed(_ id: String, _ nid: String) { order = order.map { $0 == id ? nid : $0 } }

    // MARK: reading

    private func noteFiles(in d: URL) -> [URL] {
        let urls = (try? fm.contentsOfDirectory(at: d, includingPropertiesForKeys: [.contentModificationDateKey, .isRegularFileKey])) ?? []
        // A note in iCloud Drive that isn't on this phone yet shows as `.Name.md.icloud`: fetch it.
        for u in urls where u.lastPathComponent.hasPrefix(".") && u.lastPathComponent.hasSuffix(".md.icloud") {
            let real = u.deletingLastPathComponent().appendingPathComponent(String(u.lastPathComponent.dropFirst().dropLast(".icloud".count)))
            try? fm.startDownloadingUbiquitousItem(at: real)
        }
        return urls.filter { $0.pathExtension == "md" && !$0.lastPathComponent.hasPrefix(".") }
    }

    private func load(_ url: URL) -> Note? {
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        let p = NoteFormat.parse(text)
        let mod = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date.distantPast
        return Note(id: url.lastPathComponent, title: NoteFormat.titleOf(p.body, fallback: url.lastPathComponent), body: p.body,
                    color: NoteFormat.colorOf(p.fm), updated: NoteFormat.fmGet(p.fm, "updated") ?? "", modified: mod,
                    pinned: NoteFormat.isPinned(p.fm), reminder: Remind.parse(NoteFormat.fmGet(p.fm, Remind.key)))
    }

    /// Notes in board order: pinned first; notes placed by hand keep their
    /// place; the rest (new or just edited) come first, newest first.
    func reload() {
        guard mode != nil else { notes = []; trash = []; return }
        let pos = Dictionary(order.enumerated().map { ($1, $0) }, uniquingKeysWith: { a, _ in a })
        let all = noteFiles(in: dir).compactMap(load)
        notes = all.sorted { a, b in
            if a.pinned != b.pinned { return a.pinned }
            switch (pos[a.id], pos[b.id]) {
            case let (x?, y?): return x < y
            case (nil, _?): return true
            case (_?, nil): return false
            default: return a.modified > b.modified
            }
        }
        trash = noteFiles(in: trashDir).compactMap(load).sorted { $0.modified > $1.modified }
        onNotes?()
    }

    func note(_ id: String) -> Note? { load(dir.appendingPathComponent(id)) }

    private func names(_ d: URL) -> Set<String> {
        Set(((try? fm.contentsOfDirectory(atPath: d.path)) ?? []))
    }

    private func write(_ url: URL, _ text: String) throws {
        try Data(text.utf8).write(to: url, options: .atomic)
    }

    private func locked<T>(_ f: () throws -> T) rethrows -> T {
        folderLock.lock()
        defer { folderLock.unlock() }
        return try f()
    }

    private func changed() {
        reload()
        onLocalChange?()
    }

    // MARK: editing

    /// Creates a note named after its first line. Returns its id.
    @discardableResult
    func create(color: String, body: String) -> String {
        let id: String = locked {
            let title = NoteFormat.safeName(NoteFormat.titleOf(body, fallback: ""))
            let id = NoteFormat.uniqueName(names(dir), title.isEmpty ? NoteFormat.fallbackBaseName() : title)
            try? write(dir.appendingPathComponent(id), NoteFormat.compose(NoteFormat.newNote(color: color, body: body)))
            return id
        }
        // A new empty note isn't worth syncing yet: the first edit syncs it, and
        // one left empty is thrown away without ever reaching other devices.
        if NoteFormat.isEffectivelyEmpty(body) { reload() } else { changed() }
        return id
    }

    /// What an editor's text started from: the note as it was when loaded or last saved there.
    struct Base: Equatable {
        let body: String
        let color: String
    }

    /// The outcome of `saveFrom`: the (possibly new) id and what the file now
    /// holds, which differs from what was sent when the note was also changed
    /// elsewhere. `copy` names the other version when both changed the same lines.
    struct Saved: Equatable {
        let id: String
        let body: String
        let color: String
        var copy: String?
    }

    /// A note's text. Obsidian empties a file before it fills it again, so an empty one gets a moment to settle.
    private func readSettled(_ url: URL) -> String? {
        for _ in 0..<3 {
            guard let text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
            if !text.isEmpty { return text }
            Thread.sleep(forTimeInterval: 0.04)
        }
        return try? String(contentsOf: url, encoding: .utf8)
    }

    /// Writes another version of a note next to it. Returns its id, or nil when that failed.
    private func writeCopy(of id: String, _ text: String) -> String? {
        let stamp = DateFormatter()
        stamp.locale = Locale(identifier: "en_US_POSIX")
        stamp.dateFormat = "yyyy-MM-dd HH-mm"
        let base = "\(NoteFormat.stem(id)) (conflict \(stamp.string(from: Date())))"
        var name = base + ".md"
        var i = 2
        while fm.fileExists(atPath: dir.appendingPathComponent(name).path) {
            name = "\(base) \(i).md"
            i += 1
        }
        return (try? write(dir.appendingPathComponent(name), text)) != nil ? name : nil
    }

    /// Saves a note's body and color. With `finalize`, a note that still has a
    /// placeholder name (`Sticky 20…`) is renamed after its first line.
    /// Returns the (possibly new) id.
    @discardableResult
    func save(_ id: String, body: String, color: String?, finalize: Bool = false) -> String {
        saveFrom(nil, id, body: body, color: color, finalize: finalize)?.id ?? id
    }

    /// `save` for an editor that started from `base`. If the file changed
    /// since, the two edits are merged; if they overlap, the editor's text
    /// keeps the note and the other version becomes a note of its own.
    /// Returns nil when nothing could be saved: the editor still holds the only copy.
    @discardableResult
    func saveFrom(_ base: Base?, _ id: String, body sent: String, color chosen: String?, finalize: Bool = false) -> Saved? {
        var touched = false
        let saved: Saved? = locked { () -> Saved? in
            let url = dir.appendingPathComponent(id)
            let existing = readSettled(url)
            var p = existing.map(NoteFormat.parse) ?? NoteFormat.Parsed(fm: [], body: "", tail: "")
            var body = sent
            var color = chosen
            var copy: String?
            if existing == nil {
                // Deleted elsewhere while it was only being looked at: it stays deleted.
                let typed = base.map { !NoteFormat.sameText($0.body, sent) } ?? true
                if !typed { return Saved(id: id, body: sent, color: chosen ?? "yellow") }
                if fm.fileExists(atPath: url.path) {
                    // There, but it can't be read: never write over what may be in it.
                    // The last save of an editor puts its text in a note of its own.
                    guard finalize, let other = writeCopy(of: id, NoteFormat.compose(NoteFormat.newNote(color: chosen ?? "yellow", body: sent))) else { return nil }
                    touched = true
                    return Saved(id: id, body: sent, color: chosen ?? "yellow", copy: other)
                }
            } else if let base {
                if !NoteFormat.sameText(p.body, base.body) && !NoteFormat.sameText(p.body, sent) {
                    if let merged = mergeBody(base: NoteFormat.tidy(base.body), ours: NoteFormat.tidy(sent), theirs: NoteFormat.tidy(p.body)) {
                        body = NoteFormat.trimEnd(merged)
                    } else {
                        guard let other = writeCopy(of: id, NoteFormat.compose(p)) else { return nil }
                        copy = other
                        touched = true
                    }
                }
                // A color this editor didn't touch stays as it is in the file.
                if color == base.color { color = nil }
            }
            let unchanged = NoteFormat.trimEnd(p.body) == NoteFormat.trimEnd(body) && (color == nil || color == NoteFormat.colorOf(p.fm))
            if !unchanged || existing == nil {
                // An edited note jumps back to the top of the board.
                if NoteFormat.trimEnd(p.body) != NoteFormat.trimEnd(body) { forget(id) }
                NoteFormat.applySave(&p, body: body, color: color)
                guard (try? write(url, NoteFormat.compose(p))) != nil else { return nil }
                touched = true
            }
            if finalize && id.hasPrefix(NoteFormat.placeholder) {
                let title = NoteFormat.safeName(NoteFormat.titleOf(p.body, fallback: ""))
                if !title.isEmpty {
                    let n = NoteFormat.uniqueName(names(dir), title)
                    if (try? fm.moveItem(at: url, to: dir.appendingPathComponent(n))) != nil {
                        renamed(id, n)
                        touched = true
                        return Saved(id: n, body: body, color: NoteFormat.colorOf(p.fm), copy: copy)
                    }
                }
            }
            return Saved(id: id, body: body, color: NoteFormat.colorOf(p.fm), copy: copy)
        }
        if touched { changed() }
        return saved
    }

    func setPinned(_ id: String, _ pinned: Bool) {
        locked {
            let url = dir.appendingPathComponent(id)
            guard let text = try? String(contentsOf: url, encoding: .utf8) else { return }
            var p = NoteFormat.parse(text)
            NoteFormat.setPinned(&p, pinned)
            try? write(url, NoteFormat.compose(p))
        }
        changed()
    }

    /// Sets the whole note's reminder, or removes it.
    func setReminder(_ id: String, _ at: Date?) {
        locked {
            let url = dir.appendingPathComponent(id)
            guard let text = try? String(contentsOf: url, encoding: .utf8) else { return }
            var p = NoteFormat.parse(text)
            NoteFormat.setReminder(&p, at)
            try? write(url, NoteFormat.compose(p))
        }
        changed()
    }

    /// Answers the reminder set to `was` on the item `text`, or on the whole
    /// note when that is nil: removes it, or moves it to `to`. `tick` ticks the
    /// item. Nothing happens when it was changed or removed meanwhile.
    func answerReminder(_ id: String, text: String?, was: Date, to: Date?, tick: Bool) {
        guard let n = note(id) else { return }
        if let text {
            guard let body = Remind.changeItem(n.body, text: text, was: was, to: to, tick: tick) else { return }
            saveFrom(Base(body: n.body, color: n.color), id, body: body, color: nil)
        } else if n.reminder == was {
            setReminder(id, to)
        }
    }

    func setColor(_ id: String, _ color: String) {
        guard let n = note(id) else { return }
        saveFrom(Base(body: n.body, color: n.color), id, body: n.body, color: color)
    }

    /// Ticks or unticks the task on line `line` of the note as the board shows
    /// it. The file may have changed since: the tick is merged into it.
    func toggleTask(_ id: String, line: Int) {
        guard let n = notes.first(where: { $0.id == id }) ?? note(id) else { return }
        saveFrom(Base(body: n.body, color: n.color), id, body: NoteFormat.toggleTask(n.body, line: line), color: nil)
    }

    /// Moves a note to `.trash` and returns its name there; an empty note is
    /// removed outright when `discardIfEmpty` (and nil is returned).
    @discardableResult
    func delete(_ id: String, discardIfEmpty: Bool = false) -> String? {
        let out: String? = locked {
            let url = dir.appendingPathComponent(id)
            guard fm.fileExists(atPath: url.path) else { return nil }
            forget(id)
            if discardIfEmpty, let n = load(url), NoteFormat.isEffectivelyEmpty(n.body) {
                try? fm.removeItem(at: url)
                return nil
            }
            try? fm.createDirectory(at: trashDir, withIntermediateDirectories: true)
            let to = NoteFormat.uniqueName(names(trashDir), NoteFormat.stem(id))
            try? fm.moveItem(at: url, to: trashDir.appendingPathComponent(to))
            return to
        }
        changed()
        if let out { lastTrashed = Trashed(trashName: out, title: load(trashDir.appendingPathComponent(out))?.title ?? NoteFormat.stem(id)) }
        return out
    }

    /// Undo for the last delete: puts the note back on the board.
    func undoDelete() {
        guard let t = lastTrashed else { return }
        lastTrashed = nil
        restore(t.trashName)
    }

    // MARK: trash

    @discardableResult
    func restore(_ id: String) -> String {
        let nid: String = locked {
            let n = NoteFormat.uniqueName(names(dir), NoteFormat.stem(id))
            try? fm.moveItem(at: trashDir.appendingPathComponent(id), to: dir.appendingPathComponent(n))
            return n
        }
        changed()
        return nid
    }

    func deleteForever(_ id: String) {
        locked { try? fm.removeItem(at: trashDir.appendingPathComponent(id)) }
        reload()
    }

    func emptyTrash() {
        locked { for u in noteFiles(in: trashDir) { try? fm.removeItem(at: u) } }
        reload()
    }

    /// Removes notes that have been in the trash for over 30 days.
    func purgeOldTrash() {
        let cutoff = Date().addingTimeInterval(-30 * 86_400)
        locked {
            for u in noteFiles(in: trashDir) {
                let mod = (try? u.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date()
                if mod < cutoff { try? fm.removeItem(at: u) }
            }
        }
        reload()
    }
}
