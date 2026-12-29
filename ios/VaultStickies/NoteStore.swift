import Foundation
import UIKit

struct Note: Identifiable, Equatable {
    /// The path in the notes folder, e.g. `Groceries.md` or `Project A/Plan.md` (the same id the other apps use).
    let id: String
    let title: String
    let body: String
    let color: String
    let updated: String
    let modified: Date
    let pinned: Bool
    /// Its place on the board: higher keys come first.
    let key: Int64
    /// The whole note's reminder; those of its items are in the text.
    var reminder: Date?
    /// For a journal, which the board shows as one card: its days, newest first.
    /// The journal's own text, color, pin and reminder are those of the latest.
    var pages: [Note]?

    /// The project the note is in; empty when in none. For a journal's page, the journal's project.
    var folder: String { Folders.folderOf(Folders.pageOf(id)?.journal ?? id) }

    /// "Journal · Today" for a journal or one of its pages; nil for other notes.
    var journalLabel: String? {
        let day = Folders.pageOf(id)?.day ?? pages?.first.flatMap { Folders.pageOf($0.id)?.day }
        if day == nil && pages == nil { return nil }
        return Folders.journal + (day.map { " · " + Day.label($0) } ?? "")
    }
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
    /// Every note, with each page of a journal as one of its own.
    @Published private(set) var notes: [Note] = []
    /// What the board shows: the notes, with each journal as one.
    @Published private(set) var board: [Note] = []
    /// The projects (without their journals); nil when the notes folder is a whole vault, which has none.
    @Published private(set) var projects: [String]?
    @Published private(set) var trash: [Note] = []
    /// Goes up with every reload, so that a missing image looks for its file again.
    @Published private(set) var version = 0
    /// Nil until a storage location is chosen (the setup screen shows then).
    @Published private(set) var mode: StorageMode?
    /// Where notes are kept, for display ("App storage", "Obsidian › Vault › Sticky").
    @Published private(set) var folderLabel = ""
    /// The last note moved to the trash from the board or editor, for Undo.
    @Published var lastTrashed: Trashed?
    /// Why the picked folder can't be used any more (moved, access lost).
    @Published var folderProblem: String?

    struct Trashed: Equatable {
        /// What Undo says was moved: a note's title, a project or a journal.
        let title: String
        /// The names in the trash, with the ids they had.
        let notes: [Item]
        /// A deleted project, to make again when it had no notes.
        var project: String?

        struct Item: Equatable { let trashName: String, id: String }
    }

    /// A problem to show as it is.
    struct Refusal: LocalizedError {
        let errorDescription: String?
        init(_ why: String) { errorDescription = why }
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
            if !noteIds(in: Self.appDir).isEmpty { useAppStorage() } else { mode = nil }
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

    /// Puts these notes (one section of the board, pinned or not) in this order,
    /// by an `order:` in as few of them as possible, so that it syncs.
    /// A journal's place is that of its latest page.
    func arrange(_ ids: [String]) {
        locked {
            let cards = ids.compactMap(fileId).compactMap { load($0, in: dir) }.map { BoardCard(name: $0.id, key: $0.key) }
            for c in arrangeBoard(cards: cards) {
                let url = dir.appendingPathComponent(c.name)
                guard let text = try? String(contentsOf: url, encoding: .utf8) else { continue }
                var p = NoteFormat.parse(text)
                NoteFormat.fmSet(&p.fm, "order", String(c.key))
                try? write(url, NoteFormat.compose(p))
            }
        }
        changed()
    }

    /// Moves a card order made in version 0.6 or before, kept on this device, into the notes.
    private func moveOrderToNotes() {
        let key = mode == .folder ? "order:" + dir.path : "order"
        guard let ids = defaults.stringArray(forKey: key) else { return }
        defaults.removeObject(forKey: key)
        let old = ids.compactMap { load($0, in: dir) }
        arrange(old.filter(\.pinned).map(\.id))
        arrange(old.filter { !$0.pinned }.map(\.id))
    }

    /// Moves a card on the board: before `target` (nil: the end of its section),
    /// pinning or unpinning it to match the section it lands in, like dragging on the desktop board.
    func move(_ id: String, before target: String?, pinned: Bool) {
        guard let moving = board.first(where: { $0.id == id }), id != target else { return }
        if moving.pinned != pinned { setPinned(id, pinned) }
        var ids = board.filter { $0.pinned == pinned && $0.id != id }.map(\.id)
        ids.insert(id, at: target.flatMap { ids.firstIndex(of: $0) } ?? ids.count)
        arrange(ids)
    }

    // MARK: reading

    private func noteIds(in d: URL) -> [String] { (try? Folders.notes(in: d)) ?? [] }

    private func load(_ id: String, in d: URL) -> Note? {
        let url = d.appendingPathComponent(id)
        guard let text = try? String(contentsOf: url, encoding: .utf8) else { return nil }
        let p = NoteFormat.parse(text)
        let mod = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date.distantPast
        let updated = NoteFormat.fmGet(p.fm, "updated")
        return Note(id: id, title: NoteFormat.titleOf(p.body, fallback: Folders.fileOf(id)), body: p.body,
                    color: NoteFormat.colorOf(p.fm), updated: String((updated ?? "").prefix(16)), modified: mod,
                    pinned: NoteFormat.isPinned(p.fm),
                    key: boardKey(order: NoteFormat.fmGet(p.fm, "order"), updated: updated, modified: Int64(mod.timeIntervalSince1970 * 1000)),
                    reminder: Remind.parse(NoteFormat.fmGet(p.fm, Remind.key)))
    }

    /// Notes in board order: pinned first, then the last edited first, and
    /// those moved by hand where they were put.
    func reload() {
        version += 1
        guard mode != nil else { notes = []; board = []; projects = nil; trash = []; return }
        moveOrderToNotes()
        let folders = Folders.all(in: dir)
        projects = Folders.isVaultRoot(dir) ? nil : folders.filter { !Folders.isJournalFolder($0) }
        let all = noteIds(in: dir).compactMap { load($0, in: dir) }
        let pages = Dictionary(grouping: all.filter { Folders.pageOf($0.id) != nil }, by: { Folders.pageOf($0.id)?.journal ?? "" })
        let journals = folders.filter(Folders.isJournalFolder).map { Self.journal($0 + "/", pages[$0 + "/"] ?? []) }
        let ordered: (Note, Note) -> Bool = { a, b in
            if a.pinned != b.pinned { return a.pinned }
            return a.key != b.key ? a.key > b.key : a.id < b.id
        }
        notes = all.sorted(by: ordered)
        board = (all.filter { Folders.pageOf($0.id) == nil } + journals).sorted(by: ordered)
        trash = noteIds(in: trashDir).compactMap { load($0, in: trashDir) }.sorted { $0.modified > $1.modified }
        onNotes?()
    }

    private static func journal(_ id: String, _ pages: [Note]) -> Note {
        let days = pages.sorted { $0.id > $1.id }
        // One without pages was just made: first on the board.
        guard let l = days.first else {
            return Note(id: id, title: Folders.journal, body: "", color: "yellow", updated: "", modified: .distantFuture, pinned: false, key: .max, pages: [])
        }
        return Note(id: id, title: Folders.journal, body: l.body, color: l.color, updated: l.updated,
                    modified: days.map(\.modified).max() ?? l.modified, pinned: l.pinned, key: l.key, reminder: l.reminder, pages: days)
    }

    /// The days a journal has pages for.
    func journalDays(_ journal: String) -> Set<String> {
        let names = (try? fm.contentsOfDirectory(atPath: dir.appendingPathComponent(journal).path)) ?? []
        return Set(names.compactMap(Folders.dateOf))
    }

    /// The note `id` stands for: for a journal, its latest page.
    private func fileId(_ id: String) -> String? {
        Folders.isJournal(id) ? journalDays(id).max().map { Folders.page(id, $0) } : id
    }

    /// A note; for a journal, its latest page under the journal's id.
    func note(_ id: String) -> Note? {
        guard Folders.isJournal(id) else { return load(id, in: dir) }
        guard fm.fileExists(atPath: dir.appendingPathComponent(id).path) else { return nil }
        return Self.journal(id, journalDays(id).compactMap { load(Folders.page(id, $0), in: dir) })
    }

    private func write(_ url: URL, _ text: String) throws {
        try fm.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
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

    /// Creates a note named after its first line, in `folder` (empty: the top). Returns its id.
    @discardableResult
    func create(color: String, body: String, folder: String = "") -> String {
        let id: String = locked {
            let title = NoteFormat.safeName(NoteFormat.titleOf(body, fallback: ""))
            let id = Folders.freePath(in: dir, folder: folder, base: title.isEmpty ? NoteFormat.fallbackBaseName() : title)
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
                let had = Images.embeds(p.body), has = Images.embeds(body)
                NoteFormat.applySave(&p, body: body, color: color)
                // A note that couldn't be written still shows its old images.
                guard (try? write(url, NoteFormat.compose(p))) != nil else { return nil }
                touched = true
                Images.bringBack(has.subtracting(had), in: dir)
                Images.dropUnused(had.subtracting(has), in: dir)
            }
            if finalize && Folders.fileOf(id).hasPrefix(NoteFormat.placeholder) {
                let title = NoteFormat.safeName(NoteFormat.titleOf(p.body, fallback: ""))
                if !title.isEmpty {
                    let n = Folders.freePath(in: dir, folder: Folders.folderOf(id), base: title)
                    if (try? fm.moveItem(at: url, to: dir.appendingPathComponent(n))) != nil {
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

    /// Saves a journal's page, which has a file only while it has text. A new
    /// page takes the journal's pin, and a reminder picked before it was written.
    /// Merges like `saveFrom`; for a page that wasn't there yet, `base` is empty.
    @discardableResult
    func savePage(_ id: String, from base: Base? = nil, body: String, color: String, pinned: Bool, reminder: Date?, finalize: Bool = false) -> Saved? {
        let fresh = !fm.fileExists(atPath: dir.appendingPathComponent(id).path)
        if NoteFormat.isEffectivelyEmpty(body) {
            guard !fresh else { return Saved(id: id, body: body, color: color) }
            let r = saveFrom(base, id, body: body, color: color)
            // Unless it was filled elsewhere meanwhile.
            if finalize, let r, NoteFormat.isEffectivelyEmpty(r.body) { delete(id, discardIfEmpty: true) }
            return r
        }
        let r = saveFrom(base, id, body: body, color: color)
        if fresh && pinned { setPinned(id, true) }
        if fresh, let reminder { setReminder(id, reminder) }
        return r
    }

    func setPinned(_ id: String, _ pinned: Bool) {
        guard let id = fileId(id) else { return }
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
        guard let id = fileId(id) else { return }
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
        guard let id = fileId(id), let n = note(id) else { return }
        saveFrom(Base(body: n.body, color: n.color), id, body: n.body, color: color)
    }

    /// Ticks or unticks the task on line `line` of the note as the board shows
    /// it. The file may have changed since: the tick is merged into it.
    func toggleTask(_ id: String, line: Int) {
        // A journal shows its latest page.
        guard let n = notes.first(where: { $0.id == id }) ?? board.first(where: { $0.id == id }) ?? note(id),
              let file = n.pages?.first?.id ?? fileId(id) else { return }
        saveFrom(Base(body: n.body, color: n.color), file, body: NoteFormat.toggleTask(n.body, line: line), color: nil)
    }

    /// Moves a note to `.trash` and returns its name there; an empty note is
    /// removed outright when `discardIfEmpty` (and nil is returned).
    @discardableResult
    func delete(_ id: String, discardIfEmpty: Bool = false) -> String? {
        let out: String? = locked {
            let url = dir.appendingPathComponent(id)
            guard fm.fileExists(atPath: url.path) else { return nil }
            if discardIfEmpty, let n = load(id, in: dir), NoteFormat.isEffectivelyEmpty(n.body) {
                try? fm.removeItem(at: url)
                return nil
            }
            return try? Folders.trash(id, in: dir)
        }
        changed()
        if let out { lastTrashed = Trashed(title: "\"\(load(out, in: trashDir)?.title ?? NoteFormat.stem(Folders.fileOf(id)))\"", notes: [.init(trashName: out, id: id)]) }
        return out
    }

    /// Undo for the last delete: puts everything back where it was.
    func undoDelete() {
        guard let t = lastTrashed else { return }
        lastTrashed = nil
        if let p = t.project, t.notes.isEmpty {
            try? fm.createDirectory(at: dir.appendingPathComponent(p), withIntermediateDirectories: true)
            reload()
        }
        for n in t.notes { restore(n.trashName, to: n.id) }
    }

    // MARK: projects

    /// `name` as a new folder in `parent`, checked against what is there.
    private func newFolder(_ parent: String, _ name: String, now: String? = nil) throws -> String {
        guard !Folders.isVaultRoot(dir) else {
            throw Refusal("Projects need a notes folder inside the vault, such as “Sticky”, not the whole vault.")
        }
        let n = NoteFormat.safeName(name)
        guard !n.isEmpty else { throw Refusal("Type a name for the project.") }
        if n.caseInsensitiveCompare(Folders.journal) == .orderedSame || (parent.isEmpty && n.caseInsensitiveCompare(Folders.attachments) == .orderedSame) {
            throw Refusal("“\(n)” is a name the app uses itself. Choose another one.")
        }
        let path = Folders.join(parent, n)
        if Folders.all(in: dir).contains(where: { $0 != now && $0.caseInsensitiveCompare(path) == .orderedSame }) {
            throw Refusal("There is already a project “\(path)”.")
        }
        return path
    }

    /// Makes a project; returns its path.
    @discardableResult
    func createProject(_ name: String) throws -> String {
        let path: String = try locked {
            let path = try newFolder("", name)
            try fm.createDirectory(at: dir.appendingPathComponent(path), withIntermediateDirectories: true)
            return path
        }
        reload()
        return path
    }

    /// Renames a project; returns its new path.
    @discardableResult
    func renameProject(_ path: String, _ name: String) throws -> String {
        let to: String = try locked {
            let to = try newFolder(Folders.folderOf(path), name, now: path)
            guard to != path else { return path }
            // By way of another name: a change of only capitals would find itself in the way.
            let between = dir.appendingPathComponent(".renaming-" + UUID().uuidString)
            try fm.moveItem(at: dir.appendingPathComponent(path), to: between)
            do { try fm.moveItem(at: between, to: dir.appendingPathComponent(to)) } catch {
                try? fm.moveItem(at: between, to: dir.appendingPathComponent(path))
                throw error
            }
            return to
        }
        changed()
        return to
    }

    /// Makes a project's journal, or finds the one it has. Returns its id.
    @discardableResult
    func createJournal(in project: String) throws -> String {
        guard !Folders.isVaultRoot(dir) else {
            throw Refusal("A journal needs a notes folder inside the vault, such as “Sticky”, not the whole vault.")
        }
        if let j = Folders.all(in: dir).first(where: { Folders.isJournalFolder($0) && Folders.folderOf($0) == project }) { return j + "/" }
        let path = Folders.join(project, Folders.journal)
        try locked { try fm.createDirectory(at: dir.appendingPathComponent(path), withIntermediateDirectories: true) }
        reload()
        return path + "/"
    }

    /// Moves a note into `project` (empty: out of all). Returns its new id.
    @discardableResult
    func move(_ id: String, toProject project: String) throws -> String {
        guard Folders.folderOf(id) != project else { return id }
        let to: String = try locked {
            let to = Folders.freePath(in: dir, folder: project, base: NoteFormat.stem(Folders.fileOf(id)))
            try Folders.move(dir.appendingPathComponent(id), dir.appendingPathComponent(to))
            return to
        }
        changed()
        return to
    }

    /// Moves a project's (path) or journal's (id) notes to the trash, and
    /// removes its folder when nothing else is in it.
    func deleteFolder(_ id: String) {
        let isJournal = Folders.isJournal(id)
        let path = isJournal ? String(id.dropLast()) : id
        let gone: [Trashed.Item] = locked {
            // Notes that aren't pages of a day stay when only the journal goes.
            let gone = noteIds(in: dir).filter { isJournal ? Folders.pageOf($0)?.journal == id : Folders.isIn($0, path) }.compactMap { n -> Trashed.Item? in
                guard let t = try? Folders.trash(n, in: dir) else { return nil }
                return Trashed.Item(trashName: t, id: n)
            }
            removeEmptyTree(dir.appendingPathComponent(path))
            return gone
        }
        changed()
        lastTrashed = Trashed(title: isJournal ? "Journal" : "Project \"\(Folders.label(path))\"", notes: gone, project: path)
    }

    private func removeEmptyTree(_ url: URL) {
        for u in (try? fm.contentsOfDirectory(at: url, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
        where (try? u.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true { removeEmptyTree(u) }
        if let kids = try? fm.contentsOfDirectory(atPath: url.path), kids.isEmpty { try? fm.removeItem(at: url) }
    }

    // MARK: trash

    @discardableResult
    func restore(_ id: String, to: String? = nil) -> String {
        let nid: String = locked {
            // Back into the folder it was in, or where Undo knows it was.
            let was = to ?? id
            let n = Folders.freePath(in: dir, folder: Folders.folderOf(was), base: NoteFormat.stem(Folders.fileOf(was)))
            try? Folders.move(trashDir.appendingPathComponent(id), dir.appendingPathComponent(n))
            Folders.removeEmpty(in: trashDir, around: id)
            Images.bringBack(Images.embeds(load(n, in: dir)?.body ?? ""), in: dir)
            return n
        }
        changed()
        return nid
    }

    /// Deletes notes from the trash for good, and the images only they showed.
    private func removeTrashed(_ ids: [String]) {
        var had = Set<String>()
        for id in ids {
            had.formUnion(Images.embeds(load(id, in: trashDir)?.body ?? ""))
            try? fm.removeItem(at: trashDir.appendingPathComponent(id))
            Folders.removeEmpty(in: trashDir, around: id)
        }
        Images.dropUnused(had, in: dir)
    }

    func deleteForever(_ id: String) {
        locked { removeTrashed([id]) }
        changed()
    }

    func emptyTrash() {
        locked { removeTrashed(noteIds(in: trashDir)) }
        changed()
    }

    /// Removes notes that have been in the trash for over 30 days.
    func purgeOldTrash() {
        let cutoff = Date().addingTimeInterval(-30 * 86_400)
        locked {
            Images.purge(in: dir, before: cutoff)
            removeTrashed(noteIds(in: trashDir).filter { id in
                let u = trashDir.appendingPathComponent(id)
                return ((try? u.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date()) < cutoff
            })
        }
        reload()
    }
}
